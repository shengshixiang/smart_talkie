#!/usr/bin/env python3
"""Exercise floating PTT on Talkie_A/B/C only. Uses the disposable local stack."""

import argparse
from concurrent.futures import ThreadPoolExecutor
import re
import time

from check_android import APK, MEMBERS, PACKAGE, Phone, devices, measure, server


def bubble(phone):
    # WindowManager's frame uses the same logical coordinates as input swipe.
    # The raw InputDispatcher frame is rotated on landscape displays.
    report = phone.shell("dumpsys window windows")
    for section in re.split(r"Window #\d+ Window\{", report):
        if "Smart Talkie microphone" not in section.partition("\n")[0]:
            continue
        frame = re.search(r"Frames:.*? frame=\[(\d+),(\d+)\]\[(\d+),(\d+)\]", section)
        if frame and "mViewVisibility=0x0" in section:
            left, top, right, bottom = map(int, frame.groups())
            if right > left and bottom > top:
                return str((left + right) // 2), str((top + bottom) // 2)
    return None


def wait_bubble(phone):
    for _ in range(20):
        point = bubble(phone)
        if point:
            return point
        time.sleep(.25)
    raise RuntimeError(f"{phone.serial} has no visible overlay")


def prepare(phone, user, directory):
    phone.prepare(user, directory)
    if bubble(phone):
        raise RuntimeError("Unexpected overlay inside the app")
    phone.shell("appops", "set", PACKAGE, "SYSTEM_ALERT_WINDOW", "allow")
    phone.shell("input", "tap", *phone.find("overlay_switch"))
    phone.shell("sleep .6; input keyevent HOME")
    phone.ptt = wait_bubble(phone)


def check_gestures(phone):
    initial = phone.logs()
    x, y = phone.ptt
    phone.shell("; ".join([f"input tap {x} {y}"] * 20))
    width = int(phone.shell("wm size").strip().split()[-1].split("x")[0])
    for _ in range(20):
        x, y = wait_bubble(phone)
        start_left = int(x) < width // 2
        target = width * (4 if start_left else 1) // 5
        phone.shell(f"input swipe {x} {y} {target} {y} 260; sleep .15")
        phone.ptt = wait_bubble(phone)
        if (int(phone.ptt[0]) < width // 2) == start_left:
            raise RuntimeError("Drag did not snap to the other edge")
    final = phone.logs()
    if final.count("overlay_down") - initial.count("overlay_down") != 40:
        raise RuntimeError("Missing touches or log buffer rotated")
    for event in ("floor_request", "microphone_started"):
        if final.count(event) != initial.count(event):
            raise RuntimeError(f"Accidental {event} on tap or drag")
    print("20 taps and 20 drags without requests or capture", flush=True)


def check_press(phones, contenders, pool):
    before = [p.mic_events() for p in phones]
    jobs = [pool.submit(phones[i].press, 1500) for i in contenders]
    for job in jobs:
        job.result()
    time.sleep(.6)
    delta = [tuple(x - y for x, y in zip(p.mic_events(), base))
             for p, base in zip(phones, before)]
    if sorted(delta) != [(0, 0), (0, 0), (1, 1)] or delta.index((1, 1)) not in contenders:
        raise RuntimeError(f"Unexpected native microphone events {delta}")


def run(rounds):
    running = devices()
    names = ("Talkie_A", "Talkie_B", "Talkie_C")
    if not APK.is_file() or any(name not in running for name in names):
        raise RuntimeError("Build the debug APK and run tools/emulators.py start --count 3")
    phones = [Phone(running[name]) for name in names]
    with server() as (directory, _):
        try:
            with ThreadPoolExecutor(max_workers=3) as pool:
                jobs = [pool.submit(prepare, p, user, directory)
                        for p, user in zip(phones, MEMBERS)]
                for job in jobs:
                    job.result()
                # Catch timer loops after the three-second idle fade. Stale
                # connection IDs alone cannot prove that heartbeats still run.
                time.sleep(5)
                baseline = measure(phones)
                counts = [p.logs().count("packetsSent=") for p in phones]
                time.sleep(4)
                for p, count in zip(phones, counts):
                    if p.logs().count("packetsSent=") < count + 2 or p.mic_events() != (0, 0):
                        raise RuntimeError(f"Stalled heartbeat or unsolicited recording on {p.serial}")
                check_gestures(phones[0])
                for i in (0, 1):
                    check_press(phones, [i], pool)
                for _ in range(rounds):
                    check_press(phones, [0, 1], pool)
                time.sleep(2)
                for i, (a, b) in enumerate(zip(baseline, measure(phones))):
                    if (a.connection != b.connection or b.capturing or b.received <= a.received
                            or (i < 2) != (b.sent > a.sent)):
                        raise RuntimeError(f"Unexpected RTP or connection state on {phones[i].serial}")
                print(f"Bidirectional RTP and {rounds} exclusive overlay contention rounds passed.")
        finally:
            for phone in phones:
                phone.shell("am", "force-stop", PACKAGE)
                phone.shell("appops", "set", PACKAGE, "SYSTEM_ALERT_WINDOW", "default")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--races", type=int, default=20)
    options = parser.parse_args()
    if options.races < 1:
        parser.error("--races must be positive")
    run(options.races)
