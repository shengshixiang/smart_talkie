package talkie

import (
	"testing"
	"time"
)

func TestConfigPublicURLAndTTL(t *testing.T) {
	for _, url := range []string{"https://talkie.example:9443/talkie", "https://talkie.example:9443/talkie/"} {
		t.Run(url, func(t *testing.T) {
			t.Setenv("TALKIE_PUBLIC_URL", url)
			t.Setenv("TALKIE_ALLOW_HTTP", "false")
			t.Setenv("TALKIE_SESSION_TTL_SECONDS", "60")
			c, err := ConfigFromEnv()
			if err != nil {
				t.Fatal(err)
			}
			if c.PublicURL != "https://talkie.example:9443/talkie" || c.SessionTTL != time.Minute {
				t.Fatal("normalization or TTL differs")
			}
		})
	}
	for _, url := range []string{"http://evil.invalid", "https://host//evil", "https://host/a/../evil", "https://user:pass@host/path", "https://host/path?query=1", "https://host/path#fragment"} {
		t.Run("reject_"+url, func(t *testing.T) {
			t.Setenv("TALKIE_PUBLIC_URL", url)
			t.Setenv("TALKIE_ALLOW_HTTP", "true")
			if _, err := ConfigFromEnv(); err == nil {
				t.Fatal("unsafe URL accepted")
			}
		})
	}
	for _, host := range []string{"127.0.0.1", "10.0.2.2"} {
		t.Run(host, func(t *testing.T) {
			t.Setenv("TALKIE_PUBLIC_URL", "http://"+host+":17880")
			t.Setenv("TALKIE_ALLOW_HTTP", "true")
			if _, err := ConfigFromEnv(); err != nil {
				t.Fatal(err)
			}
			t.Setenv("TALKIE_ALLOW_HTTP", "false")
			if _, err := ConfigFromEnv(); err == nil {
				t.Fatal("debug HTTP did not require opt-in")
			}
		})
	}
	for _, value := range []string{"0", "2592001", "bad"} {
		t.Run("ttl_"+value, func(t *testing.T) {
			t.Setenv("TALKIE_PUBLIC_URL", "https://host/talkie")
			t.Setenv("TALKIE_SESSION_TTL_SECONDS", value)
			if _, err := ConfigFromEnv(); err == nil {
				t.Fatal("invalid TTL accepted")
			}
		})
	}
}
