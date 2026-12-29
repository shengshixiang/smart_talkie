#!/usr/bin/env python3
"""Measure an isolated five-person Linux Docker session. Requires cgroup v2."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import time


SEED_AND_RUN = """
umask 077
for name in alice bob carol dora evan; do
    head -c 24 /dev/urandom | base64 > /tmp/$name.password
    talkie-server create-user --username "$name" --display-name "$name" \
        --password-file "/tmp/$name.password" > /tmp/$name.result
done
exec talkie-server serve
"""
NAMES = ("alice", "bob", "carol", "dora", "evan")


def docker(*args, stdin=None, timeout=15):
    return subprocess.check_output(
        ["docker", *args], text=True, timeout=timeout, input=stdin
    ).strip()


def run(image, probe):
    probe = probe.resolve(strict=True)
    if not probe.is_file() or not os.access(probe, os.X_OK):
        raise ValueError("expected an executable Linux test binary")
    image_id = docker("image", "inspect", image, "--format", "{{.Id}}")
    common = ["--read-only", "--cap-drop=ALL", "--security-opt=no-new-privileges",
              "--user=10001:10001", "--rm", "--pull=never"]
    container = docker(
        "run", "-d", *common, "--network=none", "--cpus=1", "--memory=192m",
        "--memory-swap=192m", "--tmpfs=/data:uid=10001,gid=10001,mode=0700,size=16m",
        "--tmpfs=/tmp:uid=10001,gid=10001,mode=0700,size=1m",
        "-e", "TALKIE_ALLOW_HTTP=true", "-e", "TALKIE_PUBLIC_URL=http://127.0.0.1:8080",
        "-e", "TALKIE_ICE_IPS=127.0.0.1", "--entrypoint=/bin/sh", image_id,
        "-ec", SEED_AND_RUN)
    try:
        for _ in range(100):
            if docker("exec", container, "sh", "-c",
                      "wget -qO- http://127.0.0.1:8080/healthz 2>/dev/null || true"):
                break
            time.sleep(0.2)
        else:
            raise RuntimeError("isolated service did not become ready")
        credentials = {}
        for name in NAMES:
            result = docker("exec", container, "cat", f"/tmp/{name}.result")
            credentials[name] = {
                "ID": result.split()[-1],
                "Password": docker("exec", container, "cat", f"/tmp/{name}.password"),
            }

        def cpu_seconds():
            stats = docker("exec", container, "cat", "/sys/fs/cgroup/cpu.stat")
            return int(dict(line.split() for line in stats.splitlines())["usage_usec"]) / 1e6

        start = time.monotonic()
        initial = cpu_seconds()
        output = docker(
            "run", "-i", *common, "--network=container:" + container,
            "--mount", f"type=bind,src={probe},dst=/family.test,readonly",
            "--entrypoint=/family.test", image_id,
            "-test.run=^TestContainerFamily$", "-test.v", "-test.timeout=100s",
            stdin=json.dumps(credentials), timeout=120)
        cpu = cpu_seconds() - initial
        elapsed = time.monotonic() - start
        peak = int(docker("exec", container, "cat", "/sys/fs/cgroup/memory.peak"))
        if "PASS: TestContainerFamily" not in output:
            raise RuntimeError("five-member test did not run")
        print(output)
        print(f"Server CPU {cpu:.2f}s in {elapsed:.2f}s ({100*cpu/elapsed:.2f}% of one core). "
              f"Peak container memory including setup {peak / 2**20:.1f} MiB.")
    finally:
        docker("stop", "-t", "8", container)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("image", help="local Smart Talkie image tag")
    parser.add_argument("probe", type=Path, help="Linux test executable built with -tags containercheck")
    args = parser.parse_args()
    run(args.image, args.probe)
