#!/usr/bin/env python3
"""Three-AVD end-to-end smoke test. Resets only the disposable debug app."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
from dataclasses import dataclass
import http.client
import json
import os
import re
import subprocess
import threading
import time
import uuid
import xml.etree.ElementTree as ET

from emulators import devices
from local_stack import ROOT, MEMBERS, server


PACKAGE = "com.smarttalkie.debug"
APK = ROOT / "android/app/build/outputs/apk/debug/app-debug.apk"
ADDRESS = "http://10.0.2.2:17880/"
COUNTERS = re.compile(r"connection=(\S+) rtc=(\w+) packetsSent=(\d+) packetsReceived=(\d+) micCapturing=(\w+)")


def center(node):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.attrib["bounds"]))
    return str((x1 + x2) // 2), str((y1 + y2) // 2)


@dataclass
class Stats:
    connection: str
    sent: int
    received: int
    capturing: bool


class Phone:
    def __init__(self, serial):
        self.serial = serial
        self.ptt = None

    def adb(self, *args, **kwargs):
        return subprocess.check_output(["adb", "-s", self.serial, *args],
                                       timeout=60, text=True, **kwargs).strip()

    def shell(self, *args):
        return self.adb("shell", *args)

    def screen(self):
        dump = self.adb("exec-out", "uiautomator", "dump", "/dev/tty")
        if "</hierarchy>" not in dump:
            raise RuntimeError(f"{self.serial} UI unavailable")
        nodes = ET.fromstring(dump.split("</hierarchy>")[0] + "</hierarchy>")
        return [node for node in nodes.iter("node") if node.get("package") == PACKAGE]

    def find(self, tag):
        for _ in range(4):
            for node in self.screen():
                if node.get("resource-id", "").split("/")[-1] == tag:
                    return center(node)
        raise RuntimeError(f"{self.serial} could not find {tag}")

    def wake(self):
        self.shell("input keyevent WAKEUP; wm dismiss-keyguard")

    def launch(self, *, microphone=True):
        self.wake()
        self.shell("am", "force-stop", PACKAGE)
        self.adb("install", "-r", str(APK))
        self.shell("pm", "clear", PACKAGE)
        permissions = ["POST_NOTIFICATIONS", "BLUETOOTH_CONNECT"]
        if microphone:
            permissions.append("RECORD_AUDIO")
        for permission in permissions:
            self.shell("pm", "grant", PACKAGE, "android.permission." + permission)
        self.shell("am", "start", "-W", "-n", PACKAGE + "/com.smarttalkie.MainActivity",
                   "--es", "server_url", ADDRESS)
        self.pid = self.shell("pidof", PACKAGE)

    def login(self, user, folder, start_tag="listen_switch"):
        password = (folder / (user + ".password")).read_text().strip()
        for tag, value in (("username", user), ("password", password)):
            x, y = self.find(tag)
            # Use stdin for the ephemeral password. Never put it in process arguments.
            self.adb("shell", "-T", input=f"input tap {x} {y}\nsleep 0.6\n"
                     f"input text {value}\nsleep 0.3\n"
                     "if dumpsys input_method | grep -F mInputShown=true >/dev/null; then input keyevent BACK; fi\n")
            time.sleep(0.4)
        self.shell("input", "tap", *self.find("login_button"))
        self.shell("input", "tap", *self.find(start_tag))
        self.ptt = self.find("ptt_button")
        print(f"{self.serial} logged in as {user}, listening requested", flush=True)

    def prepare(self, user, folder, *, microphone=True, start_tag="listen_switch"):
        self.launch(microphone=microphone)
        self.login(user, folder, start_tag)

    def screenshot(self, state):
        folder = ROOT / "artifacts"
        folder.mkdir(exist_ok=True)
        with (folder / (state + ".png")).open("wb") as file:
            subprocess.run(["adb", "-s", self.serial, "exec-out", "screencap", "-p"],
                           stdout=file, check=True, timeout=10)

    def logs(self):
        return self.adb("logcat", "-d", "--pid=" + self.pid, "-v", "raw", "-s", "SmartTalkieRTC")

    def stats(self):
        entries = COUNTERS.findall(self.logs())
        if not entries or entries[-1][1] != "connected":
            return None
        connection, _, sent, received, mic = entries[-1]
        return Stats(connection, int(sent), int(received), mic == "true")

    def press(self, duration=3800):
        self.shell("input", "swipe", *self.ptt, *self.ptt, str(duration))

    def mic_events(self):
        log = self.logs()
        return log.count("microphone_started"), log.count("microphone_stopped")


def measure(phones):
    stats = [p.stats() for p in phones]
    if not all(stats):
        raise RuntimeError("Not all three RTC connections are ready")
    return stats


def round_trip(phones, contenders):
    before = measure(phones)
    events = [p.mic_events() for p in phones]
    if any(s.capturing for s in before):
        raise RuntimeError("A microphone was active at rest")
    with ThreadPoolExecutor() as pool:
        presses = [pool.submit(phones[i].press) for i in contenders]
        if contenders == [0]:
            time.sleep(0.7)
            # The other phone touches and releases while the speaker is active.
            phones[1].press(300)
            shots = [pool.submit(phones[i].screenshot, label)
                     for i, label in enumerate(("speaking", "listening"))]
            time.sleep(1.4)
            for shot in shots:
                shot.result()
        else:
            time.sleep(2.7)
        during = measure(phones)
        for press in presses:
            press.result()
    time.sleep(2.1)
    after = measure(phones)
    active = [i for i, s in enumerate(during) if s.capturing]
    if len(active) != 1 or active[0] not in contenders:
        raise RuntimeError(f"Expected one speaker from {contenders}, got {active}")
    winner = active[0]
    deltas = []
    for i, (a, b, c) in enumerate(zip(before, during, after)):
        if a.connection != b.connection or a.connection != c.connection or c.capturing:
            raise RuntimeError("Reconnected or recording remained enabled after release")
        sent, received = c.sent - a.sent, c.received - a.received
        if (i == winner and (sent <= 0 or received != 0)) or (i != winner and (received <= 0 or sent != 0)):
            raise RuntimeError(f"Unexpected RTP on {phones[i].serial}: sent={sent} received={received}")
        event_delta = tuple(x - y for x, y in zip(phones[i].mic_events(), events[i]))
        if event_delta != ((1, 1) if i == winner else (0, 0)):
            raise RuntimeError(f"Unexpected AudioRecord start/stop on {phones[i].serial}: {event_delta}")
        deltas.append((sent, received))
    print(f"Speaker {phones[winner].serial}, RTP deltas (sent, received) {deltas}", flush=True)
    # Local regression threshold. A brief ICE disconnect used to cost ~50 packets.
    for i, (_, received) in enumerate(deltas):
        if i != winner and received < 0.95 * deltas[winner][0]:
            raise RuntimeError(f"Excessive local packet loss on {phones[i].serial}")


def hold_to_limit(phones):
    speaker = phones[0]
    start = time.monotonic()
    before = speaker.mic_events()
    speaker.shell("input", "motionevent", "DOWN", *speaker.ptt)
    try:
        for elapsed in (4, 56, 63):
            time.sleep(max(0, start + elapsed - time.monotonic()))
            samples = measure(phones)
            if [s.capturing for s in samples] != [elapsed < 60, False, False]:
                raise RuntimeError(f"Unexpected capture at {elapsed}s: {samples}")
            if elapsed == 56:
                speaker.screenshot("countdown")
        after = speaker.mic_events()
        if after != (before[0] + 1, before[1] + 1):
            raise RuntimeError("The hard time limit did not stop AudioRecord")
        print("60 s limit: active at 56 s, stopped at 63 s without lifting the finger.")
    finally:
        speaker.shell("input", "motionevent", "UP", *speaker.ptt)


def check_interruptions(phones, folder):
    speaker = phones[0]
    for cause in ("background", "replaced"):
        before = speaker.mic_events()
        speaker.shell("input", "motionevent", "DOWN", *speaker.ptt)
        try:
            time.sleep(2)
            if not measure(phones)[0].capturing:
                raise RuntimeError("Could not start interruption test")
            if cause == "background":
                speaker.shell("input keyevent HOME")
            else:
                body = json.dumps({"username": "alice", "device_id": str(uuid.uuid4()),
                                   "password": (folder / "alice.password").read_text().strip()})
                conn = http.client.HTTPConnection("127.0.0.1", 17880, timeout=5)
                try:
                    conn.request("POST", "/api/login", body, {"Content-Type": "application/json"})
                    if conn.getresponse().status != 200:
                        raise RuntimeError("Second device login failed")
                finally:
                    conn.close()
            time.sleep(1.5)
            if speaker.mic_events() != (before[0] + 1, before[1] + 1):
                raise RuntimeError(f"Microphone did not stop on {cause}")
        finally:
            speaker.shell("input", "motionevent", "UP", *speaker.ptt)
        if cause == "background":
            speaker.shell("am", "start", "-W", "-n", PACKAGE + "/com.smarttalkie.MainActivity")
            time.sleep(2)
            if measure(phones)[0].capturing:
                raise RuntimeError("Microphone resumed automatically")
        else:
            speaker.find("login_button")
        print(f"Interruption {cause}: AudioRecord stopped, user action required to talk again.")


@contextmanager
def profile_server(child, enabled):
    """Sample only the Go server's resident size and CPU time, excluding build and seed."""
    if not enabled:
        yield
        return
    samples = []
    stop = threading.Event()

    def record():
        info = subprocess.check_output(
            ["ps", "-p", str(child.pid), "-o", "rss=", "-o", "time="], text=True)
        rss_kib, cpu = info.split()
        seconds = 0
        for part in cpu.split(":"):
            seconds = seconds * 60 + float(part)
        samples.append((time.monotonic(), int(rss_kib), seconds))

    def sample():
        while not stop.wait(0.5):
            record()

    record()
    with ThreadPoolExecutor(max_workers=1) as executor:
        job = executor.submit(sample)
        try:
            yield
        finally:
            stop.set()
        job.result()
    record()
    elapsed = samples[-1][0] - samples[0][0]
    cpu = samples[-1][2] - samples[0][2]
    peak = max(row[1] for row in samples) / 1024
    print(f"Go server GOMAXPROCS={os.getenv('GOMAXPROCS', 'default')}: "
          f"{elapsed:.1f}s elapsed, {cpu:.2f}s CPU ({100 * cpu / elapsed:.2f}% of one core), "
          f"peak sampled RSS {peak:.1f} MiB over {len(samples)} samples")


def run(extended=False, races=1, profile=False):
    running = devices()
    names = ["Talkie_A", "Talkie_B", "Talkie_C"]
    if not all(name in running for name in names) or not APK.is_file():
        raise RuntimeError("Build the debug APK and run tools/emulators.py start --count 3")
    phones = [Phone(running[name]) for name in names]
    with server() as (folder, child), profile_server(child, profile):
        try:
            with ThreadPoolExecutor() as pool:
                jobs = [pool.submit(p.prepare, user, folder) for p, user in zip(phones, MEMBERS)]
                for job in jobs:
                    job.result()
            for _ in range(15):
                if all(p.stats() for p in phones):
                    break
                time.sleep(1)
            measure(phones)
            time.sleep(7)
            measure(phones)
            if any("microphone_started" in p.logs() for p in phones):
                raise RuntimeError("AudioRecord started before the first grant")
            phones[0].screenshot("ready")
            round_trip(phones, [0])
            round_trip(phones, [1])
            listener = measure(phones)[2]
            phones[2].shell("input keyevent SLEEP")
            time.sleep(2)
            if "mWakefulness=Asleep" not in phones[2].shell("dumpsys power"):
                raise RuntimeError("Listener C did not enter screen-off state")
            for index in range(races):
                print(f"Contention {index + 1}/{races}", flush=True)
                round_trip(phones, [0, 1])
            screen_off = measure(phones)[2]
            if (screen_off.connection != listener.connection or screen_off.received <= listener.received
                    or "media_switch" in phones[2].logs()):
                raise RuntimeError("Screen-off listener changed media direction or lost audio")
            if extended:
                hold_to_limit(phones)
                round_trip(phones, [1])
                check_interruptions(phones, folder)
            for phone in phones:
                log = phone.logs()
                if log.count("microphone_started") != log.count("microphone_stopped"):
                    raise RuntimeError("AudioRecord lifecycle mismatch")
            print("Three-device RTP, contention, release and short screen-off receive passed.")
        finally:
            phones[2].wake()
            for phone in phones:
                phone.shell("am", "force-stop", PACKAGE)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--extended", action="store_true", help="Hold through the 60 s limit")
    parser.add_argument("--races", type=int, default=1, help="Number of simultaneous presses")
    parser.add_argument("--profile", action="store_true", help="Sample server RSS and CPU using ps")
    options = parser.parse_args()
    if options.races < 1:
        parser.error("--races must be positive")
    run(options.extended, options.races, options.profile)
