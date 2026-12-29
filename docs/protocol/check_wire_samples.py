#!/usr/bin/env python3
"""Validate offline wire shapes; fixtures do not assert endpoint implementation."""
import copy
import json
from pathlib import Path
import re
import uuid


def require(value, key, kind):
    assert key in value, f"Missing {key}"
    assert type(value[key]) is kind, f"Wrong type for {key}"
    if kind is str:
        assert value[key], f"Empty {key}"


def user(value, admin=False):
    for key in ("id", "username", "display_name"):
        require(value, key, str)
    if admin:
        require(value, "disabled", bool)
        require(value, "online", bool)


def floor(value):
    for key in ("holder_id", "request_id", "lease_id"):
        require(value, key, str)
    for key in ("granted_at_ms", "lease_expires_at_ms", "talk_deadline_ms"):
        require(value, key, int)
    assert value["granted_at_ms"] < value["lease_expires_at_ms"] <= value["talk_deadline_ms"]
    assert value["talk_deadline_ms"] - value["granted_at_ms"] <= 60000


def signal(value):
    require(value, "v", int)
    assert value["v"] == 1
    require(value, "type", str)
    kind = value["type"]
    if kind.startswith("floor_"):
        require(value, "request_id", str)
        uuid.UUID(value["request_id"])
    if kind in {"floor_release", "floor_granted", "floor_revoked"}:
        require(value, "lease_id", str)
    if kind in {"welcome", "state"}:
        require(value, "state_version", int)
        require(value, "server_time_ms", int)
        require(value, "members", list)
        assert "floor" in value
        if value["floor"] is not None:
            floor(value["floor"])
        for member in value["members"]:
            for key in ("id", "display_name"):
                require(member, key, str)
            for key in ("listening", "rtc_ready"):
                require(member, key, bool)
        if kind == "welcome":
            for key in ("connection_id", "self_id"):
                require(value, key, str)
            for key, expected in (("heartbeat_interval_ms", 1000), ("heartbeat_timeout_ms", 2500), ("max_talk_ms", 60000)):
                require(value, key, int)
                assert value[key] == expected
    elif kind == "client_state":
        for key in ("listening", "foreground", "audio_ready"):
            require(value, key, bool)
    elif kind in {"ping", "pong"}:
        require(value, "seq", int)
        if kind == "pong":
            require(value, "server_time_ms", int)
        if "lease_id" in value:
            require(value, "lease_id", str)
            require(value, "request_id" if kind == "ping" else "lease_expires_at_ms", str if kind == "ping" else int)
    elif kind == "floor_granted":
        floor(value)
        require(value, "state_version", int)
    elif kind == "floor_denied":
        assert value["code"] in {"BUSY", "NO_LISTENERS", "NOT_READY", "NOT_FOREGROUND", "CANCELLED", "RATE_LIMITED"}
    elif kind == "floor_revoked":
        assert value["reason"] in {"RELEASED", "CANCELLED", "LEASE_EXPIRED", "MAX_DURATION", "DISCONNECTED", "NO_LISTENERS", "NOT_FOREGROUND", "AUDIO_INTERRUPTED", "SESSION_REVOKED"}
        require(value, "state_version", int)
    elif kind in {"rtc_offer", "rtc_answer"}:
        require(value, "sdp", str)
        assert len(value["sdp"].encode()) <= 65536
    elif kind == "rtc_ice":
        assert "candidate" in value
        if value["candidate"] is None:
            assert value.get("sdp_mid") is None and value.get("sdp_mline_index") is None
        else:
            for key in ("candidate", "sdp_mid"):
                require(value, key, str)
            require(value, "sdp_mline_index", int)
    elif kind == "error":
        require(value, "code", str)
        require(value, "message", str)
    elif kind == "session_revoked":
        assert value["reason"] in {"LOGOUT", "REPLACED", "DISABLED", "PASSWORD_RESET", "KICKED", "EXPIRED"}
    else:
        assert kind in {"floor_request", "floor_cancel", "floor_release", "floor_cancelled"}


def reject(check, value):
    try:
        check(value)
    except (AssertionError, KeyError, ValueError):
        return
    raise AssertionError(f"Invalid sample accepted: {value}")


def main():
    text = Path(__file__).with_name("README.md").read_text()
    samples = [json.loads(body) for body in re.findall(r"```json\n(.*?)\n```", text, re.DOTALL)]
    signals = [sample for sample in samples if "type" in sample]
    for sample in signals:
        signal(sample)
    grant = copy.deepcopy(next(sample for sample in signals if sample["type"] == "floor_granted"))
    missing_lease = copy.deepcopy(grant)
    missing_lease["floor_id"] = missing_lease.pop("lease_id")
    too_long = copy.deepcopy(grant)
    too_long["talk_deadline_ms"] = too_long["granted_at_ms"] + 60001
    for invalid in (missing_lease, too_long, {"v": True, "type": "ping", "seq": 1},
                    {"v": 1, "type": "ping", "seq": 2, "lease_id": "l_01"},
                    {"v": 1, "type": "client_state", "listening": True, "foreground": True, "audio_ready": 1}):
        reject(signal, invalid)
    admin = {"id": "u_1", "username": "alice", "display_name": "妈妈", "disabled": False, "online": False}
    user(admin, admin=True)
    wrong_flag = copy.deepcopy(admin)
    wrong_flag["enabled"] = not wrong_flag.pop("disabled")
    reject(lambda value: user(value, admin=True), wrong_flag)
    snapshot = json.loads(Path(__file__).with_name("source_snapshot.json").read_text())
    client_types = {"client_state", "ping", "floor_request", "floor_cancel", "floor_release", "rtc_offer", "rtc_ice"}
    server_types = {"welcome", "state", "pong", "floor_granted", "floor_denied", "floor_cancelled",
                    "floor_revoked", "rtc_answer", "rtc_ice", "session_revoked", "error"}
    assert client_types <= set(snapshot["go_inbound_case_strings"])
    assert client_types == set(snapshot["android_outbound_types"])
    assert server_types == set(snapshot["go_outbound_types"])
    assert server_types <= set(snapshot["android_inbound_branch_strings"])
    assert client_types | server_types == set(snapshot["android_protocol_types"])
    checks = snapshot["review_checks_lexical_only"]
    assert all(checks.values()), [name for name, passed in checks.items() if not passed]
    print(f"PASS: {len(signals)} README signaling examples; 1 admin shape; 6 negative fixtures")
    print("PASS: captured source strings cover 7 client and 11 server event types (lexical check only)")
    print(f"PASS: 17 Android Protocol types; {len(checks)} latest-fix source anchors (lexical check only)")
    print("Scope: decoded offline JSON only; authorization, database inversion and actual wire behavior not exercised")


if __name__ == "__main__":
    main()
