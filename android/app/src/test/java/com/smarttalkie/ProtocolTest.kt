package com.smarttalkie

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ProtocolTest {
    @Test fun canonicalSharedProtocolExamplesParseInProductionDecoder() {
        val contract = generateSequence(File(requireNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .map { File(it, "docs/protocol/README.md") }.first { it.isFile }.readText()
        val frames = Regex("```json\\s*([\\s\\S]*?)```").findAll(contract).mapNotNull {
            val text = it.groupValues[1]
            if (text.contains("\"v\"")) Protocol.parse(text) else null
        }.toList()
        assertEquals(setOf("welcome", "client_state", "ping", "pong", "floor_request", "floor_cancel", "floor_release",
            "floor_granted", "floor_denied", "floor_cancelled", "floor_revoked", "state", "error", "session_revoked",
            "rtc_offer", "rtc_answer", "rtc_ice"), frames.map { it.getString("type") }.toSet())
        assertEquals(1000L, frames.first { it.getString("type") == "welcome" }.getLong("heartbeat_interval_ms"))
        assertEquals(2500L, frames.first { it.getString("type") == "welcome" }.getLong("heartbeat_timeout_ms"))
    }
    @Test fun clientFramesUseSnakeCaseAndNullableEndOfCandidates() {
        val frame = Protocol.frame("floor_release") { put("request_id", "request"); put("lease_id", "lease") }
        assertEquals(setOf("v", "type", "request_id", "lease_id"), frame.keys().asSequence().toSet())
        val ice = Protocol.frame("rtc_ice") {
            put("candidate", org.json.JSONObject.NULL); put("sdp_mid", org.json.JSONObject.NULL); put("sdp_mline_index", org.json.JSONObject.NULL)
        }
        assertTrue(Protocol.parse(ice.toString()).isNull("candidate"))
        val login = Protocol.login("alice", "test-only-placeholder", "installation")
        assertEquals(setOf("username", "password", "device_id"), login.keys().asSequence().toSet())
        assertFalse(login.has("enabled")); assertFalse(login.has("disabled"))
    }
    @Test fun missingLeaseAndOversizedSdpAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { Protocol.frame("floor_release") { put("request_id", "r") } }
        assertThrows(IllegalArgumentException::class.java) { Protocol.frame("ping") { put("seq", 1); put("lease_id", "l") } }
        assertThrows(IllegalArgumentException::class.java) { Protocol.frame("rtc_offer") { put("sdp", "x".repeat(65537)) } }
    }
}
