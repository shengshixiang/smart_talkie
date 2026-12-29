package com.smarttalkie

import org.json.JSONObject

/** Wire names and required fields follow docs/protocol/README.md v1. */
object Protocol {
    const val HEARTBEAT_MS = 1000L
    const val LEASE_MS = 2500L
    const val MAX_TALK_MS = 60_000L
    private val fields = mapOf(
        "welcome" to listOf("connection_id", "self_id", "server_time_ms", "heartbeat_interval_ms", "heartbeat_timeout_ms", "max_talk_ms", "state_version", "members", "floor"),
        "client_state" to listOf("listening", "foreground", "audio_ready"),
        "ping" to listOf("seq"), "pong" to listOf("seq", "server_time_ms"),
        "floor_request" to listOf("request_id"), "floor_cancel" to listOf("request_id"),
        "floor_release" to listOf("request_id", "lease_id"),
        "floor_granted" to listOf("request_id", "lease_id", "holder_id", "granted_at_ms", "lease_expires_at_ms", "talk_deadline_ms", "state_version"),
        "floor_denied" to listOf("request_id", "code"), "floor_cancelled" to listOf("request_id"),
        "floor_revoked" to listOf("request_id", "lease_id", "reason", "state_version"),
        "state" to listOf("state_version", "server_time_ms", "members", "floor"),
        "error" to listOf("code", "message"), "session_revoked" to listOf("reason"),
        "rtc_offer" to listOf("sdp"), "rtc_answer" to listOf("sdp"),
        "rtc_ice" to listOf("candidate", "sdp_mid", "sdp_mline_index"),
    )
    fun frame(type: String, body: JSONObject.() -> Unit = {}): JSONObject =
        JSONObject().put("v", 1).put("type", type).apply(body).also(::validate)
    fun parse(text: String): JSONObject {
        require(text.toByteArray().size <= 128 * 1024)
        return JSONObject(text).also(::validate)
    }
    fun validate(o: JSONObject) {
        require(o.getInt("v") == 1) { "Unsupported protocol" }
        val type = o.getString("type")
        fields[type]?.forEach { require(o.has(it)) { "Missing protocol field" } }
        if (type == "ping") require(o.has("request_id") == o.has("lease_id"))
        if (type == "rtc_offer" || type == "rtc_answer") require(o.getString("sdp").toByteArray().size <= 65536)
        if (type == "rtc_ice") {
            if (o.isNull("candidate")) require(o.isNull("sdp_mid") && o.isNull("sdp_mline_index"))
            else { o.getString("candidate"); o.getString("sdp_mid"); o.getInt("sdp_mline_index") }
        }
    }
    fun login(username: String, password: String, device: String): JSONObject =
        JSONObject().put("username", username).put("password", password).put("device_id", device)
}
