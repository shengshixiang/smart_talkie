#!/usr/bin/env python3
"""Offline deployment checks. Does not run Docker, nginx, network, or builds."""

import argparse
import ipaddress
import json
import re
import stat
import sys
from pathlib import Path
from urllib.parse import urlsplit


DEPLOY = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--release", action="store_true",
                        help="also require server/Dockerfile and a populated private .env")
    args = parser.parse_args()
    errors = []
    warnings = []

    def check(condition, message):
        if not condition:
            errors.append(message)

    try:
        config = json.loads((DEPLOY / "compose.yaml").read_text())
        check(config.get("name") == "smart-talkie", "Compose project must be smart-talkie")
        check(set(config.get("services", {})) == {"talkie"}, "Only talkie service is allowed")
        service = config["services"]["talkie"]
        check(service.get("build") == {"context": "../server", "dockerfile": "Dockerfile"},
              "Build context must be server/ with server/Dockerfile")
        check(service.get("ports") == ["127.0.0.1:17880:8080/tcp", "7882:7882/udp", "7881:7881/tcp"],
              "HTTP must stay on loopback; only the agreed media ports may be published")
        check(service.get("volumes") == ["talkie-data:/data"], "Persistent /data volume is required")
        check(config.get("volumes") == {"talkie-data": {}}, "Only an isolated project data volume is allowed")
        check(service.get("read_only") is True, "Root filesystem must be read-only")
        check(service.get("user") == "10001:10001", "Runtime UID/GID must be 10001:10001")
        check(service.get("cap_drop") == ["ALL"], "All Linux capabilities must be dropped")
        check(service.get("security_opt") == ["no-new-privileges:true"], "no-new-privileges required")
        check(not service.get("privileged") and not service.get("network_mode"), "Host networking/privilege forbidden")
        check(not service.get("container_name"), "Avoid a global container name")
        environment = service.get("environment", {})
        for key, value in {"TALKIE_HTTP_ADDR": "0.0.0.0:8080", "TALKIE_DB_PATH": "/data/talkie.db",
                           "TALKIE_UDP_ADDR": "0.0.0.0:7882", "TALKIE_TCP_ADDR": "0.0.0.0:7881",
                           "TALKIE_ALLOW_HTTP": "false"}.items():
            check(environment.get(key) == value, "Incorrect environment contract: " + key)
        for key in ("TALKIE_PUBLIC_URL", "TALKIE_ICE_IPS"):
            check(environment.get(key, "").startswith("${" + key + ":?"), "Required interpolation missing: " + key)
        check(set(environment) == {"TALKIE_HTTP_ADDR", "TALKIE_DB_PATH", "TALKIE_UDP_ADDR", "TALKIE_TCP_ADDR",
                                   "TALKIE_ALLOW_HTTP", "TALKIE_PUBLIC_URL", "TALKIE_ICE_IPS"},
              "Unknown runtime environment variable; credentials belong in one-time CLI files")
    except (OSError, ValueError, KeyError, TypeError) as exc:
        errors.append("Invalid compose document: " + str(exc))

    nginx = (DEPLOY / "nginx/server-locations.conf").read_text()
    active = "\n".join(line for line in nginx.splitlines() if not line.lstrip().startswith("#"))
    check("proxy_pass http://127.0.0.1:17880/;" in active, "proxy_pass must strip /talkie/")
    for required in ("location = /talkie {", "location ^~ /talkie/ {", "proxy_http_version 1.1;",
                     "proxy_set_header Upgrade $http_upgrade;",
                     "proxy_set_header Connection $talkie_connection_upgrade;",
                     "proxy_set_header X-Forwarded-Prefix /talkie;"):
        check(required in active, "Nginx directive missing: " + required)
    check(not re.search(r"\b(listen|server_name|ssl_certificate|location\s+/codex/?)\b", active),
          "Snippet must not replace existing listeners, TLS, or /codex/")
    check(not re.search(r"location\s+(?:=\s+)?/\s*\{", active), "Snippet must preserve location /")
    check("map $http_upgrade $talkie_connection_upgrade" in (DEPLOY / "nginx/http-map.conf").read_text(),
          "WebSocket map is missing")

    dockerfile = DEPLOY.parent / "server/Dockerfile"
    if not dockerfile.is_file():
        (errors if args.release else warnings).append("server/Dockerfile not available; image contract unverified")
    else:
        image_source = dockerfile.read_text()
        check(bool(re.search(r"(?im)^USER\s+10001(?::10001)?\s*$", image_source)),
              "server/Dockerfile must declare USER 10001 (optionally :10001)")
        check("/data" in image_source, "server/Dockerfile must prepare /data for UID 10001")
        warnings.append("Dockerfile presence/USER checked statically; /data ownership and runtime writability need an image test")
    env_path = DEPLOY / ".env"
    if args.release:
        if not env_path.is_file():
            errors.append("deploy/.env is missing; keep placeholders in .env.example only")
        else:
            mode = stat.S_IMODE(env_path.stat().st_mode)
            check(mode & 0o077 == 0, "deploy/.env must not be accessible by group or others")
            values = {}
            for line in env_path.read_text().splitlines():
                if line.strip() and not line.lstrip().startswith("#") and "=" in line:
                    key, value = line.split("=", 1)
                    values[key.strip()] = value.strip().strip("\"'")
            for key in ("TALKIE_PUBLIC_URL", "TALKIE_ICE_IPS"):
                value = values.get(key, "")
                check(bool(value) and "REPLACE" not in value.upper(), "Missing/placeholder value: " + key)
            try:
                public_url = urlsplit(values.get("TALKIE_PUBLIC_URL", ""))
                check(public_url.scheme == "https" and public_url.port == 9443 and
                      public_url.path == "/talkie" and bool(public_url.hostname) and
                      not public_url.hostname.endswith(".invalid") and not public_url.username and
                      not public_url.password and not public_url.query and not public_url.fragment,
                      "Public URL must be https://HOST:9443/talkie without credentials/query/fragment")
            except ValueError:
                errors.append("Public URL is invalid")
            for candidate in values.get("TALKIE_ICE_IPS", "").split(","):
                try:
                    ip = ipaddress.ip_address(candidate.strip())
                    check(ip.version == 4 and ip.is_global, "Every public ICE address must be a routable IPv4")
                except ValueError:
                    errors.append("ICE candidates must be comma-separated IPv4 literals")
            check(set(values) <= {"TALKIE_IMAGE_TAG", "TALKIE_PUBLIC_URL", "TALKIE_ICE_IPS"},
                  "Unexpected .env key; use only documented Compose inputs and CLI credential files")
    else:
        warnings.append("Release inputs, image runtime, nginx syntax, media and prefix behavior are not checked by this script")

    for warning in warnings:
        print("WARN:", warning)
    for error in errors:
        print("FAIL:", error)
    print("PASS: offline deployment invariants" if not errors else "FAIL: offline deployment checks")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
