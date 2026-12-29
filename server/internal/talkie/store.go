package talkie

import (
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"database/sql"
	"encoding/base64"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"time"
	"unicode/utf8"

	"golang.org/x/crypto/argon2"
	_ "modernc.org/sqlite"
)

var ErrAuth = errors.New("invalid credentials or session")
var ErrExpired = errors.New("session expired")

type User struct {
	ID          string `json:"id"`
	Username    string `json:"username"`
	DisplayName string `json:"display_name"`
	Enabled     bool   `json:"-"`
}

type Store struct{ db *sql.DB }

func OpenStore(path string) (*Store, error) {
	if path != ":memory:" {
		if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
			return nil, err
		}
		f, err := os.OpenFile(path, os.O_CREATE|os.O_RDWR, 0600)
		if err != nil {
			return nil, err
		}
		f.Close()
		if err = os.Chmod(path, 0600); err != nil {
			return nil, err
		}
	}
	db, err := sql.Open("sqlite", path)
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1)
	s := &Store{db: db}
	_, err = db.Exec(`PRAGMA journal_mode=WAL; PRAGMA foreign_keys=ON; PRAGMA busy_timeout=5000;
CREATE TABLE IF NOT EXISTS users(id TEXT PRIMARY KEY, username TEXT NOT NULL UNIQUE, display_name TEXT NOT NULL, password_hash TEXT NOT NULL, enabled INTEGER NOT NULL DEFAULT 1);
CREATE TABLE IF NOT EXISTS sessions(token_hash TEXT PRIMARY KEY, user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE, expires_at INTEGER NOT NULL);
CREATE UNIQUE INDEX IF NOT EXISTS one_device ON sessions(user_id);
CREATE TABLE IF NOT EXISTS admin_sessions(token_hash TEXT PRIMARY KEY, csrf TEXT NOT NULL, expires_at INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS administrator(id INTEGER PRIMARY KEY CHECK(id=1), username TEXT NOT NULL, password_hash TEXT NOT NULL, totp_secret TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS settings(key TEXT PRIMARY KEY, value INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS audit(id INTEGER PRIMARY KEY, at INTEGER NOT NULL, action TEXT NOT NULL, target TEXT NOT NULL);
DELETE FROM admin_sessions WHERE expires_at < unixepoch();`)
	if err != nil {
		db.Close()
		return nil, err
	}
	return s, nil
}

func (s *Store) Close() error { return s.db.Close() }
func randomID() string {
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return base64.RawURLEncoding.EncodeToString(b)
}
func tokenHash(token string) string {
	sum := sha256.Sum256([]byte(token))
	return base64.RawURLEncoding.EncodeToString(sum[:])
}

func hashPassword(password string) string {
	salt := make([]byte, 16)
	if _, err := rand.Read(salt); err != nil {
		panic(err)
	}
	h := argon2.IDKey([]byte(password), salt, 2, 32768, 1, 32)
	return base64.RawStdEncoding.EncodeToString(salt) + "$" + base64.RawStdEncoding.EncodeToString(h)
}
func checkPassword(hash, password string) bool {
	parts := strings.Split(hash, "$")
	if len(parts) != 2 {
		return false
	}
	salt, err := base64.RawStdEncoding.DecodeString(parts[0])
	if err != nil || len(salt) != 16 {
		return false
	}
	want, err := base64.RawStdEncoding.DecodeString(parts[1])
	if err != nil || len(want) != 32 {
		return false
	}
	got := argon2.IDKey([]byte(password), salt, 2, 32768, 1, 32)
	return subtle.ConstantTimeCompare(got, want) == 1
}

func validUserInput(username, name, password string) bool {
	if len(username) < 3 || len(username) > 32 || utf8.RuneCountInString(name) < 1 || utf8.RuneCountInString(name) > 32 || len(password) < 12 || len(password) > 128 {
		return false
	}
	for _, c := range username {
		if !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_' || c == '-') {
			return false
		}
	}
	return true
}

func (s *Store) CreateUser(username, name, password string) (User, error) {
	u := User{ID: randomID(), Username: username, DisplayName: name, Enabled: true}
	if !validUserInput(username, name, password) {
		return User{}, errors.New("invalid username, display_name or password")
	}
	_, err := s.db.Exec(`INSERT INTO users(id,username,display_name,password_hash) VALUES(?,?,?,?)`, u.ID, u.Username, u.DisplayName, hashPassword(password))
	return u, err
}
func (s *Store) Users() ([]User, error) {
	rows, err := s.db.Query(`SELECT id,username,display_name,enabled FROM users ORDER BY username`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []User{}
	for rows.Next() {
		var u User
		if err = rows.Scan(&u.ID, &u.Username, &u.DisplayName, &u.Enabled); err != nil {
			return nil, err
		}
		out = append(out, u)
	}
	return out, rows.Err()
}
func (s *Store) User(id string) (User, error) {
	var u User
	err := s.db.QueryRow(`SELECT id,username,display_name,enabled FROM users WHERE id=?`, id).Scan(&u.ID, &u.Username, &u.DisplayName, &u.Enabled)
	return u, err
}

// Login replaces the previous session in a single transaction: only one device is valid.
func (s *Store) Login(username, password string, ttl time.Duration) (User, string, error) {
	u, hash, err := s.Credentials(username, password)
	if err != nil {
		return User{}, "", err
	}
	token, err := s.CreateSession(u, hash, ttl)
	return u, token, err
}
func (s *Store) Credentials(username, password string) (User, string, error) {
	var u User
	var hash string
	err := s.db.QueryRow(`SELECT id,username,display_name,enabled,password_hash FROM users WHERE username=?`, username).Scan(&u.ID, &u.Username, &u.DisplayName, &u.Enabled, &hash)
	if err != nil || !u.Enabled || !checkPassword(hash, password) {
		return User{}, "", ErrAuth
	}
	return u, hash, nil
}
func (s *Store) CreateSession(u User, hash string, ttl time.Duration) (string, error) {
	token := randomID()
	tx, err := s.db.Begin()
	if err != nil {
		return "", err
	}
	defer tx.Rollback()
	if _, err = tx.Exec(`DELETE FROM sessions WHERE user_id=?`, u.ID); err != nil {
		return "", err
	}
	// Recheck account status in the transaction in case an administrator disabled it.
	result, err := tx.Exec(`INSERT INTO sessions(token_hash,user_id,expires_at) SELECT ?,id,? FROM users WHERE id=? AND enabled=1 AND password_hash=?`, tokenHash(token), time.Now().Add(ttl).Unix(), u.ID, hash)
	if err != nil {
		return "", err
	}
	n, _ := result.RowsAffected()
	if n != 1 {
		return "", ErrAuth
	}
	if err = tx.Commit(); err != nil {
		return "", err
	}
	return token, nil
}
func (s *Store) Authenticate(token string) (User, error) {
	var u User
	var expires int64
	if len(token) != 43 {
		return u, ErrAuth
	}
	err := s.db.QueryRow(`SELECT u.id,u.username,u.display_name,u.enabled,s.expires_at FROM sessions s JOIN users u ON u.id=s.user_id WHERE s.token_hash=? AND u.enabled=1`, tokenHash(token)).Scan(&u.ID, &u.Username, &u.DisplayName, &u.Enabled, &expires)
	if err != nil {
		return User{}, ErrAuth
	}
	if expires <= time.Now().Unix() {
		return User{}, ErrExpired
	}
	return u, nil
}
func (s *Store) Logout(token string) error {
	_, err := s.db.Exec(`DELETE FROM sessions WHERE token_hash=?`, tokenHash(token))
	return err
}
func (s *Store) Revoke(id string) error {
	_, err := s.db.Exec(`DELETE FROM sessions WHERE user_id=?`, id)
	return err
}
func (s *Store) UpdateUser(id string, enabled *bool, password *string, name *string) error {
	if password != nil && (len(*password) < 12 || len(*password) > 128) {
		return errors.New("password must contain 12 to 128 bytes")
	}
	if name != nil && (utf8.RuneCountInString(*name) < 1 || utf8.RuneCountInString(*name) > 32) {
		return errors.New("invalid display_name")
	}
	tx, err := s.db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var exists string
	if err = tx.QueryRow(`SELECT id FROM users WHERE id=?`, id).Scan(&exists); err != nil {
		return err
	}
	if enabled != nil {
		if _, err = tx.Exec(`UPDATE users SET enabled=? WHERE id=?`, *enabled, id); err != nil {
			return err
		}
	}
	if name != nil {
		if _, err = tx.Exec(`UPDATE users SET display_name=? WHERE id=?`, *name, id); err != nil {
			return err
		}
	}
	if password != nil {
		if _, err = tx.Exec(`UPDATE users SET password_hash=? WHERE id=?`, hashPassword(*password), id); err != nil {
			return err
		}
	}
	if password != nil || enabled != nil && !*enabled {
		if _, err = tx.Exec(`DELETE FROM sessions WHERE user_id=?`, id); err != nil {
			return err
		}
	}
	return tx.Commit()
}
func (s *Store) Audit(action, target string) {
	_, _ = s.db.Exec(`INSERT INTO audit(at,action,target) VALUES(?,?,?); DELETE FROM audit WHERE id NOT IN (SELECT id FROM audit ORDER BY id DESC LIMIT 10000)`, time.Now().Unix(), action, target)
}

func (s *Store) AdminLogin(counter int64) (string, string, error) {
	tx, err := s.db.Begin()
	if err != nil {
		return "", "", err
	}
	defer tx.Rollback()
	var last int64
	err = tx.QueryRow(`SELECT value FROM settings WHERE key='admin_totp_counter'`).Scan(&last)
	if err != nil && err != sql.ErrNoRows {
		return "", "", err
	}
	if counter <= last {
		return "", "", ErrAuth
	}
	if _, err = tx.Exec(`INSERT INTO settings(key,value) VALUES('admin_totp_counter',?) ON CONFLICT(key) DO UPDATE SET value=excluded.value`, counter); err != nil {
		return "", "", err
	}
	token, csrf := randomID(), randomID()
	if _, err = tx.Exec(`INSERT INTO admin_sessions VALUES(?,?,?)`, tokenHash(token), csrf, time.Now().Add(8*time.Hour).Unix()); err != nil {
		return "", "", err
	}
	return token, csrf, tx.Commit()
}
func (s *Store) AdminAuth(token string) (string, error) {
	var csrf string
	err := s.db.QueryRow(`SELECT csrf FROM admin_sessions WHERE token_hash=? AND expires_at>?`, tokenHash(token), time.Now().Unix()).Scan(&csrf)
	return csrf, err
}
func (s *Store) AdminLogout(token string) {
	_, _ = s.db.Exec(`DELETE FROM admin_sessions WHERE token_hash=?`, tokenHash(token))
}
func (s *Store) InitAdmin(username, password, secret string) error {
	if !validUserInput(username, username, password) {
		return errors.New("invalid administrator username or password")
	}
	_, err := s.db.Exec(`INSERT INTO administrator(id,username,password_hash,totp_secret) VALUES(1,?,?,?)`, username, hashPassword(password), secret)
	return err
}
func (s *Store) AdminCredentials(username, password string) (string, error) {
	var want, hash, secret string
	err := s.db.QueryRow(`SELECT username,password_hash,totp_secret FROM administrator WHERE id=1`).Scan(&want, &hash, &secret)
	if err != nil || username != want || !checkPassword(hash, password) {
		return "", ErrAuth
	}
	return secret, nil
}
func (s *Store) AdminUsername() string {
	var name string
	_ = s.db.QueryRow(`SELECT username FROM administrator WHERE id=1`).Scan(&name)
	return name
}
func (s *Store) SessionExpiry(token string) int64 {
	var expiry int64
	_ = s.db.QueryRow(`SELECT expires_at FROM sessions WHERE token_hash=?`, tokenHash(token)).Scan(&expiry)
	return expiry * 1000
}
