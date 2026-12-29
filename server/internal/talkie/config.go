package talkie

import (
	"errors"
	"net"
	"net/url"
	"os"
	"path"
	"strconv"
	"strings"
	"time"
)

type Config struct {
	HTTPAddr     string
	DBPath       string
	UDPAddr      string
	TCPAddr      string
	AdvertiseIPs []string
	PublicURL    string
	AllowHTTP    bool
	SessionTTL   time.Duration
}

func env(key, fallback string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return fallback
}
func ConfigFromEnv() (Config, error) {
	c := Config{HTTPAddr: env("TALKIE_HTTP_ADDR", "127.0.0.1:17880"), DBPath: env("TALKIE_DB_PATH", "data/talkie.db"), UDPAddr: env("TALKIE_UDP_ADDR", "127.0.0.1:7882"), TCPAddr: env("TALKIE_TCP_ADDR", "127.0.0.1:7881"), PublicURL: env("TALKIE_PUBLIC_URL", "http://127.0.0.1:17880/"), SessionTTL: 30 * 24 * time.Hour}
	var err error
	c.AllowHTTP, err = strconv.ParseBool(env("TALKIE_ALLOW_HTTP", "false"))
	if err != nil {
		return c, errors.New("invalid TALKIE_ALLOW_HTTP")
	}
	if value := os.Getenv("TALKIE_ICE_IPS"); value != "" {
		for _, ip := range strings.Split(value, ",") {
			ip = strings.TrimSpace(ip)
			if net.ParseIP(ip) == nil || net.ParseIP(ip).To4() == nil {
				return c, errors.New("TALKIE_ICE_IPS must contain IP literals")
			}
			c.AdvertiseIPs = append(c.AdvertiseIPs, ip)
		}
	}
	if c.PublicURL != "" {
		u, err := url.Parse(c.PublicURL)
		if err != nil || u.Host == "" || u.User != nil || u.RawQuery != "" || u.Fragment != "" || u.Scheme != "https" && !(c.AllowHTTP && u.Scheme == "http" && (u.Hostname() == "127.0.0.1" || u.Hostname() == "10.0.2.2")) {
			return c, errors.New("TALKIE_PUBLIC_URL needs HTTPS, or TALKIE_ALLOW_HTTP=true with a permitted debug host")
		}
		clean := strings.TrimRight(u.Path, "/")
		if clean != "" && (path.Clean(clean) != clean || strings.Contains(clean, "//") || strings.Contains(clean, "\\") || u.RawPath != "") {
			return c, errors.New("invalid TALKIE_PUBLIC_URL path")
		}
		c.PublicURL = strings.TrimRight(c.PublicURL, "/")
	}
	if value := os.Getenv("TALKIE_SESSION_TTL_SECONDS"); value != "" {
		seconds, err := strconv.Atoi(value)
		if err != nil || seconds < 1 || seconds > 2592000 {
			return c, errors.New("invalid TALKIE_SESSION_TTL_SECONDS")
		}
		c.SessionTTL = time.Duration(seconds) * time.Second
	}
	return c, nil
}
