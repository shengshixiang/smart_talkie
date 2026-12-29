package talkie

import (
	"bytes"
	"crypto/rand"
	"encoding/base32"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/google/uuid"
	"github.com/pion/webrtc/v4"
	"github.com/pquerna/otp/totp"
)

type fixture struct {
	t                          *testing.T
	app                        *Server
	http                       *httptest.Server
	passwords                  map[string]string
	users                      map[string]User
	adminPassword, adminSecret string
	lastTOTP                   string
}

func newFixture(t *testing.T, prefix bool) *fixture {
	return configuredFixture(t, prefix, nil)
}
func configuredFixture(t *testing.T, prefix bool, configure func(*webrtc.SettingEngine)) *fixture {
	t.Helper()
	store, err := OpenStore(filepath.Join(t.TempDir(), "talkie.db"))
	if err != nil {
		t.Fatal(err)
	}
	media, err := newMedia(Config{UDPAddr: "127.0.0.1:0", TCPAddr: "127.0.0.1:0"}, configure)
	if err != nil {
		store.Close()
		t.Fatal(err)
	}
	ts := httptest.NewUnstartedServer(nil)
	public := "http://" + ts.Listener.Addr().String() + "/"
	if prefix {
		public = "https://talkie.example:9443/talkie/"
	}
	app, err := NewServer(Config{PublicURL: public, AllowHTTP: !prefix, SessionTTL: 24 * time.Hour}, store, media)
	if err != nil {
		t.Fatal(err)
	}
	ts.Config.Handler = app.Handler()
	ts.Start()
	f := &fixture{t: t, app: app, http: ts, passwords: make(map[string]string), users: make(map[string]User), adminPassword: randomID()}
	seed := make([]byte, 20)
	rand.Read(seed)
	f.adminSecret = base32.StdEncoding.EncodeToString(seed)
	if err = store.InitAdmin("admin", f.adminPassword, f.adminSecret); err != nil {
		t.Fatal(err)
	}
	for _, name := range []string{"alice", "bob", "carol"} {
		f.passwords[name] = randomID()
		u, err := store.CreateUser(name, name, f.passwords[name])
		if err != nil {
			t.Fatal(err)
		}
		f.users[name] = u
	}
	t.Cleanup(func() { app.Hub.Close(); ts.Close(); media.Close(); store.Close() })
	return f
}
func (f *fixture) req(method, path string, body any, token string, cookie *http.Cookie, csrf, origin string) (*http.Response, map[string]any) {
	f.t.Helper()
	var reader io.Reader
	if body != nil {
		b, err := json.Marshal(body)
		if err != nil {
			f.t.Fatal(err)
		}
		reader = bytes.NewReader(b)
	}
	r, err := http.NewRequest(method, f.http.URL+path, reader)
	if err != nil {
		f.t.Fatal(err)
	}
	if body != nil {
		r.Header.Set("Content-Type", "application/json")
	}
	if token != "" {
		r.Header.Set("Authorization", "Bearer "+token)
	}
	if cookie != nil {
		r.AddCookie(cookie)
	}
	if csrf != "" {
		r.Header.Set("X-CSRF-Token", csrf)
	}
	if origin != "" {
		r.Header.Set("Origin", origin)
	}
	client := &http.Client{CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	resp, err := client.Do(r)
	if err != nil {
		f.t.Fatal(err)
	}
	defer resp.Body.Close()
	result := make(map[string]any)
	if strings.Contains(resp.Header.Get("Content-Type"), "application/json") {
		if err = json.NewDecoder(resp.Body).Decode(&result); err != nil {
			f.t.Fatal(err)
		}
	} else {
		io.Copy(io.Discard, resp.Body)
	}
	return resp, result
}
func (f *fixture) login(name string) string {
	f.t.Helper()
	resp, result := f.req("POST", "/api/login", message{"username": name, "password": f.passwords[name], "device_id": uuid.NewString()}, "", nil, "", "")
	if resp.StatusCode != 200 {
		f.t.Fatalf("login HTTP %d", resp.StatusCode)
	}
	user := result["user"].(map[string]any)
	if user["display_name"] != name || user["displayName"] != nil || user["enabled"] != nil {
		f.t.Fatal("user JSON differs from protocol")
	}
	return result["token"].(string)
}
func (f *fixture) admin() (*http.Cookie, string) {
	f.t.Helper()
	code, err := totp.GenerateCode(f.adminSecret, time.Now())
	if err != nil {
		f.t.Fatal(err)
	}
	f.lastTOTP = code
	resp, result := f.req("POST", "/admin/api/login", message{"username": "admin", "password": f.adminPassword, "totp": code}, "", nil, "", f.app.base.Scheme+"://"+f.app.base.Host)
	if resp.StatusCode != 200 {
		f.t.Fatalf("admin login HTTP %d", resp.StatusCode)
	}
	cookies := resp.Cookies()
	if len(cookies) != 1 {
		f.t.Fatal("admin cookie missing")
	}
	return cookies[0], result["csrf_token"].(string)
}
func requireStatus(t *testing.T, resp *http.Response, want int) {
	t.Helper()
	if resp.StatusCode != want {
		t.Fatalf("HTTP status %d, want %d", resp.StatusCode, want)
	}
}

func TestHTTPProtocolAuthenticationAndAdmin(t *testing.T) {
	f := newFixture(t, false)
	r, body := f.req("GET", "/healthz", nil, "", nil, "", "")
	requireStatus(t, r, 200)
	if body["status"] != "ok" || body["protocol_version"] != float64(1) {
		t.Fatal("health contract mismatch")
	}
	r, _ = f.req("GET", "/talkie/healthz", nil, "", nil, "", "")
	requireStatus(t, r, 404)
	r, _ = f.req("GET", "/api/me", nil, "", nil, "", "")
	requireStatus(t, r, 401)
	token := f.login("alice")
	r, body = f.req("GET", "/api/me", nil, token, nil, "", "")
	requireStatus(t, r, 200)
	if body["expires_at_ms"].(float64) < float64(time.Now().UnixMilli()) {
		t.Fatal("expired login")
	}
	r, _ = f.req("GET", "/admin/api/users", nil, token, nil, "", "")
	requireStatus(t, r, 401)
	cookie, csrf := f.admin()
	if cookie.Name != "talkie_admin" || !cookie.HttpOnly || cookie.Secure || cookie.Path != "/admin/" || cookie.SameSite != http.SameSiteStrictMode {
		t.Fatal("local cookie contract mismatch")
	}
	r, body = f.req("GET", "/admin/api/session", nil, "", cookie, "", "")
	requireStatus(t, r, 200)
	if body["csrf_token"] != csrf || body["username"] != "admin" {
		t.Fatal("session restore failed")
	}
	origin := f.http.URL
	r, _ = f.req("POST", "/admin/api/users", message{"username": "david", "display_name": "小明", "password": randomID()}, "", cookie, "", origin)
	requireStatus(t, r, 403)
	r, _ = f.req("POST", "/admin/api/users", message{"username": "david", "display_name": "小明", "password": randomID()}, "", cookie, csrf, "http://evil.invalid")
	requireStatus(t, r, 403)
	r, body = f.req("POST", "/admin/api/users", message{"username": "david", "display_name": "小明", "password": randomID()}, "", cookie, csrf, origin)
	requireStatus(t, r, 201)
	user := body["user"].(map[string]any)
	if user["disabled"] != false || user["online"] != false || user["enabled"] != nil || user["display_name"] != "小明" {
		t.Fatal("admin member JSON mismatch")
	}
	id := user["id"].(string)
	r, _ = f.req("POST", "/admin/api/users", message{"username": "david", "display_name": "小明", "password": randomID()}, "", cookie, csrf, origin)
	requireStatus(t, r, 409)
	r, body = f.req("PATCH", "/admin/api/users/"+id, message{"disabled": true, "display_name": "新名字"}, "", cookie, csrf, origin)
	requireStatus(t, r, 200)
	if body["user"].(map[string]any)["disabled"] != true {
		t.Fatal("disabled inverted")
	}
	r, _ = f.req("PATCH", "/admin/api/users/"+id, message{"disabled": false}, "", cookie, csrf, origin)
	requireStatus(t, r, 200)
	r, _ = f.req("POST", "/admin/api/users/"+id+"/reset-password", message{"password": randomID()}, "", cookie, csrf, origin)
	requireStatus(t, r, 204)
	r, _ = f.req("POST", "/admin/api/users/"+id+"/kick", nil, "", cookie, csrf, origin)
	requireStatus(t, r, 204)
	code := f.lastTOTP
	r, _ = f.req("POST", "/admin/api/login", message{"username": "admin", "password": f.adminPassword, "totp": code}, "", nil, "", origin)
	requireStatus(t, r, 401)
	r, _ = f.req("POST", "/admin/api/logout", nil, "", cookie, csrf, origin)
	requireStatus(t, r, 204)
	r, _ = f.req("GET", "/admin/api/session", nil, "", cookie, "", "")
	requireStatus(t, r, 401)
	r, _ = f.req("POST", "/api/logout", nil, token, nil, "", "")
	requireStatus(t, r, 204)
	r, _ = f.req("GET", "/api/me", nil, token, nil, "", "")
	requireStatus(t, r, 401)
}
func TestPrefixAdminURLsCookieAndOrigin(t *testing.T) {
	f := newFixture(t, true)
	r, _ := f.req("GET", "/admin", nil, "", nil, "", "")
	requireStatus(t, r, 308)
	if r.Header.Get("Location") != "/talkie/admin/" {
		t.Fatal("prefix redirect lost")
	}
	cookie, csrf := f.admin()
	if cookie.Path != "/talkie/admin/" || !cookie.Secure || !cookie.HttpOnly {
		t.Fatal("production cookie prefix/security failed")
	}
	r, _ = f.req("POST", "/admin/api/users", message{"username": "prefix", "display_name": "prefix", "password": randomID()}, "", cookie, csrf, "https://talkie.example:9443")
	requireStatus(t, r, 201)
	response, err := http.Get(f.http.URL + "/admin/")
	if err != nil {
		t.Fatal(err)
	}
	defer response.Body.Close()
	html, _ := io.ReadAll(response.Body)
	text := string(html)
	if !strings.Contains(text, "fetch('api/'+path") || strings.Contains(text, "fetch('/admin") || !strings.Contains(response.Header.Get("Content-Security-Policy"), "frame-ancestors 'none'") {
		t.Fatal("admin page bypasses prefix or lacks CSP")
	}
	req, _ := http.NewRequest("GET", f.http.URL+"/admin", nil)
	req.Header.Set("X-Forwarded-Prefix", "//evil.invalid")
	client := &http.Client{CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	response, err = client.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	response.Body.Close()
	if response.Header.Get("Location") != "/talkie/admin/" {
		t.Fatal("untrusted prefix affected redirect")
	}
}
func TestLoginFailureRateLimit(t *testing.T) {
	f := newFixture(t, false)
	for i := 0; i < 6; i++ {
		r, _ := f.req("POST", "/api/login", message{"username": "alice", "password": "wrong-password", "device_id": uuid.NewString()}, "", nil, "", "")
		if i < 5 {
			requireStatus(t, r, 401)
		} else {
			requireStatus(t, r, 429)
			if r.Header.Get("Retry-After") == "" {
				t.Fatal("missing Retry-After")
			}
		}
	}
}
func TestStorePersistenceAndSingleSession(t *testing.T) {
	path := filepath.Join(t.TempDir(), "persist.db")
	s, err := OpenStore(path)
	if err != nil {
		t.Fatal(err)
	}
	password := randomID()
	u, err := s.CreateUser("alice", "妈妈", password)
	if err != nil {
		t.Fatal(err)
	}
	_, old, err := s.Login("alice", password, time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	_, fresh, err := s.Login("alice", password, time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	if _, err = s.Authenticate(old); err == nil {
		t.Fatal("old token still valid")
	}
	s.Close()
	s, err = OpenStore(path)
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	got, err := s.Authenticate(fresh)
	if err != nil || got.ID != u.ID {
		t.Fatal("session or account did not persist")
	}
	off := false
	if err = s.UpdateUser(u.ID, &off, nil, nil); err != nil {
		t.Fatal(err)
	}
	if _, err = s.Authenticate(fresh); err == nil {
		t.Fatal("disabled account authenticated")
	}
}
