#!/usr/bin/env python3
"""Create fresh random local identities; never start listeners or print secrets."""
import argparse
import base64
import os
from pathlib import Path
import secrets
import subprocess


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--server", type=Path, default=Path("bin/talkie-server"))
    parser.add_argument("--dir", type=Path, default=Path(".local"))
    args = parser.parse_args()
    binary = args.server.resolve(strict=True)
    root = args.dir.resolve()
    root.mkdir(mode=0o700, parents=True, exist_ok=False)
    private = root / "secrets"
    private.mkdir(mode=0o700)
    data = root / "data"
    data.mkdir(mode=0o700)
    values = {name + ".password": secrets.token_urlsafe(32)
              for name in ("admin", "alice", "bob", "carol")}
    values["admin.totp"] = base64.b32encode(secrets.token_bytes(20)).decode()
    for name, value in values.items():
        descriptor = os.open(private / name, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(descriptor, "w", encoding="ascii") as handle:
            handle.write(value + "\n")
    env = os.environ.copy()
    env["TALKIE_DB_PATH"] = str(data / "talkie.db")
    subprocess.run([str(binary), "init-admin", "--username", "admin",
                    "--password-file", str(private / "admin.password"),
                    "--totp-secret-file", str(private / "admin.totp")], env=env, check=True)
    for username, display in (("alice", "妈妈"), ("bob", "爸爸"), ("carol", "小明")):
        subprocess.run([str(binary), "create-user", "--username", username,
                        "--display-name", display, "--password-file",
                        str(private / (username + ".password"))], env=env, check=True)
    print("Created isolated database:", data / "talkie.db")
    print("Random credentials are in mode-0600 files under:", private)
    print("No service was started; no credentials were printed.")


if __name__ == "__main__":
    main()
