#!/usr/bin/env python3
"""Plan by default; explicitly export an already stopped talkie container's /data."""

import argparse
import datetime
import hashlib
import json
import os
import subprocess
import sys
from pathlib import Path


DEPLOY = Path(__file__).resolve().parents[1]


def docker(*args):
    result = subprocess.run(["docker", *args], capture_output=True, text=True, check=False)
    if result.returncode:
        raise RuntimeError("Docker command failed (details withheld to avoid leaking configuration)")
    return result.stdout.strip()


def inspect_stopped(container):
    info = json.loads(docker("inspect", container))[0]
    labels = info.get("Config", {}).get("Labels", {})
    if labels.get("com.docker.compose.project") != "smart-talkie" or labels.get("com.docker.compose.service") != "talkie":
        raise RuntimeError("Container does not belong to smart-talkie/talkie")
    if info.get("State", {}).get("Status") not in ("exited", "created"):
        raise RuntimeError("talkie must already be stopped; this script will not stop it")
    return info


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--execute", action="store_true", help="export local Docker data; never stop/start a service")
    args = parser.parse_args()
    print("Plan: export stopped smart-talkie/talkie /data to deploy/backups/<UTC timestamp>/data.")
    print("Require exclusive maintenance access; no other process/container may write the volume.")
    if not args.execute:
        print("Dry run: Docker was not invoked; no files were created.")
        return 0
    os.umask(0o077)
    compose = ["compose", "--env-file", str(DEPLOY / ".env"), "-f", str(DEPLOY / "compose.yaml")]
    containers = docker(*compose, "ps", "--all", "--quiet", "talkie").splitlines()
    if len(containers) != 1:
        raise RuntimeError("Expected exactly one existing talkie container; no data exported")
    container = containers[0]
    info = inspect_stopped(container)
    stamp = datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%dT%H%M%S.%fZ")
    backups = DEPLOY / "backups"
    backups.mkdir(mode=0o700, exist_ok=True)
    if backups.is_symlink() or backups.stat().st_mode & 0o077:
        raise RuntimeError("backups must be a private real directory")
    staging = backups / (stamp + ".partial")
    staging.mkdir(mode=0o700)
    data = staging / "data"
    data.mkdir(mode=0o700)
    docker("cp", container + ":/data/.", str(data))
    inspect_stopped(container)
    manifest = {}
    for item in sorted(data.rglob("*")):
        if item.is_symlink():
            raise RuntimeError("Symlink in backup; inspect incomplete .partial export manually")
        if item.is_dir():
            item.chmod(0o700)
        elif item.is_file():
            item.chmod(0o600)
            with item.open("rb") as stream:
                digest = hashlib.sha256()
                for chunk in iter(lambda: stream.read(1024 * 1024), b""):
                    digest.update(chunk)
            manifest[str(item.relative_to(data))] = digest.hexdigest()
        else:
            raise RuntimeError("Non-regular backup entry; inspect .partial export manually")
    if not manifest:
        raise RuntimeError("Empty /data export; incomplete .partial directory retained")
    (staging / "manifest.json").write_text(json.dumps({
        "format": 1, "created_utc": stamp, "image_id": info.get("Image"),
        "container_id": info.get("Id"), "sha256": manifest
    }, indent=2) + "\n")
    final = backups / stamp
    staging.rename(final)
    print("Backup completed:", final)
    print("Original container state and original volume were not modified.")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, ValueError, RuntimeError) as exc:
        print("FAIL:", exc, file=sys.stderr)
        print("Any .partial directory is incomplete; retain it for inspection.", file=sys.stderr)
        sys.exit(1)
