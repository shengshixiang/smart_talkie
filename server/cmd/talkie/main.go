package main

import (
	"context"
	"encoding/base32"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"time"

	"smarttalkie/server/internal/talkie"
)

func readSecret(path string) (string, error) {
	f, err := os.Open(path)
	if err != nil {
		return "", errors.New("cannot open secret file")
	}
	defer f.Close()
	info, err := f.Stat()
	if err != nil || !info.Mode().IsRegular() || info.Mode().Perm() != 0600 || info.Size() > 4096 {
		return "", errors.New("secret file must be regular, mode 0600 and at most 4096 bytes")
	}
	b, err := io.ReadAll(io.LimitReader(f, 4097))
	if err != nil || len(b) > 4096 {
		return "", errors.New("cannot read secret file")
	}
	value := strings.TrimSuffix(strings.TrimSuffix(string(b), "\n"), "\r")
	if value == "" {
		return "", errors.New("secret file is empty")
	}
	return value, nil
}
func main() {
	if err := run(); err != nil {
		log.Print(err)
		os.Exit(1)
	}
}
func run() error {
	command := "serve"
	if len(os.Args) > 1 {
		command = os.Args[1]
	}
	if command != "serve" && command != "init-admin" && command != "create-user" {
		return errors.New("usage: talkie-server serve | init-admin | create-user")
	}
	if command != "serve" {
		flags := flag.NewFlagSet(command, flag.ContinueOnError)
		username := flags.String("username", "", "account username")
		displayName := flags.String("display-name", "", "member display name")
		passwordPath := flags.String("password-file", "", "owner-only password file")
		totpPath := flags.String("totp-secret-file", "", "owner-only Base32 TOTP seed file")
		if err := flags.Parse(os.Args[2:]); err != nil {
			return err
		}
		if flags.NArg() != 0 {
			return errors.New("unexpected arguments")
		}
		password, err := readSecret(*passwordPath)
		if err != nil {
			return err
		}
		dbPath := os.Getenv("TALKIE_DB_PATH")
		if dbPath == "" {
			dbPath = "data/talkie.db"
		}
		store, err := talkie.OpenStore(dbPath)
		if err != nil {
			return errors.New("cannot open database")
		}
		defer store.Close()
		if command == "init-admin" {
			secret, err := readSecret(*totpPath)
			if err != nil {
				return err
			}
			secret = strings.ToUpper(strings.TrimRight(secret, "="))
			decoded, err := base32.StdEncoding.WithPadding(base32.NoPadding).DecodeString(secret)
			if err != nil || len(decoded) < 20 {
				return errors.New("TOTP seed must be Base32 with at least 160 bits")
			}
			if err = store.InitAdmin(*username, password, secret); err != nil {
				return errors.New("administrator already exists or account fields invalid")
			}
			fmt.Println("Administrator created")
		} else {
			u, err := store.CreateUser(*username, *displayName, password)
			if err != nil {
				return errors.New("member already exists or account fields invalid")
			}
			fmt.Println("Member created:", u.ID)
		}
		return nil
	}
	c, err := talkie.ConfigFromEnv()
	if err != nil {
		return err
	}
	store, err := talkie.OpenStore(c.DBPath)
	if err != nil {
		return errors.New("cannot open database")
	}
	defer store.Close()
	media, err := talkie.NewMedia(c)
	if err != nil {
		return fmt.Errorf("cannot bind WebRTC listeners: %w", err)
	}
	defer media.Close()
	app, err := talkie.NewServer(c, store, media)
	if err != nil {
		return errors.New("cannot initialize HTTP application")
	}
	defer app.Hub.Close()
	server := &http.Server{Addr: c.HTTPAddr, Handler: app.Handler(), ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 10 * time.Second, WriteTimeout: 10 * time.Second, IdleTimeout: 65 * time.Second, MaxHeaderBytes: 32 * 1024}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	go func() {
		ticker := time.NewTicker(5 * time.Second)
		defer ticker.Stop()
		for {
			select {
			case <-ticker.C:
				snapshot := app.Hub.MediaStats()
				if len(snapshot.Connections) > 0 {
					encoded, err := json.Marshal(snapshot)
					if err == nil {
						log.Printf("media_stats %s", encoded)
					}
				}
			case <-ctx.Done():
				return
			}
		}
	}()
	errCh := make(chan error, 1)
	go func() { errCh <- server.ListenAndServe() }()
	log.Print("Smart Talkie ready; HTTP and WebRTC listeners configured")
	select {
	case err = <-errCh:
		if err != http.ErrServerClosed {
			return err
		}
	case <-ctx.Done():
	}
	shutdown, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	app.Hub.Close()
	return server.Shutdown(shutdown)
}
