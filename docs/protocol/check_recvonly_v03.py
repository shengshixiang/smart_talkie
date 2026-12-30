#!/usr/bin/env python3
"""Inject the adjacent compatibility test via Go overlay; never edit server/."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--count", type=int, default=1)
    parser.add_argument("--race", action="store_true")
    args = parser.parse_args()
    if args.count < 1:
        parser.error("--count must be positive")
    here = Path(__file__).resolve().parent
    root = here.parent.parent
    server = root / "server"
    source = here / "recvonly_v03_compat_test.go"
    virtual = server / "internal/talkie/recvonly_v03_compat_test.go"
    if virtual.exists():
        raise SystemExit("Refusing to shadow an existing server file")
    print("SOURCE", subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip(), flush=True)
    print(subprocess.check_output(["go", "version"], cwd=server, text=True).strip(), flush=True)
    for name in ("media.go", "hub.go", "stats.go", "http_test.go", "media_test.go", "webrtc_test.go"):
        path = server / "internal/talkie" / name
        print("SHA256", name, hashlib.sha256(path.read_bytes()).hexdigest(), flush=True)
    with tempfile.TemporaryDirectory(prefix="smart-talkie-v03-overlay-") as tmp:
        overlay = Path(tmp) / "overlay.json"
        overlay.write_text(json.dumps({"Replace": {str(virtual): str(source)}}))
        cmd = ["go", "test", "-mod=readonly", "-overlay", str(overlay), "./internal/talkie", "-run", "^TestV03RecvonlyCoexistence$", "-count", str(args.count), "-timeout", f"{max(120, args.count * 120)}s", "-v"]
        if args.race:
            cmd.insert(2, "-race")
        print("COMMAND", " ".join(cmd), flush=True)
        start = time.monotonic()
        result = subprocess.run(cmd, cwd=server, env=os.environ.copy())
        print(f"ELAPSED {time.monotonic()-start:.3f}s EXIT {result.returncode}", flush=True)
        return result.returncode


if __name__ == "__main__":
    raise SystemExit(main())
