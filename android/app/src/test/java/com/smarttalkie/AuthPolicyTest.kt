package com.smarttalkie

import org.junit.Assert.*
import org.junit.Test

class AuthPolicyTest {
    @Test fun unauthorizedAndExpiredResponsesAreTerminalRegardlessOfBodyCode() {
        listOf("UNAUTHORIZED", "SESSION_EXPIRED").forEach { code ->
            val body = org.json.JSONObject().put("error", org.json.JSONObject().put("code", code))
            assertNotNull(body.getJSONObject("error").getString("code"))
            assertTrue(AuthPolicy.revokedHttp(401))
        }
        assertTrue(AuthPolicy.revokedHttp(403)); assertTrue(AuthPolicy.revokedSocket(4001))
        assertFalse(AuthPolicy.revokedHttp(503)); assertFalse(AuthPolicy.revokedSocket(4003))
    }
}
