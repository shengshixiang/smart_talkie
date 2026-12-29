package com.smarttalkie

import org.junit.Assert.*
import org.junit.Test

class ServerAddressTest {
    @Test fun preservesProxyPrefixAndPort() {
        val s = ServerAddress("https://home.example:9443/talkie/", false)
        assertEquals("https://home.example:9443/talkie/api/login", s.http("api/login"))
        assertEquals("wss://home.example:9443/talkie/ws", s.webSocket())
    }
    @Test fun onlyExactDebugLoopbacksCanUseCleartext() {
        listOf("127.0.0.1", "10.0.2.2").forEach {
            assertEquals("ws://$it:17880/ws", ServerAddress("http://$it:17880", true).webSocket())
        }
        listOf("http://127.0.0.1:17880", "http://10.0.2.2:17880").forEach { invalid(it, false) }
        listOf("http://localhost:17880", "http://127.0.0.1:80", "http://10.0.2.2:17880/talkie/",
            "http://192.168.1.1:17880", "https://u:p@home.example/", "https://home.example/?token=x",
            "https://home.example/#x", "https://home.example/../", "file:///tmp/x").forEach { invalid(it, true) }
    }
    private fun invalid(value: String, debug: Boolean) {
        try { ServerAddress(value, debug); fail(value) } catch (_: IllegalArgumentException) { }
    }
}
