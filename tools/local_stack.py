#!/usr/bin/env python3
"""Launch an isolated, disposable Smart Talkie stack on host loopback."""
import argparse
import base64
from contextlib import contextmanager
import http.client
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import tempfile
import time


ROOT = Path(__file__).resolve().parents[1]
HOST = "127.0.0.1"
HTTP = "http://127.0.0.1:17880"
ORIGIN = "https://127.0.0.1:9443"
MEMBERS = {"alice": "妈妈", "bob": "爸爸", "carol": "小明"}


@contextmanager
def process(command, port, **kwargs):
    # Never run integration requests against a service already on this machine.
    with socket.socket() as probe:
        probe.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        probe.bind((HOST, port))
    child = subprocess.Popen(command, **kwargs)
    try:
        for _ in range(100):
            if child.poll() is not None:
                raise RuntimeError(f"{command[0]} exited with {child.returncode}")
            try:
                with socket.create_connection((HOST, port), timeout=0.2):
                    break
            except OSError:
                time.sleep(0.1)
        else:
            raise TimeoutError(f"{port} never became ready")
        yield child
    finally:
        if child.poll() is None:
            child.terminate()
            try:
                child.wait(timeout=10)
            except subprocess.TimeoutExpired:
                child.kill()
                child.wait()


@contextmanager
def server(proxy=False):
    with tempfile.TemporaryDirectory(prefix="talkie-test-") as temp:
        path = Path(temp)
        binary = path / "talkie"
        subprocess.run(["go", "build", "-o", binary, "./cmd/talkie"],
                       cwd=ROOT / "server", check=True)
        env = {k: v for k, v in os.environ.items() if not k.startswith("TALKIE_")}
        env.update(TALKIE_HTTP_ADDR="127.0.0.1:17880", TALKIE_DB_PATH=str(path / "test.db"),
                   TALKIE_ALLOW_HTTP="false" if proxy else "true",
                   TALKIE_PUBLIC_URL=ORIGIN + "/talkie" if proxy else HTTP,
                   TALKIE_UDP_ADDR="127.0.0.1:7882", TALKIE_TCP_ADDR="127.0.0.1:7881",
                   TALKIE_ICE_IPS="10.0.2.2")

        def secret(name, value):
            file = path / name
            with file.open("x") as stream:
                os.fchmod(stream.fileno(), 0o600)
                stream.write(value + "\n")
            return file

        def run(*args):
            subprocess.run([binary, *args], env=env, cwd=path, check=True,
                           stdout=subprocess.DEVNULL)

        run("init-admin", "--username", "admin",
            "--password-file", secret("admin.password", secrets.token_hex(16)),
            "--totp-secret-file", secret("admin.totp", base64.b32encode(os.urandom(20)).decode()))
        for user, display in MEMBERS.items():
            run("create-user", "--username", user, "--display-name", display,
                "--password-file", secret(user + ".password", secrets.token_hex(10)))
        with process([binary, "serve"], 17880, env=env, cwd=path) as child:
            conn = http.client.HTTPConnection(HOST, 17880, timeout=3)
            conn.request("GET", "/healthz")
            response = conn.getresponse()
            health = json.load(response)
            conn.close()
            if response.status != 200 or health.get("status") != "ok":
                raise RuntimeError("Local health check failed")
            yield path, child


if __name__ == "__main__":
    argparse.ArgumentParser(description=__doc__).parse_args()
    try:
        with server() as (folder, talkie):
            print("Emulator server http://10.0.2.2:17880/")
            print(f"Disposable user credentials (alice, bob, carol) in {folder}/*.password")
            print("Press Ctrl+C to stop and remove the test database.", flush=True)
            raise SystemExit(talkie.wait())
    except KeyboardInterrupt:
        pass
