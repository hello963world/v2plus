package com.hamkar.v2plus.core

/**
 * Process-death / always-on-VPN restart decision for VPNService.
 *
 * Android may restart a sticky (or always-on) VpnService with a null
 * intent after the process is killed while connected. The previous
 * behavior treated that as an empty-outbound reject and stopped,
 * silently dropping the tunnel (and any kill-switch block) with
 * traffic leaking until the user noticed. The dispatcher now
 * persists the live session (profile name, converted outbound, core
 * type — the same outbound already stored in the config list) on
 * explicit connect and clears it on explicit disconnect/revoke, so
 * a restart can restore exactly what the user asked for, and only
 * that.
 */
object SessionRestorePolicy {

    enum class Decision { StartNew, RestorePersisted, Stop }

    fun decide(
        intentOutbound: String?,
        persistedUserIntent: Boolean,
        persistedOutbound: String?,
    ): Decision = when {
        !intentOutbound.isNullOrEmpty() -> Decision.StartNew
        persistedUserIntent && !persistedOutbound.isNullOrEmpty() ->
            Decision.RestorePersisted
        else -> Decision.Stop
    }
}
