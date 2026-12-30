#!/usr/bin/env python3
"""Verify listen-only, denial and a deferred grant on disposable Talkie AVDs."""
from concurrent.futures import ThreadPoolExecutor
import time
import xml.etree.ElementTree as ET

from check_android import APK, MEMBERS, PACKAGE, Phone, center, devices, measure, round_trip, server


def wait_for(predicate, message, timeout=15):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if predicate():
            return
        time.sleep(.3)
    raise RuntimeError(message)


def deny_microphone(phone):
    phone.shell("input", "tap", *phone.ptt)
    for _ in range(3):
        xml = phone.adb("exec-out", "uiautomator", "dump", "/dev/tty")
        if "</hierarchy>" not in xml:
            continue
        root = ET.fromstring(xml.split("</hierarchy>")[0] + "</hierarchy>")
        for node in root.iter("node"):
            if node.get("resource-id", "").endswith(":id/permission_deny_button"):
                phone.shell("input", "tap", *center(node))
                return
    raise RuntimeError("Expected Android's microphone permission dialog after an explicit tap")


def run():
    avds = devices()
    names = ("Talkie_A", "Talkie_B", "Talkie_C")
    if not APK.is_file() or not all(name in avds for name in names):
        raise RuntimeError("Build the debug APK and run tools/emulators.py start --count 3")
    phones = [Phone(avds[name]) for name in names]
    sender, listener, upgrade = phones
    with server() as (folder, _):
        try:
            with ThreadPoolExecutor(max_workers=3) as pool:
                jobs = [pool.submit(phone.prepare, user, folder, microphone=phone is sender,
                                    start_tag="ptt_button" if phone is listener else "listen_switch")
                        for phone, user in zip(phones, MEMBERS)]
                for job in jobs:
                    job.result()
                wait_for(lambda: all(p.stats() for p in phones), "RTC did not connect")
                before = measure(phones)
                deny_microphone(listener)
                time.sleep(6.5)
                for phone in (listener, upgrade):
                    log = phone.logs()
                    if log.count("media_start sender=false") != 1 or "media_start sender=true" in log:
                        raise RuntimeError("Expected exactly one receive-only negotiation")
                    if "microphone_error" in log or "floor_request" in log or phone.mic_events() != (0, 0):
                        raise RuntimeError("A permission request triggered microphone activity")
                if not any("开启麦克风" in n.get("text", "") + n.get("content-desc", "")
                           for n in listener.screen()):
                    raise RuntimeError("Permission denial did not return to the listen-only UI")

                # Grant C while A still holds the floor. It must finish receiving on
                # the old connection. B should never change its connection at all.
                job = pool.submit(sender.press, 8500)
                wait_for(lambda: "microphone_started" in sender.logs(), "No initial grant", 3)
                upgrade.shell("pm", "grant", PACKAGE, "android.permission.RECORD_AUDIO")
                time.sleep(4)
                during = measure(phones)
                if not during[0].capturing or during[0].sent < 50:
                    raise RuntimeError("Missing outgoing audio during permission change")
                for initial, sample in zip(before[1:], during[1:]):
                    if initial.connection != sample.connection or sample.received < 50 or sample.sent or sample.capturing:
                        raise RuntimeError("Receive-only stream interrupted during speech")
                listener.screenshot("v03-listen-only-receiving")
                print("Uninterrupted receive during grant:", [s.received for s in during[1:]], flush=True)
                job.result()

            def promoted():
                sample = upgrade.stats()
                return sample and sample.connection != before[2].connection

            wait_for(promoted, "No new bidirectional connection after release")
            if upgrade.mic_events() != (0, 0) or upgrade.logs().count("media_switch sender=true") != 1:
                raise RuntimeError("Grant should prepare audio once and never start capture")
            listener.screenshot("v03-listen-only")
            round_trip(phones, [2])
            final = measure(phones)
            if (final[1].connection != before[1].connection or listener.mic_events() != (0, 0)
                    or final[1].sent or any("connection_lost" in p.logs() for p in phones)):
                raise RuntimeError("Unexpected microphone activity or reconnect")
            print("Denied listener received", final[1].received, "packets, zero sent; explicit post-grant speech OK.")
        finally:
            for phone in phones:
                phone.shell("am", "force-stop", PACKAGE)


if __name__ == "__main__":
    run()
