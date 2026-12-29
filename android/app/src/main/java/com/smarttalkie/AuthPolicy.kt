package com.smarttalkie

/** HTTP status controls revocation, so both UNAUTHORIZED and SESSION_EXPIRED stop retries. */
object AuthPolicy {
    fun revokedHttp(status: Int) = status == 401 || status == 403
    fun revokedSocket(code: Int) = code == 4001
}
