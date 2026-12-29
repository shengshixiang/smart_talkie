#!/usr/bin/env python3
"""Inventory source without importing, building, executing or opening listeners."""
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re


def main():
    root = Path(__file__).resolve().parents[2]
    files = sorted((root / "server").rglob("*.go"))
    files += sorted((root / "android/app/src/main").rglob("*.kt"))
    files += [path for path in (root / "server/internal/talkie/admin.html", root / "server/Dockerfile") if path.is_file()]
    inventory = []
    for path in files:
        data = path.read_bytes()
        source = data.decode("utf-8")
        inventory.append({
            "path": str(path.relative_to(root)),
            "sha256": hashlib.sha256(data).hexdigest(),
            "lines": len(source.splitlines()),
        })
    hub = (root / "server/internal/talkie/hub.go").read_text()
    runtime = (root / "android/app/src/main/java/com/smarttalkie/TalkieRuntime.kt").read_text()
    # These are lexical findings, not an AST proof or evidence the branches run.
    go_inbound = sorted(set(re.findall(r'case ((?:"[^"\n]+"\s*,?\s*)+):', hub)))
    go_inbound = sorted({item for group in go_inbound for item in re.findall(r'"([^"]+)"', group)})
    go_outbound = sorted(set(re.findall(r'"type"\s*:\s*"([^"]+)"', hub)))
    android_outbound = sorted(set(re.findall(r'\bsend\("([^"]+)"', runtime)))
    android_inbound = sorted(set(re.findall(r'^\s*"([^"]+)"\s*->', runtime, re.MULTILINE)))
    http_path = root / "server/internal/talkie/http.go"
    http_source = http_path.read_text() if http_path.is_file() else ""
    config = (root / "server/internal/talkie/config.go").read_text()
    cli = (root / "server/cmd/talkie/main.go").read_text()
    media = (root / "server/internal/talkie/media.go").read_text()
    store = (root / "server/internal/talkie/store.go").read_text()
    rtc = (root / "android/app/src/main/java/com/smarttalkie/RtcAudio.kt").read_text()
    ice_round = (root / "android/app/src/main/java/com/smarttalkie/IceRound.kt").read_text()
    protocol = (root / "android/app/src/main/java/com/smarttalkie/Protocol.kt").read_text()
    review_checks = {
        "ttl_default_30_days_and_bounds": all(s in config for s in ("30 * 24 * time.Hour", "TALKIE_SESSION_TTL_SECONDS", "seconds < 1 || seconds > 2592000")),
        "secret_exact_mode_0600": "info.Mode().Perm() != 0600" in cli,
        "public_url_trims_trailing_slash": 'c.PublicURL = strings.TrimRight(c.PublicURL, "/")' in config,
        "cookie_scope_and_attributes": all(s in http_source for s in ('"/admin/"', 'Name: "talkie_admin"', 'Path: s.adminPath()', 'Secure: s.base.Scheme == "https"', 'HttpOnly: true', 'SameSite: http.SameSiteStrictMode')),
        "expired_http_and_upgrade_use_auth_error": all(s in http_source for s in ("err == ErrExpired", 'code = "SESSION_EXPIRED"', 'httpError(w, 401, code')) and http_source.count("authError(w, err)") == 2 and "authError(w, err)" in hub and "return User{}, ErrExpired" in store,
        "active_ws_expiry_reason_close": bool(re.search(r'closeLocked\(p, 4001, message\{[^\n]+"reason": "EXPIRED"', hub)),
        "remoteaddr_and_account_independent_keys": all(s in http_source for s in ("r.RemoteAddr", 'kind + ":ip:" + host', 'kind + ":user:" + username', 'Failures >= 5', 'time.Minute')) and not any(s in http_source for s in ('Header.Get("X-Forwarded-For")', 'Header.Get("X-Real-IP")', 'Header.Get("Forwarded")')),
        "gather_once": "GATHER_ONCE" in rtc and "GATHER_CONTINUALLY" not in rtc,
        "local_and_remote_ice_rounds": all(s in rtc for s in ("private val localIce = IceRound", "private val remoteIce = IceRound", "localIce.accept(null)", "remoteIce.accept(c)", "localIce.ready()", "remoteIce.ready()", "localIce.close(); remoteIce.close()")),
        "ice_round_terminal_dedup_limit": all(s in ice_round for s in ("if (ended) return Result.DUPLICATE", "if (ended) return Result.AFTER_END", "seen.size >= 256", "pending.add(candidate)", "if (closed) return Result.CLOSED")),
        "runtime_passes_remote_null_eoc": 'rtc?.remoteCandidate(if (o.isNull("candidate")) null else IceCandidate(' in runtime,
        "pion_default_ice_timeout": "SetICETimeouts(" not in media,
        "independent_floor_lease_unchanged": all(s in (root / "server/internal/talkie/floor.go").read_text() for s in ("2500 * time.Millisecond", "60 * time.Second")),
    }
    report = {
        "captured_at_utc": datetime.now(timezone.utc).isoformat(),
        "scope": "read-only lexical source inventory; no build, HTTP/WS, Pion or device execution",
        "files": inventory,
        "go_inbound_case_strings": go_inbound,
        "go_outbound_types": go_outbound,
        "android_outbound_types": android_outbound,
        "android_inbound_branch_strings": android_inbound,
        "android_protocol_types": sorted(set(re.findall(r'"([a-z_]+)"\s+to\s+listOf\(', protocol))),
        "review_checks_lexical_only": review_checks,
        "go_has_main": any(re.search(r'\bfunc\s+main\s*\(', p.read_text()) for p in files if p.suffix == ".go"),
        "go_has_http_handler_registration": any(re.search(r'\b(?:HandleFunc|Handle)\s*\(', p.read_text()) for p in files if p.suffix == ".go"),
        "server_dockerfile_exists": (root / "server/Dockerfile").is_file(),
        "http_routes": re.findall(r'mux\.HandleFunc\("([^"]+)"', http_source),
        "admin_response_has_disabled_inversion": bool(re.search(r'"disabled"\s*:\s*!u\.Enabled', http_source)),
        "admin_patch_has_disabled_inversion": bool(re.search(r'value\s*:=\s*!\*req\.Disabled', http_source)),
    }
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
