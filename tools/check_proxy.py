#!/usr/bin/env python3
"""Exercise the deployment's Nginx snippets with local TLS and a fresh database."""
import base64
from contextlib import contextmanager
import hmac
import http.client
import json
import os
from pathlib import Path
import secrets
import shutil
import ssl
import subprocess
import tempfile
import time
import uuid
from urllib.parse import urljoin

from local_stack import HOST, ORIGIN, ROOT, process, server


@contextmanager
def proxy():
    home = Path(os.environ.get("TALKIE_HOME", "~/.local/share/smart-talkie")).expanduser()
    nginx = os.environ.get("NGINX_BIN") or shutil.which("nginx") or home / "nginx/sbin/nginx"
    snippets = ROOT / "deploy/nginx"
    with tempfile.TemporaryDirectory(prefix="talkie-tls-") as directory:
        folder = Path(directory)
        (folder / "logs").mkdir()
        cert = folder / "cert.pem"
        key = folder / "key.pem"
        subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes",
                        "-days", "1", "-subj", "/CN=localhost", "-addext",
                        "subjectAltName=IP:127.0.0.1", "-keyout", key, "-out", cert],
                       check=True, stderr=subprocess.PIPE)
        conf = folder / "nginx.conf"
        conf.write_text(f"""
daemon off;
worker_processes 1;
error_log stderr warn;
events {{}}
http {{
    access_log off;
    include "{snippets}/http-map.conf";
    server {{
        listen 127.0.0.1:9443 ssl;
        server_name 127.0.0.1;
        ssl_certificate "{cert}";
        ssl_certificate_key "{key}";
        include "{snippets}/server-locations.conf";
        location / {{ return 404; }}
    }}
}}
""")
        command = [nginx, "-p", str(folder) + "/", "-c", conf]
        subprocess.run(command + ["-t"], check=True)
        context = ssl.create_default_context(cafile=str(cert))
        with process(command, 9443):
            yield context


def otp(path):
    secret = base64.b32decode(path.read_text().strip())
    counter = (int(time.time()) // 30).to_bytes(8, "big")
    digest = hmac.digest(secret, counter, "sha1")
    offset = digest[-1] & 15
    value = int.from_bytes(digest[offset:offset + 4], "big") & 0x7fffffff
    return f"{value % 1000000:06d}"


def check(context, folder):
    def request(method, path, expected=200, body=None, headers=None):
        conn = http.client.HTTPSConnection(HOST, 9443, context=context, timeout=5)
        try:
            h = {"Content-Type": "application/json", "Origin": ORIGIN, **(headers or {})}
            conn.request(method, path, json.dumps(body) if body is not None else None, h)
            response = conn.getresponse()
            if response.status != expected:
                raise RuntimeError(f"{method} {path}: expected {expected}, got {response.status}")
            data = response.read()
            if "application/json" in response.getheader("Content-Type", "") and data:
                data = json.loads(data)
            return data, response.headers
        finally:
            conn.close()

    _, redirect = request("GET", "/talkie", 308)
    assert urljoin(ORIGIN, redirect["Location"]) == ORIGIN + "/talkie/"
    request("GET", "/healthz", 404)
    health, _ = request("GET", "/talkie/healthz")
    assert health["status"] == "ok" and health["protocol_version"] == 1
    print("TLS, /talkie/ redirect, prefix stripping and health OK")
    user, _ = request("POST", "/talkie/api/login", body={
        "username": "alice", "password": (folder / "alice.password").read_text().strip(),
        "device_id": str(uuid.uuid4())})
    auth = {"Authorization": "Bearer " + user["token"]}
    request("GET", "/talkie/api/me", headers=auth)
    _, upgrade = request("GET", "/talkie/ws", 101, headers={
        **auth, "Upgrade": "websocket", "Connection": "Upgrade",
        "Sec-WebSocket-Version": "13", "Sec-WebSocket-Protocol": "talkie.v1",
        "Sec-WebSocket-Key": base64.b64encode(os.urandom(16)).decode()})
    assert upgrade["Sec-WebSocket-Protocol"] == "talkie.v1"
    print("Member login, authenticated WSS upgrade and subprotocol OK")
    _, admin_redirect = request("GET", "/talkie/admin", 308)
    assert urljoin(ORIGIN, admin_redirect["Location"]) == ORIGIN + "/talkie/admin/"
    html, _ = request("GET", "/talkie/admin/")
    assert b"<html" in html.lower()
    session, headers = request("POST", "/talkie/admin/api/login", body={
        "username": "admin", "password": (folder / "admin.password").read_text().strip(),
        "totp": otp(folder / "admin.totp")})
    cookie = headers["Set-Cookie"]
    for field in ("path=/talkie/admin/", "httponly", "secure", "samesite=strict"):
        assert field in cookie.lower(), field
    admin = {"Cookie": cookie.split(";", 1)[0], "X-CSRF-Token": session["csrf_token"]}
    request("GET", "/talkie/admin/api/session", headers=admin)
    users = "/talkie/admin/api/users"
    accounts, _ = request("GET", users, headers=admin)
    assert len(accounts["users"]) == 3
    entry, _ = request("POST", users, 201, {"username": "dora", "display_name": "小朵",
                                          "password": secrets.token_hex(12)}, admin)
    account = users + "/" + entry["user"]["id"]
    request("PATCH", account, 200, {"display_name": "朵朵"}, admin)
    request("POST", account + "/reset-password", 204, {"password": secrets.token_hex(12)}, admin)
    request("POST", account + "/kick", 204, headers=admin)
    request("PATCH", account, 200, {"disabled": True}, admin)
    request("POST", "/talkie/admin/api/logout", 204, headers=admin)
    request("GET", users, 401, headers=admin)
    request("POST", "/talkie/api/logout", 204, headers=auth)
    request("GET", "/talkie/api/me", 401, headers=auth)
    print("Admin TOTP, cookie scope, user management and session revocation OK")


if __name__ == "__main__":
    with server(proxy=True) as (test_folder, _), proxy() as tls:
        check(tls, test_folder)
