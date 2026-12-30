#!/usr/bin/env python3
"""Read-only live-source audit plus offline execution of production Kotlin components.

No source snapshots, servers, credentials, network, devices or repository build output.
Android visibility and wire I/O are stubbed, not product integration proof.
"""
import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile


ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "android/app/src/main/java/com/smarttalkie"


def require(condition, message):
    if not condition:
        raise AssertionError(message)


def audit():
    contract = (JAVA / "OverlayContract.kt").read_text()
    for signature in (
        "fun press(): String?", "fun release(requestId: String, reason: String)",
        "fun close()", "fun unavailable()", "fun show(options: OverlayOptions, frame: OverlayFrame)",
        "fun hide()", "fun resetPosition()", "fun isHeldAndVisible(): Boolean",
    ):
        require(signature in contract, f"Formal interface changed; review required: {signature}")
    require("attached/visible window and a live, uncancelled hold" in contract,
            "Formal held/visible semantics changed; review required")
    protocol = (JAVA / "Protocol.kt").read_text()
    for wire in (
        '"client_state" to listOf("listening", "foreground", "audio_ready")',
        '"floor_request" to listOf("request_id")',
        '"floor_cancel" to listOf("request_id")',
        '"floor_release" to listOf("request_id", "lease_id")',
        '.put("v", 1)',
    ):
        require(wire in protocol, f"v1 wire shape changed: {wire}")
    hub = (ROOT / "server/internal/talkie/hub.go").read_text()
    sections = {
        "server required state booleans": (hub, ["m.Listening == nil || m.Foreground == nil || m.AudioReady == nil"]),
        "server stores and revokes qualification": (hub, ["p.foreground = *m.Foreground", 'h.revokeLocked(h.floor.Revoke(p.id), "NOT_FOREGROUND")']),
        "server request foreground gate": (hub[hub.index('case "floor_request", "floor_cancel", "floor_release":'):],
                                           ['if !p.foreground {', 'code = "NOT_FOREGROUND"', 'h.floor.Acquire(']),
        "server packet admission gate": (hub[hub.index('func (h *Hub) forward('):hub.index('func (h *Hub) mediaWriteLoop(')],
                                         ['case !p.foreground:', 'case !h.floor.Allowed(p.id, now):']),
        "server final write gate": (hub[hub.index('func (h *Hub) mediaWriteLoop('):],
                                    ['!source.foreground', 'h.floor.LockAllowed(source.id, job.leaseID, now)']),
    }
    for name, (source, anchors) in sections.items():
        require(all(anchor in source for anchor in anchors), f"Source review needed: {name}")
        print(f"PASS lexical source anchors: {name}", flush=True)
    floor = (ROOT / "server/internal/talkie/floor.go").read_text()
    require(all(anchor in floor for anchor in ('60 * time.Second', '2500 * time.Millisecond',
            'f.remember(owner, req)', 'g.ID != id', 'g.RequestID != req')), "Server lease/cancel anchors changed")
    print("PASS formal OverlayContract signatures and unchanged v1 field names; no new public type", flush=True)
    window = JAVA / "OverlayWindow.kt"
    if window.exists():
        source = window.read_text()
        constructor = re.search(r'class\s+OverlayWindow\s*\(\s*(?:private\s+val\s+)?context\s*:\s*Context\s*,\s*(?:private\s+val\s+)?actions\s*:\s*OverlayActions\s*,?\s*\)\s*:\s*OverlaySurface', source)
        require(constructor is not None, "OverlayWindow constructor differs from (Context, OverlayActions) : OverlaySurface")
        print("PASS lexical OverlayWindow constructor: (Context, OverlayActions) : OverlaySurface", flush=True)
        print("REVIEW REQUIRED actual attachment/visibility, live hold, callbacks and Android behavior", flush=True)
    else:
        print("PENDING OverlayWindow.kt absent: constructor and actual held/visible behavior unverified", flush=True)
    runtime = (JAVA / "TalkieRuntime.kt").read_text()
    connected = "OverlayActions" in runtime and "isHeldAndVisible()" in runtime
    print("PRESENT, REVIEW REQUIRED" if connected else "PENDING", "TalkieRuntime overlay wiring; lexical presence is not semantic proof", flush=True)
    if connected:
        require(re.search(r'if\s*\(!interaction\.pressOverlay\(id, heldOverlay\(\)\)\)\s*\{\s*syncInteraction\(\)\s*return null', runtime),
                "Runtime failed overlay press must synchronously sync real eligibility before returning null")
        print("PASS lexical Runtime failed-press sync before null return (not Android execution)", flush=True)
    print("Scope: live source strings only; no Go/Android execution or wire traffic", flush=True)


def compiler_lib():
    gradle = shutil.which("gradle")
    require(gradle is not None, 'gradle missing; source "$HOME/.local/share/smart-talkie/env.sh" first')
    lib = Path(gradle).resolve().parents[1] / "lib"
    require(any(lib.glob("kotlin-compiler-embeddable-*.jar")), f"Kotlin compiler unavailable in {lib}")
    return lib


def compile_and_run():
    lib = compiler_lib()
    compiler_cp = os.pathsep.join(str(p) for p in sorted(lib.glob("*.jar")))
    stdlib = next(lib.glob("kotlin-stdlib-*.jar"))
    with tempfile.TemporaryDirectory(prefix="smart-talkie-overlay-v1-") as temporary:
        classes = Path(temporary) / "classes"
        sources = [JAVA / name for name in ("FloorMachine.kt", "OverlayContract.kt", "PttInteraction.kt", "OverlayGesture.kt")]
        for path in sources:
            require(path.is_file(), f"Production component missing: {path}; no reference model substituted")
        sources += [Path(__file__).with_name("OverlayV1Compatibility.kt")]
        subprocess.run(["java", "-cp", compiler_cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                        "-no-stdlib", "-no-reflect", "-classpath", str(stdlib), "-d", str(classes),
                        *map(str, sources)], check=True, cwd=ROOT)
        subprocess.run(["java", "-cp", os.pathsep.join((str(classes), str(stdlib))),
                        "com.smarttalkie.OverlayV1CompatibilityKt"], check=True, cwd=ROOT)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--audit-only", action="store_true", help="Skip offline Kotlin execution")
    args = parser.parse_args()
    audit()
    if not args.audit_only:
        try:
            compile_and_run()
        except subprocess.CalledProcessError as error:
            print(f"FAIL Kotlin compilation/execution, exit {error.returncode}; see diagnostic above", file=sys.stderr)
            sys.exit(error.returncode)
