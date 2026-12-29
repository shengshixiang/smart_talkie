package talkie

import (
	"crypto/subtle"
	"database/sql"
	_ "embed"
	"encoding/json"
	"html/template"
	"io"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"

	"github.com/google/uuid"
	"github.com/pquerna/otp/totp"
)

//go:embed admin.html
var adminHTML string

type Server struct {
	Config        Config
	Store         *Store
	Hub           *Hub
	Media         *Media
	limiter       loginLimiter
	adminTemplate *template.Template
	base          *url.URL
}

func NewServer(c Config, store *Store, media *Media) (*Server, error) {
	base, err := url.Parse(c.PublicURL)
	if err != nil {
		return nil, err
	}
	t, err := template.New("admin").Parse(adminHTML)
	if err != nil {
		return nil, err
	}
	if c.SessionTTL == 0 {
		c.SessionTTL = 30 * 24 * time.Hour
	}
	return &Server{Config: c, Store: store, Media: media, Hub: NewHub(store, media), base: base, adminTemplate: t}, nil
}
func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /healthz", func(w http.ResponseWriter, r *http.Request) {
		if err := s.Store.db.PingContext(r.Context()); err != nil {
			httpError(w, 503, "NOT_READY", "服务暂不可用")
			return
		}
		writeJSON(w, 200, message{"status": "ok", "protocol_version": 1})
	})
	mux.HandleFunc("POST /api/login", s.login)
	mux.HandleFunc("POST /api/logout", s.logout)
	mux.HandleFunc("GET /api/me", s.me)
	mux.HandleFunc("GET /ws", func(w http.ResponseWriter, r *http.Request) { s.Hub.ServeWS(w, r, s.allowedOrigin) })
	mux.HandleFunc("GET /admin", func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, s.adminPath(), http.StatusPermanentRedirect)
	})
	mux.HandleFunc("GET /admin/{$}", s.adminPage)
	mux.HandleFunc("POST /admin/api/login", s.adminLogin)
	mux.HandleFunc("GET /admin/api/session", s.adminSession)
	mux.HandleFunc("POST /admin/api/logout", s.adminLogout)
	mux.HandleFunc("GET /admin/api/users", s.adminUsers)
	mux.HandleFunc("POST /admin/api/users", s.adminCreateUser)
	mux.HandleFunc("PATCH /admin/api/users/{id}", s.adminUpdateUser)
	mux.HandleFunc("POST /admin/api/users/{id}/reset-password", s.adminResetPassword)
	mux.HandleFunc("POST /admin/api/users/{id}/kick", s.adminKick)
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) { httpError(w, 404, "NOT_FOUND", "未找到") })
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("X-Content-Type-Options", "nosniff")
		w.Header().Set("Referrer-Policy", "no-referrer")
		mux.ServeHTTP(w, r)
	})
}
func writeJSON(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}
func httpError(w http.ResponseWriter, status int, code, msg string) {
	writeJSON(w, status, message{"error": message{"code": code, "message": msg}})
}
func authError(w http.ResponseWriter, err error) {
	code := "UNAUTHORIZED"
	if err == ErrExpired {
		code = "SESSION_EXPIRED"
	}
	httpError(w, 401, code, "会话无效或已过期")
}
func readJSON(w http.ResponseWriter, r *http.Request, v any) bool {
	defer r.Body.Close()
	d := json.NewDecoder(http.MaxBytesReader(w, r.Body, 128*1024))
	if err := d.Decode(v); err != nil {
		httpError(w, 400, "BAD_REQUEST", "请求格式错误")
		return false
	}
	if err := d.Decode(new(any)); err != io.EOF {
		httpError(w, 400, "BAD_REQUEST", "请求格式错误")
		return false
	}
	return true
}
func (s *Server) allowedOrigin(value string) bool {
	u, err := url.Parse(value)
	return err == nil && u.Scheme == s.base.Scheme && u.Host == s.base.Host && u.User == nil && u.Path == "" && u.RawQuery == "" && u.Fragment == ""
}
func (s *Server) adminPath() string { return strings.TrimRight(s.base.Path, "/") + "/admin/" }
func (s *Server) memberView(u User) message {
	s.Hub.mu.Lock()
	defer s.Hub.mu.Unlock()
	online := false
	for _, p := range s.Hub.peers {
		if p.user.ID == u.ID {
			online = true
			break
		}
	}
	return message{"id": u.ID, "username": u.Username, "display_name": u.DisplayName, "disabled": !u.Enabled, "online": online}
}
func (s *Server) login(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Username string `json:"username"`
		Password string `json:"password"`
		DeviceID string `json:"device_id"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if len(req.Username) > 32 || len(req.Password) > 128 || len(req.Password) < 1 {
		httpError(w, 400, "BAD_REQUEST", "请求字段无效")
		return
	}
	if _, err := uuid.Parse(req.DeviceID); err != nil {
		httpError(w, 400, "BAD_REQUEST", "device_id 必须是 UUID")
		return
	}
	if !s.limitLogin(w, r, "user", req.Username) {
		return
	}
	// Slow password hashing is outside the media mutex. authMu covers credential
	// checks, old peer retirement, transaction commit and concurrent WS registration.
	s.Hub.authMu.Lock()
	defer s.Hub.authMu.Unlock()
	u, hash, err := s.Store.Credentials(req.Username, req.Password)
	if err != nil {
		s.failLogin(r, "user", req.Username)
		httpError(w, 401, "INVALID_CREDENTIALS", "用户名或密码错误")
		return
	}
	s.Hub.mu.Lock()
	s.Hub.revokeUserLocked(u.ID, "REPLACED")
	s.Hub.mu.Unlock()
	token, err := s.Store.CreateSession(u, hash, s.Config.SessionTTL)
	if err != nil {
		httpError(w, 503, "NOT_READY", "服务暂不可用")
		return
	}
	writeJSON(w, 200, message{"token": token, "expires_at_ms": s.Store.SessionExpiry(token), "user": u})
}
func (s *Server) logout(w http.ResponseWriter, r *http.Request) {
	s.Hub.authMu.Lock()
	defer s.Hub.authMu.Unlock()
	token := bearer(r)
	u, err := s.Store.Authenticate(token)
	if err != nil {
		authError(w, err)
		return
	}
	s.Hub.mu.Lock()
	for _, p := range s.Hub.peers {
		if p.token == token && p.user.ID == u.ID {
			s.Hub.closeLocked(p, 4001, message{"v": 1, "type": "session_revoked", "reason": "LOGOUT"}, "SESSION_REVOKED")
		}
	}
	s.Hub.mu.Unlock()
	if err = s.Store.Logout(token); err != nil {
		httpError(w, 503, "NOT_READY", "服务暂不可用")
		return
	}
	w.WriteHeader(204)
}
func (s *Server) me(w http.ResponseWriter, r *http.Request) {
	s.Hub.authMu.RLock()
	defer s.Hub.authMu.RUnlock()
	u, err := s.Store.Authenticate(bearer(r))
	if err != nil {
		authError(w, err)
		return
	}
	writeJSON(w, 200, message{"user": u, "expires_at_ms": s.Store.SessionExpiry(bearer(r))})
}

type loginEntry struct {
	Since    time.Time
	Failures int
}
type loginLimiter struct {
	mu      sync.Mutex
	entries map[string]loginEntry
}

func loginKeys(r *http.Request, kind, username string) []string {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		host = r.RemoteAddr
	}
	return []string{kind + ":ip:" + host, kind + ":user:" + username}
}
func (l *loginLimiter) allowed(keys []string, now time.Time) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.entries == nil {
		l.entries = make(map[string]loginEntry)
	}
	for k, e := range l.entries {
		if now.Sub(e.Since) >= time.Minute {
			delete(l.entries, k)
		}
	}
	if len(l.entries) >= 4096 {
		return false
	}
	for _, key := range keys {
		if l.entries[key].Failures >= 5 {
			return false
		}
	}
	return true
}
func (l *loginLimiter) fail(keys []string, now time.Time) {
	l.mu.Lock()
	defer l.mu.Unlock()
	for _, key := range keys {
		e := l.entries[key]
		if now.Sub(e.Since) >= time.Minute {
			e = loginEntry{Since: now}
		}
		e.Failures++
		l.entries[key] = e
	}
}
func (s *Server) limitLogin(w http.ResponseWriter, r *http.Request, kind, username string) bool {
	if s.limiter.allowed(loginKeys(r, kind, username), time.Now()) {
		return true
	}
	w.Header().Set("Retry-After", "60")
	httpError(w, 429, "RATE_LIMITED", "请稍后重试")
	return false
}
func (s *Server) failLogin(r *http.Request, kind, username string) {
	s.limiter.fail(loginKeys(r, kind, username), time.Now())
}

func (s *Server) adminPage(w http.ResponseWriter, r *http.Request) {
	nonce := randomID()
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Header().Set("Content-Security-Policy", "default-src 'none'; script-src 'nonce-"+nonce+"'; style-src 'nonce-"+nonce+"'; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'")
	_ = s.adminTemplate.Execute(w, struct{ Nonce string }{nonce})
}
func totpCounter(secret, code string, now time.Time) (int64, bool) {
	if len(code) != 6 {
		return 0, false
	}
	current := now.Unix() / 30
	for _, offset := range []int64{0, -1, 1} {
		counter := current + offset
		want, err := totp.GenerateCode(secret, time.Unix(counter*30, 0))
		if err == nil && subtle.ConstantTimeCompare([]byte(want), []byte(code)) == 1 {
			return counter, true
		}
	}
	return 0, false
}
func (s *Server) adminLogin(w http.ResponseWriter, r *http.Request) {
	if !s.allowedOrigin(r.Header.Get("Origin")) {
		httpError(w, 403, "CSRF_INVALID", "Origin 不合法")
		return
	}
	var req struct {
		Username string `json:"username"`
		Password string `json:"password"`
		TOTP     string `json:"totp"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if len(req.Username) > 32 || len(req.Password) > 128 {
		httpError(w, 400, "BAD_REQUEST", "请求字段无效")
		return
	}
	if !s.limitLogin(w, r, "admin", req.Username) {
		return
	}
	secret, err := s.Store.AdminCredentials(req.Username, req.Password)
	counter, ok := totpCounter(secret, req.TOTP, time.Now())
	if err != nil || !ok {
		s.failLogin(r, "admin", req.Username)
		httpError(w, 401, "INVALID_CREDENTIALS", "用户名或密码错误")
		return
	}
	token, csrf, err := s.Store.AdminLogin(counter)
	if err != nil {
		s.failLogin(r, "admin", req.Username)
		httpError(w, 401, "INVALID_CREDENTIALS", "用户名或密码错误")
		return
	}
	http.SetCookie(w, &http.Cookie{Name: "talkie_admin", Value: token, Path: s.adminPath(), Secure: s.base.Scheme == "https", HttpOnly: true, SameSite: http.SameSiteStrictMode, MaxAge: 8 * 3600})
	s.Store.Audit("admin_login", req.Username)
	writeJSON(w, 200, message{"csrf_token": csrf})
}
func (s *Server) requireAdmin(w http.ResponseWriter, r *http.Request, write bool) (string, string, bool) {
	cookie, err := r.Cookie("talkie_admin")
	if err != nil {
		httpError(w, 401, "UNAUTHORIZED", "请登录管理员")
		return "", "", false
	}
	csrf, err := s.Store.AdminAuth(cookie.Value)
	if err != nil {
		httpError(w, 401, "UNAUTHORIZED", "管理员会话无效")
		return "", "", false
	}
	if write && (!s.allowedOrigin(r.Header.Get("Origin")) || subtle.ConstantTimeCompare([]byte(csrf), []byte(r.Header.Get("X-CSRF-Token"))) != 1) {
		httpError(w, 403, "CSRF_INVALID", "Origin 或 CSRF 无效")
		return "", "", false
	}
	return cookie.Value, csrf, true
}
func (s *Server) adminSession(w http.ResponseWriter, r *http.Request) {
	_, csrf, ok := s.requireAdmin(w, r, false)
	if !ok {
		return
	}
	writeJSON(w, 200, message{"username": s.Store.AdminUsername(), "csrf_token": csrf})
}
func (s *Server) adminLogout(w http.ResponseWriter, r *http.Request) {
	token, _, ok := s.requireAdmin(w, r, true)
	if !ok {
		return
	}
	s.Store.AdminLogout(token)
	http.SetCookie(w, &http.Cookie{Name: "talkie_admin", Value: "", Path: s.adminPath(), Secure: s.base.Scheme == "https", HttpOnly: true, SameSite: http.SameSiteStrictMode, MaxAge: -1})
	w.WriteHeader(204)
}
func (s *Server) adminUsers(w http.ResponseWriter, r *http.Request) {
	if _, _, ok := s.requireAdmin(w, r, false); !ok {
		return
	}
	users, err := s.Store.Users()
	if err != nil {
		httpError(w, 503, "NOT_READY", "服务暂不可用")
		return
	}
	views := make([]message, 0, len(users))
	for _, u := range users {
		views = append(views, s.memberView(u))
	}
	s.Hub.mu.Lock()
	floor := s.Hub.floorViewLocked()
	s.Hub.mu.Unlock()
	writeJSON(w, 200, message{"users": views, "floor": floor})
}
func (s *Server) adminCreateUser(w http.ResponseWriter, r *http.Request) {
	if _, _, ok := s.requireAdmin(w, r, true); !ok {
		return
	}
	var req struct {
		Username string `json:"username"`
		Name     string `json:"display_name"`
		Password string `json:"password"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if !validUserInput(req.Username, req.Name, req.Password) {
		httpError(w, 400, "BAD_REQUEST", "账号字段无效")
		return
	}
	u, err := s.Store.CreateUser(req.Username, req.Name, req.Password)
	if err != nil {
		httpError(w, 409, "USERNAME_EXISTS", "用户名已存在")
		return
	}
	s.Store.Audit("create_user", u.ID)
	writeJSON(w, 201, message{"user": s.memberView(u)})
}
func (s *Server) adminUpdateUser(w http.ResponseWriter, r *http.Request) {
	if _, _, ok := s.requireAdmin(w, r, true); !ok {
		return
	}
	var req struct {
		Name     *string `json:"display_name"`
		Disabled *bool   `json:"disabled"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if req.Name == nil && req.Disabled == nil {
		httpError(w, 400, "BAD_REQUEST", "没有修改字段")
		return
	}
	var enabled *bool
	if req.Disabled != nil {
		value := !*req.Disabled
		enabled = &value
	}
	if !s.updateAccount(w, r, enabled, nil, req.Name, "DISABLED") {
		return
	}
	u, _ := s.Store.User(r.PathValue("id"))
	writeJSON(w, 200, message{"user": s.memberView(u)})
}
func (s *Server) adminResetPassword(w http.ResponseWriter, r *http.Request) {
	if _, _, ok := s.requireAdmin(w, r, true); !ok {
		return
	}
	var req struct {
		Password string `json:"password"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if !s.updateAccount(w, r, nil, &req.Password, nil, "PASSWORD_RESET") {
		return
	}
	w.WriteHeader(204)
}
func (s *Server) updateAccount(w http.ResponseWriter, r *http.Request, enabled *bool, password *string, name *string, reason string) bool {
	if password != nil && (len(*password) < 12 || len(*password) > 128) {
		httpError(w, 400, "BAD_REQUEST", "密码必须为 12 至 128 字节")
		return false
	}
	if name != nil && !validUserInput("valid", *name, "validation-only-password") {
		httpError(w, 400, "BAD_REQUEST", "显示名称无效")
		return false
	}
	s.Hub.authMu.Lock()
	defer s.Hub.authMu.Unlock()
	id := r.PathValue("id")
	if _, err := s.Store.User(id); err != nil {
		httpError(w, 404, "NOT_FOUND", "成员不存在")
		return false
	}
	if password != nil || enabled != nil && !*enabled {
		s.Hub.mu.Lock()
		s.Hub.revokeUserLocked(id, reason)
		s.Hub.mu.Unlock()
	}
	if err := s.Store.UpdateUser(id, enabled, password, name); err != nil {
		if err == sql.ErrNoRows {
			httpError(w, 404, "NOT_FOUND", "成员不存在")
		} else {
			httpError(w, 503, "NOT_READY", "服务暂不可用")
		}
		return false
	}
	if name != nil {
		s.Hub.mu.Lock()
		for _, p := range s.Hub.peers {
			if p.user.ID == id {
				p.user.DisplayName = *name
			}
		}
		s.Hub.stateLocked()
		s.Hub.mu.Unlock()
	}
	s.Store.Audit("update_user", id)
	return true
}
func (s *Server) adminKick(w http.ResponseWriter, r *http.Request) {
	if _, _, ok := s.requireAdmin(w, r, true); !ok {
		return
	}
	s.Hub.authMu.Lock()
	defer s.Hub.authMu.Unlock()
	id := r.PathValue("id")
	if _, err := s.Store.User(id); err != nil {
		httpError(w, 404, "NOT_FOUND", "成员不存在")
		return
	}
	s.Hub.mu.Lock()
	s.Hub.revokeUserLocked(id, "KICKED")
	s.Hub.mu.Unlock()
	if err := s.Store.Revoke(id); err != nil {
		httpError(w, 503, "NOT_READY", "服务暂不可用")
		return
	}
	s.Store.Audit("kick_user", id)
	w.WriteHeader(204)
}
