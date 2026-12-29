package main

import (
	"crypto/rand"
	"encoding/base32"
	"os"
	"path/filepath"
	"testing"

	"smarttalkie/server/internal/talkie"
)

func TestSecretFileValidation(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "secret")
	for _, mode := range []os.FileMode{0644, 0700, 0400, 0600} {
		_ = os.Chmod(path, 0600)
		if err := os.WriteFile(path, []byte("random-test-secret\n"), 0600); err != nil {
			t.Fatal(err)
		}
		if err := os.Chmod(path, mode); err != nil {
			t.Fatal(err)
		}
		_, err := readSecret(path)
		if (mode == 0600) != (err == nil) {
			t.Fatalf("mode %o accepted=%v", mode, err == nil)
		}
	}
	os.Chmod(path, 0600)
	os.WriteFile(path, []byte("\n"), 0600)
	if _, err := readSecret(path); err == nil {
		t.Fatal("empty secret accepted")
	}
	if _, err := readSecret(dir); err == nil {
		t.Fatal("directory accepted")
	}
	if _, err := readSecret(path + "missing"); err == nil {
		t.Fatal("missing secret accepted")
	}
}
func TestCLIInitializationPersistsWithoutOverwrite(t *testing.T) {
	dir := t.TempDir()
	t.Setenv("TALKIE_DB_PATH", filepath.Join(dir, "talkie.db"))
	password := filepath.Join(dir, "password")
	secret := filepath.Join(dir, "totp")
	seed := make([]byte, 20)
	rand.Read(seed)
	os.WriteFile(password, []byte("only-for-isolated-cli-test-12345"), 0600)
	os.WriteFile(secret, []byte(base32.StdEncoding.EncodeToString(seed)), 0600)
	before := os.Args
	defer func() { os.Args = before }()
	os.Args = []string{"talkie-server", "init-admin", "--username", "admin", "--password-file", password, "--totp-secret-file", secret}
	if err := run(); err != nil {
		t.Fatal(err)
	}
	if err := run(); err == nil {
		t.Fatal("init-admin overwrote existing admin")
	}
	os.Args = []string{"talkie-server", "create-user", "--username", "alice", "--display-name", "妈妈", "--password-file", password}
	if err := run(); err != nil {
		t.Fatal(err)
	}
	if err := run(); err == nil {
		t.Fatal("create-user overwrote existing user")
	}
	s, err := talkie.OpenStore(os.Getenv("TALKIE_DB_PATH"))
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	if s.AdminUsername() != "admin" {
		t.Fatal("admin did not persist")
	}
	users, err := s.Users()
	if err != nil || len(users) != 1 || users[0].DisplayName != "妈妈" {
		t.Fatal("member did not persist")
	}
}
