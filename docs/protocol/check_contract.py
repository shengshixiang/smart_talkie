#!/usr/bin/env python3
"""Offline documentation checks; does not claim implementation conformance."""
import json
from pathlib import Path
import re
import ast


def main():
    text = Path(__file__).with_name("README.md").read_text(encoding="utf-8")
    examples = re.findall(r"```json\n(.*?)\n```", text, re.DOTALL)
    assert examples, "No standalone JSON examples"
    signal_types = set()
    for number, example in enumerate(examples, 1):
        value = json.loads(example)
        assert isinstance(value, dict), f"Example {number} must be an object"
        if "type" in value:
            assert value.get("v") == 1, f"Example {number} must use protocol v1"
            signal_types.add(value["type"])
            if value["type"] in {"floor_request", "floor_cancel", "floor_release",
                                  "floor_granted", "floor_denied", "floor_cancelled",
                                  "floor_revoked"}:
                assert value.get("request_id"), f"Example {number} lacks request_id"
            if value["type"] in {"floor_release", "floor_granted", "floor_revoked"}:
                assert value.get("lease_id"), f"Example {number} lacks lease_id"
    required_signals = {"welcome", "client_state", "ping", "pong", "floor_request",
                        "floor_cancel", "floor_release", "floor_granted", "floor_denied",
                        "floor_cancelled", "floor_revoked", "state", "error",
                        "session_revoked", "rtc_offer", "rtc_answer", "rtc_ice"}
    assert required_signals <= signal_types, required_signals - signal_types
    for required in (
        ":9443/talkie/", "127.0.0.1:17880:8080", "GET /healthz", "/admin/api/",
        "7882:7882/udp", "7881:7881/tcp", "proxy_pass http://127.0.0.1:17880/;",
        "TALKIE_PUBLIC_URL", "TALKIE_ICE_IPS", "TALKIE_DB_PATH", "TALKIE_ALLOW_HTTP",
        "TALKIE_SESSION_TTL_SECONDS", "1..2592000", "GATHER_ONCE", "IceRound",
        "SESSION_EXPIRED", "RemoteAddr", "SetICETimeouts", "13项修正源码标记",
        "TALKIE_UDP_ADDR=127.0.0.1:7882", "TALKIE_TCP_ADDR=127.0.0.1:7881",
        "TALKIE_ICE_IPS=10.0.2.2", "talkie-data:/data", "10001:10001",
        "init-admin --username", "create-user --username", "--password-file",
        "--totp-secret-file", "ptt_button", "testTagsAsResourceId",
        "SmartTalkieRTC", "packetsSent", "packetsReceived", "10.0.2.2:17880/",
        "2500", "2600ms", "60000", "NO_LISTENERS", "不排队", "不得恢复",
    ):
        assert required in text, f"Missing contract anchor: {required}"
    assert "```" not in re.sub(r"```.*?```", "", text, flags=re.DOTALL), "Unclosed fence"
    for path in Path(__file__).parent.iterdir():
        if path.is_file():
            source = path.read_text(encoding="utf-8")
            assert source.endswith("\n"), f"Missing final newline: {path.name}"
            assert all(line == line.rstrip() for line in source.splitlines()), f"Trailing whitespace: {path.name}"
            if path.suffix == ".py":
                ast.parse(source, filename=str(path))
    # Deprecated names can be discussed, but not used as assignments in examples.
    for old in ("TALKIE_PUBLIC_BASE_URL", "TALKIE_PUBLIC_IP", "TALKIE_ICE_PUBLIC_IP",
                "TALKIE_DEV_MODE", "TALKIE_ICE_UDP_PORT", "TALKIE_ICE_TCP_PORT"):
        assert not re.search(rf"^\s*(?:export )?{old}\s*[:=]", text, flags=re.MULTILINE), old
    print(f"PASS: {len(examples)} JSON examples; {len(signal_types)} signal types; required contract anchors")
    print("Scope: offline documentation only; implementation and device tests not run")


if __name__ == "__main__":
    main()
