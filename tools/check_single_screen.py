#!/usr/bin/env python3
"""Check the single-screen layout on three disposable API 34 Talkie AVDs."""
from concurrent.futures import ThreadPoolExecutor
import time

from check_android import APK, MEMBERS, PACKAGE, Phone, devices, server

# 320 × 568 dp, normal phone and 720 × 1024 dp tablet.
SIZES = [("small", "640x1136", 320), ("phone", "1080x2400", 420), ("tablet", "1440x2048", 320)]


def verify(phone, label, login):
    expected = ({"username", "password", "login_button", "advanced_settings"} if login else
                {"listen_switch", "overlay_switch", "ptt_button", "settings_button"})
    for _ in range(3):
        nodes = phone.screen()
        tags = {n.get("resource-id", "").split("/")[-1] for n in nodes}
        if expected <= tags:
            break
        time.sleep(.5)
    phone.screenshot("v03-" + label)
    scroll = [n.get("bounds") for n in nodes if n.get("scrollable") == "true"
              and n.get("class") != "android.widget.EditText"]
    if expected - tags or scroll:
        raise RuntimeError(f"{label}: missing {expected-tags}, scroll containers {scroll}")
    print(label, "all controls on screen", flush=True)


def rotate(phone, wide):
    phone.shell("wm user-rotation lock 1; cmd uimode night yes" if wide
                else "wm user-rotation lock 0; cmd uimode night no")
    time.sleep(1.6)


def check(phone, user, folder, size):
    name, dimensions, density = size
    if ("Override" in phone.shell("wm size; wm density") or phone.shell("wm user-rotation") != "free"
            or phone.shell("cmd uimode night") != "Night mode: no"):
        raise RuntimeError("Expected default display settings on " + phone.serial)
    phone.wake()
    try:
        phone.shell(f"wm size {dimensions}; wm density {density}")
        rotate(phone, False)
        phone.launch(microphone=name != "small")
        verify(phone, name + "-login", True)
        rotate(phone, True)
        verify(phone, name + "-login-wide", True)
        rotate(phone, False)
        phone.login(user, folder)
        time.sleep(4)
        verify(phone, name + "-home", False)
        rotate(phone, True)
        verify(phone, name + "-home-wide", False)
        rotate(phone, False)
        phone.shell("input", "tap", *phone.find("settings_button"))
        time.sleep(.6)
        phone.screenshot("v03-" + name + "-settings")
        phone.shell("input", "tap", *phone.find("overlay_settings"))
        time.sleep(.6)
        phone.screenshot("v03-" + name + "-overlay")
    finally:
        phone.shell("am", "force-stop", PACKAGE)
        phone.shell("wm user-rotation free; wm size reset; wm density reset; cmd uimode night no")


def run():
    avds = devices()
    names = ("Talkie_A", "Talkie_B", "Talkie_C")
    if not APK.is_file() or not all(name in avds for name in names):
        raise RuntimeError("Build the debug APK and run tools/emulators.py start --count 3")
    with server() as (folder, _), ThreadPoolExecutor(max_workers=3) as pool:
        jobs = [pool.submit(check, Phone(avds[name]), user, folder, size)
                for name, user, size in zip(names, MEMBERS, SIZES)]
        for job in jobs:
            job.result()


if __name__ == "__main__":
    run()
