package com.smarttalkie

/** A grant proves that earlier snapshots cannot revoke that lease. */
class StateVersions {
    private var snapshot = -1L
    private var grant = -1L
    fun reset() { snapshot = -1; grant = -1 }
    fun granted(version: Long) { grant = maxOf(grant, version) }
    fun accept(version: Long): Boolean {
        if (version <= snapshot || version < grant) return false
        snapshot = version
        return true
    }
}
