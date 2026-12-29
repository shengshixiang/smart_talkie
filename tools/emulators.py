#!/usr/bin/env python3
"""Manage only Smart Talkie AVDs. Does not touch phones or capture host audio."""
import argparse
import concurrent.futures
import os
from pathlib import Path
import platform
import secrets
import socket
import subprocess
import sys
import time


HOME = Path(os.environ.get("TALKIE_HOME", "~/.local/share/smart-talkie")).expanduser()
AVDS = HOME / "avd"
os.environ["ANDROID_AVD_HOME"] = str(AVDS)
ABI = "arm64-v8a" if platform.machine() in ("arm64", "aarch64") else "x86_64"
IMAGE = f"system-images;android-34;google_apis;{ABI}"


def output(*args, **kwargs):
    return subprocess.check_output(args, text=True, timeout=10, **kwargs).strip()


def devices():
    result = {}
    for line in output("adb", "devices").splitlines():
        if not line.startswith("emulator-") or line.split()[1] != "device":
            continue
        serial = line.split()[0]
        name = output("adb", "-s", serial, "emu", "avd", "name").splitlines()[0]
        if name in ("Talkie_A", "Talkie_B", "Talkie_C"):
            result[name] = serial
    return result


def launch(name, port):
    if not (AVDS / f"{name}.ini").exists():
        subprocess.run(["avdmanager", "create", "avd", "--name", name,
                        "--package", IMAGE, "--device", "pixel_6a"],
                       text=True, input="no\n", check=True)
    logfile = HOME / f"{name}.log"
    with logfile.open("w") as log:
        process = subprocess.Popen(
            ["emulator", "-avd", name, "-port", str(port), "-no-window",
             "-no-audio", "-no-snapshot", "-no-boot-anim", "-no-metrics",
             "-camera-back", "none", "-camera-front", "none",
             "-gpu", "swiftshader_indirect", "-memory", "2048", "-cores", "2"],
            stdin=subprocess.DEVNULL, stdout=log, stderr=log, start_new_session=True)
    deadline = time.monotonic() + 180
    while time.monotonic() < deadline and process.poll() is None:
        time.sleep(2)
        serial = devices().get(name)
        if serial and output("adb", "-s", serial, "shell", "getprop", "sys.boot_completed") == "1":
            return serial
    raise RuntimeError(f"{name} failed to boot, see {logfile}")


def probe(serial, udp):
    """Exercise both directions via the emulator's alias for host loopback."""
    token = secrets.token_hex(8)
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM if udp else socket.SOCK_STREAM) as sock:
        sock.settimeout(5)
        sock.bind(("127.0.0.1", 0))
        if not udp:
            sock.listen(1)
        port = sock.getsockname()[1]
        flag = "-u" if udp else ""
        # Android's printf may perform a write per character, splitting UDP frames.
        cmd = f"echo {token} | nc {flag} -w 3 -q 1 10.0.2.2 {port}"
        with subprocess.Popen(["adb", "-s", serial, "shell", cmd],
                              text=True, stdout=subprocess.PIPE) as client:
            if udp:
                data, addr = sock.recvfrom(1024)
                sock.sendto(data, addr)
            else:
                conn, _ = sock.accept()
                with conn:
                    conn.settimeout(3)
                    data = conn.recv(len(token) + 1, socket.MSG_WAITALL)
                    conn.sendall(data)
            reply, _ = client.communicate(timeout=6)
            if reply != token + "\n" or data != (token + "\n").encode():
                raise RuntimeError(f"{serial} {'UDP' if udp else 'TCP'} echo failed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("start", "check", "stop"))
    parser.add_argument("--count", type=int, default=2, choices=(2, 3))
    args = parser.parse_args()
    AVDS.mkdir(parents=True, exist_ok=True)
    running = devices()
    names = ["Talkie_A", "Talkie_B", "Talkie_C"][:args.count]
    if args.action == "stop":
        for name in names:
            if name in running:
                subprocess.run(["adb", "-s", running[name], "emu", "kill"], check=True)
        return
    if args.action == "start":
        with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
            jobs = {name: pool.submit(launch, name, 5574 + i * 2)
                    for i, name in enumerate(names) if name not in running}
            running.update({name: job.result() for name, job in jobs.items()})
    for name in names:
        if name not in running:
            raise RuntimeError(f"{name} is offline. Run tools/emulators.py start first.")
        serial = running[name]
        api = output("adb", "-s", serial, "shell", "getprop", "ro.build.version.sdk")
        for udp in (False, True):
            probe(serial, udp)
        print(f"{name}  {serial}  API {api}  10.0.2.2 TCP/UDP OK", flush=True)


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, OSError, subprocess.SubprocessError) as error:
        sys.exit(str(error))
