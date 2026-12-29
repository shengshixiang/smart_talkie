#!/usr/bin/env python3
"""Validate Compose and Nginx syntax offline using existing tools; start no service."""

import json
import os
import shutil
import subprocess
import sys
from pathlib import Path


DEPLOY = Path(__file__).resolve().parents[1]


def main():
    os.umask(0o077)
    compose = shutil.which("docker-compose")
    nginx = shutil.which("nginx")
    if not compose or not nginx:
        print("FAIL: activate the existing toolchain; docker-compose and nginx must already be installed")
        return 1
    output = DEPLOY / "validation-output"
    output.mkdir(mode=0o700, exist_ok=True)
    prefix = output / "nginx"
    prefix.mkdir(mode=0o700, exist_ok=True)
    (prefix / "logs").mkdir(mode=0o700, exist_ok=True)
    # Unix socket declaration avoids even a test fixture naming a reserved TCP port.
    # nginx -t parses the configuration; it does not start workers or bind listeners.
    fixture = prefix / "nginx.conf"
    fixture.write_text("\n".join([
        "pid nginx.pid;", "error_log logs/error.log notice;",
        "events { worker_connections 16; }", "http {", "    access_log off;",
        '    include "' + str(DEPLOY / "nginx/http-map.conf") + '";',
        "    server {", '        listen "unix:' + str(prefix / "unused.sock") + '";',
        '        location / { return 200 "original-root"; }',
        '        location /codex/ { return 200 "original-codex"; }',
        '        include "' + str(DEPLOY / "nginx/server-locations.conf") + '";',
        "    }", "}", ""
    ]))
    commands = [
        ("compose-config", [compose, "--env-file", str(DEPLOY / ".env.example"), "-f", str(DEPLOY / "compose.yaml"), "config", "--quiet"]),
        ("nginx-syntax", [nginx, "-t", "-p", str(prefix) + "/", "-c", str(fixture)])
    ]
    results = []
    # Remove ambient Compose/TALKIE overrides so only public placeholder inputs are used.
    clean_env = {key: value for key, value in os.environ.items()
                 if not key.startswith(("COMPOSE_", "TALKIE_"))}
    for name, command in commands:
        result = subprocess.run(command, capture_output=True, text=True, env=clean_env, check=False)
        (output / (name + ".log")).write_text(result.stdout + result.stderr)
        results.append({"check": name, "argv": command, "exit_code": result.returncode})
        print(("PASS: " if result.returncode == 0 else "FAIL: ") + name)
        if result.returncode:
            print("See deploy/validation-output/" + name + ".log")
    (output / "results.json").write_text(json.dumps(results, indent=2) + "\n")
    return 0 if all(item["exit_code"] == 0 for item in results) else 1


if __name__ == "__main__":
    sys.exit(main())
