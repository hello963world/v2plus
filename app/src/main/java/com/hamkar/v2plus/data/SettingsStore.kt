package com.hamkar.v2plus.data

import android.content.Context
import android.util.Log
import com.hamkar.v2plus.core.CrashLog
import com.hamkar.v2plus.core.SettingsValidation
import com.hamkar.v2plus.types.InstalledAppSerialized
import com.hamkar.v2plus.types.ServerConfig
import com.hamkar.v2plus.types.WarpConfig
import com.tencent.mmkv.MMKV

/**
 * Typed access to the single default MMKV store — the app's whole data layer.
 * Key names and defaults match the original 15-key schema exactly.
 *
 * If the native MMKV library cannot load (the failure mode behind the
 * v1.0.0 launch crash on newer devices: the old libmmkv.so was only
 * 4 KB page-aligned), the store degrades to a process-local in-memory
 * map instead of taking the whole app down in Application.onCreate.
 * Settings then simply do not persist across restarts until MMKV
 * loads again; the failure is recorded in crash.log.
 */
object SettingsStore {

    private const val TAG = "V2PLUS-Settings"

    private var kv: MMKV? = null
    private val memory = HashMap<String, Any?>()

    /** True when MMKV loaded and values persist across restarts. */
    val isPersistent: Boolean get() = kv != null

    fun initialize(context: Context) {
        kv = try {
            MMKV.initialize(context)
            MMKV.defaultMMKV()
        } catch (t: Throwable) {
            Log.e(TAG, "MMKV failed to initialize; using in-memory store", t)
            CrashLog.record("MMKV.initialize failed; in-memory fallback", t)
            null
        }
    }

    // -- raw access (MMKV when available, in-memory otherwise) --------------

    private fun getString(key: String): String? =
        kv?.decodeString(key) ?: memory[key] as? String

    private fun putString(key: String, value: String?) {
        // Skip unchanged writes: several callers re-persist identical
        // values on every launch/update/ping (blocked-apps mirror,
        // config list after ping-all, traffic/expiry), and each MMKV
        // encode dirties mmap pages that later flush to flash.
        // Comparing first is a cheap in-memory read.
        if (getString(key) == value) return
        val store = kv
        if (store != null) {
            if (value == null) store.removeValueForKey(key) else store.encode(key, value)
        } else if (value == null) {
            memory.remove(key)
        } else {
            memory[key] = value
        }
    }

    private fun getInt(key: String, default: Int): Int =
        kv?.decodeInt(key, default) ?: (memory[key] as? Int) ?: default

    private fun putInt(key: String, value: Int) {
        if (kv != null && kv!!.containsKey(key) && getInt(key, value) == value) return
        if (kv == null && memory[key] == value) return
        val store = kv
        if (store != null) store.encode(key, value) else memory[key] = value
    }

    private fun getBool(key: String, default: Boolean): Boolean =
        kv?.decodeBool(key, default) ?: (memory[key] as? Boolean) ?: default

    private fun putBool(key: String, value: Boolean) {
        if (kv != null && kv!!.containsKey(key) && getBool(key, value) == value) return
        if (kv == null && memory[key] == value) return
        val store = kv
        if (store != null) store.encode(key, value) else memory[key] = value
    }

    private fun getLong(key: String, default: Long): Long =
        kv?.decodeLong(key, default) ?: (memory[key] as? Long) ?: default

    private fun putLong(key: String, value: Long) {
        if (getLong(key, value) == value && (kv?.containsKey(key) == true || memory.containsKey(key))) return
        val store = kv
        if (store != null) store.encode(key, value) else memory[key] = value
    }

    // -- plain values -------------------------------------------------------

    var subToken: String?
        get() = getString(KEY_SUB_TOKEN)
        set(value) = putString(KEY_SUB_TOKEN, value)

    var selectedPos: Int
        get() = getInt(KEY_SELECTED_POS, 0)
        set(value) = putInt(KEY_SELECTED_POS, value)

    var isFirstTimeDone: Boolean
        get() = getBool(KEY_FIRST_TIME_DONE, false)
        set(value) = putBool(KEY_FIRST_TIME_DONE, value)

    var irDirectState: Boolean
        // Default true everywhere (settings XML, AppState, first-run
        // seed); a missing key must not silently flip it off.
        get() = getBool(KEY_IR_DIRECT, true)
        set(value) = putBool(KEY_IR_DIRECT, value)

    var darkModeState: Boolean
        get() = getBool(KEY_DARK_MODE, false)
        set(value) = putBool(KEY_DARK_MODE, value)

    /**
     * Auto Connect preference (settings switch key "autoConnect").
     * Persisted here; [com.hamkar.v2plus.ui.SubscriptionFlows]
     * gates the fastest-server scan (the "Auto Connect" list entry,
     * reached from the power button and the QS tile) on it.
     * Default off — behaviour decision (1.2.9 integration): 1.2.8
     * never auto-connected at startup; the scan was always an
     * explicit user action, so default-off removes no automatic
     * behaviour and makes this switch the feature's control. The
     * VPNService session restore is not gated by this flag.
     */
    var autoConnectEnabled: Boolean
        get() = getBool(KEY_AUTO_CONNECT, false)
        set(value) = putBool(KEY_AUTO_CONNECT, value)

    /**
     * Developer mode (default OFF). Gates every Logs entry point:
     * the bottom-nav Logs item, the drawer Logs item and the
     * Locations "Help and logs" shortcut stay hidden until this is
     * on. The Settings screen binds its toggle to this property;
     * its AndroidX preference key is [PREF_DEVELOPER_MODE] and the
     * storage key is [KEY_DEVELOPER_MODE].
     */
    var developerMode: Boolean
        get() = getBool(KEY_DEVELOPER_MODE, false)
        set(value) = putBool(KEY_DEVELOPER_MODE, value)

    /**
     * Kill switch (default on, matching the settings XML). Not part
     * of the original 15-key schema — the original shipped the
     * switch in the UI but never read it; this key wires it up.
     */
    var killSwitchEnabled: Boolean
        get() = getBool(KEY_KILL_SWITCH, true)
        set(value) = putBool(KEY_KILL_SWITCH, value)

    var proxyAddr: String
        // Self-healing read: a malformed value persisted by an older
        // build (the settings screen used to save anything) falls
        // back to the default instead of failing every connect.
        get() = SettingsValidation.normalizeProxyAddr(getString(KEY_PROXY_ADDR))
            ?: DEFAULT_PROXY_ADDR
        set(value) {
            val normalized = SettingsValidation.normalizeProxyAddr(value)
            if (normalized == null) {
                Log.w(TAG, "ignoring invalid proxy address")
            } else {
                putString(KEY_PROXY_ADDR, normalized)
            }
        }

    /**
     * LAN sharing (backend audit F2, default OFF). The local proxy
     * listeners (sing-box mixed inbound, xray/Warp SOCKS) carry no
     * authentication, so binding them to a LAN address makes the
     * phone an open proxy for the whole network. Unless the user
     * deliberately turns this on, [effectiveProxyAddr] forces the
     * bind to loopback regardless of the configured address — which
     * also protects existing installs that still carry the old
     * 0.0.0.0 default persisted.
     */
    var allowLanSharing: Boolean
        get() = getBool(KEY_ALLOW_LAN_SHARING, false)
        set(value) = putBool(KEY_ALLOW_LAN_SHARING, value)

    /**
     * The address the cores must actually BIND (and the value the
     * header/log proxyAddr display shows): the configured
     * [proxyAddr] when LAN sharing is on; the same port on
     * 127.0.0.1 when it is off.
     */
    fun effectiveProxyAddr(): String {
        val parsed = SettingsValidation.parseProxyAddr(proxyAddr)
            ?: return DEFAULT_PROXY_ADDR
        return if (allowLanSharing) {
            parsed.toString()
        } else {
            SettingsValidation.ProxyAddr(LOOPBACK_HOST, parsed.port).toString()
        }
    }

    /**
     * DNS resolver for subscription fetches: 0=ISP/system,
     * 1=Google 8.8.8.8, 2=Cloudflare 1.1.1.1 (core/subscription.go).
     * Not part of the original schema; the Go seam existed but was
     * never wired to the UI.
     */
    var dnsMode: Int
        get() = SettingsValidation.sanitizeDnsMode(getInt(KEY_DNS_MODE, 0))
        set(value) = putInt(KEY_DNS_MODE, SettingsValidation.sanitizeDnsMode(value))

    var updateSubHash: String
        get() = getString(KEY_UPDATE_HASH) ?: ""
        set(value) = putString(KEY_UPDATE_HASH, value)

    /** Wall-clock ms of the last startup hash check (perf gate). */
    var lastHashCheckMs: Long
        get() = getLong(KEY_LAST_HASH_CHECK, 0L)
        set(value) = putLong(KEY_LAST_HASH_CHECK, value)

    /** Wall-clock ms of the last launcher-app rebuild (P3 perf gate:
     *  the rebuild only reruns when this stamp is stale). */
    var appsRebuildStampMs: Long
        get() = getLong(KEY_APPS_REBUILD_STAMP, 0L)
        set(value) = putLong(KEY_APPS_REBUILD_STAMP, value)

    /** App versionCode at the last launcher-app rebuild (P3: an app
     *  update invalidates the cached list even within the max age). */
    var appsRebuildVersionCode: Int
        get() = getInt(KEY_APPS_REBUILD_VERSION, 0)
        set(value) = putInt(KEY_APPS_REBUILD_VERSION, value)

    var updateInterval: Int
        get() = getInt(KEY_UPDATE_INTERVAL, 24)
        set(value) = putInt(KEY_UPDATE_INTERVAL, value)

    var vpnMode: String
        get() = getString(KEY_VPN_MODE) ?: "vpn"
        set(value) = putString(KEY_VPN_MODE, value)

    var traffic: String
        get() = getString(KEY_TRAFFIC) ?: "-"
        set(value) = putString(KEY_TRAFFIC, value)

    var endDate: String
        get() = getString(KEY_END_DATE) ?: "-"
        set(value) = putString(KEY_END_DATE, value)

    /** Read by the original only to be discarded; kept for schema parity. */
    var msgHash: String?
        get() = getString(KEY_MSG_HASH)
        set(value) = putString(KEY_MSG_HASH, value)

    // -- serialized blobs ---------------------------------------------------

    var configs: ArrayList<ServerConfig>?
        get() = BlobCodec.deserialize(getString(KEY_CONFIGS))
        set(value) = putString(KEY_CONFIGS, value?.let { BlobCodec.serialize(it) })

    var blockedApps: ArrayList<InstalledAppSerialized>?
        get() = BlobCodec.deserialize(getString(KEY_BLOCKED_APPS))
        set(value) = putString(KEY_BLOCKED_APPS, value?.let { BlobCodec.serialize(it) })

    var warpConfig: WarpConfig?
        get() = BlobCodec.deserialize(getString(KEY_WARP_CONFIG))
        set(value) = putString(KEY_WARP_CONFIG, value?.let { BlobCodec.serialize(it) })

    // -- persisted VPN session (process-death restore) ----------------------
    // Written by CoreDispatcher on explicit connect, cleared on
    // explicit disconnect/revoke. Lets a sticky/always-on restart
    // with a null intent restore the tunnel instead of dropping it.

    var vpnUserIntent: Boolean
        get() = getBool(KEY_VPN_USER_INTENT, false)
        set(value) = putBool(KEY_VPN_USER_INTENT, value)

    var vpnSessionName: String
        get() = getString(KEY_VPN_SESSION_NAME) ?: ""
        set(value) = putString(KEY_VPN_SESSION_NAME, value)

    var vpnSessionOutbound: String
        get() = getString(KEY_VPN_SESSION_OUTBOUND) ?: ""
        set(value) = putString(KEY_VPN_SESSION_OUTBOUND, value)

    var vpnSessionCoreType: String
        get() = getString(KEY_VPN_SESSION_CORE) ?: ""
        set(value) = putString(KEY_VPN_SESSION_CORE, value)

    /** Recently connected locations, most recent first (hashed keys). */
    var recentLocationKeys: List<String>
        get() = RecentLocations.decode(getString(KEY_RECENT_LOCATIONS))
        set(value) = putString(KEY_RECENT_LOCATIONS, RecentLocations.encode(value))

    fun recordRecentLocation(config: ServerConfig) {
        recentLocationKeys = RecentLocations.record(
            recentLocationKeys, RecentLocations.keyFor(config),
        )
    }

    /**
     * Weekly protected-time buckets (Monday..Sunday, seconds) for the
     * home "Time Protected" card. Stored buckets from a previous week
     * read as zeros; see [ProtectedTime].
     */
    fun protectedWeekBuckets(nowMs: Long = System.currentTimeMillis()): List<Long> {
        val (stamp, buckets) = ProtectedTime.decode(getString(KEY_PROTECTED_WEEK))
        return ProtectedTime.currentBuckets(stamp, buckets, nowMs)
    }

    /** Record a finished session's duration into today's bucket. */
    fun addProtectedSeconds(seconds: Long, nowMs: Long = System.currentTimeMillis()) {
        if (seconds <= 0) return
        val (stamp, buckets) = ProtectedTime.decode(getString(KEY_PROTECTED_WEEK))
        val current = ProtectedTime.currentBuckets(stamp, buckets, nowMs)
        val updated = ProtectedTime.add(current, nowMs, seconds)
        putString(
            KEY_PROTECTED_WEEK,
            ProtectedTime.encode(ProtectedTime.weekStartMs(nowMs), updated),
        )
    }

    fun clearVpnSession() {
        vpnUserIntent = false
        vpnSessionName = ""
        vpnSessionOutbound = ""
        vpnSessionCoreType = ""
    }

    fun remove(key: String) {
        val store = kv
        if (store != null) store.removeValueForKey(key) else memory.remove(key)
    }

    const val KEY_SUB_TOKEN = "SubToken"
    const val KEY_CONFIGS = "Configs"
    const val KEY_BLOCKED_APPS = "BlockedApps"
    const val KEY_WARP_CONFIG = "WarpConfig"
    const val KEY_SELECTED_POS = "SelectedPos"
    const val KEY_FIRST_TIME_DONE = "IsFirstTimeDone"
    const val KEY_IR_DIRECT = "IrDirectState"
    const val KEY_DARK_MODE = "DarkModeState"
    const val KEY_DEVELOPER_MODE = "DeveloperMode"

    /**
     * AndroidX preference key the Settings screen must use for the
     * Developer Mode toggle (its persisted value is mirrored into
     * [KEY_DEVELOPER_MODE] / [developerMode], which is what the UI
     * gating in MainActivity reads).
     */
    const val PREF_DEVELOPER_MODE = "developer_mode"
    const val KEY_PROXY_ADDR = "ProxyAddr"
    const val KEY_ALLOW_LAN_SHARING = "AllowLanSharing"
    const val KEY_UPDATE_HASH = "UpdateSubHash"
    const val KEY_UPDATE_INTERVAL = "UpdateInterval"
    const val KEY_VPN_MODE = "VPNMode"
    const val KEY_TRAFFIC = "Traffic"
    const val KEY_END_DATE = "EndDate"
    const val KEY_MSG_HASH = "MsgHash"
    const val KEY_KILL_SWITCH = "IsKillSwitchEnabled"
    const val KEY_LAST_HASH_CHECK = "LastHashCheckMs"
    const val KEY_APPS_REBUILD_STAMP = "AppsRebuildStampMs"
    const val KEY_APPS_REBUILD_VERSION = "AppsRebuildVersionCode"
    const val KEY_DNS_MODE = "DnsMode"
    const val KEY_AUTO_CONNECT = "AutoConnectEnabled"
    const val KEY_VPN_USER_INTENT = "VpnUserIntent"
    const val KEY_VPN_SESSION_NAME = "VpnSessionName"
    const val KEY_VPN_SESSION_OUTBOUND = "VpnSessionOutbound"
    const val KEY_VPN_SESSION_CORE = "VpnSessionCoreType"
    const val KEY_RECENT_LOCATIONS = "RecentLocations"
    const val KEY_PROTECTED_WEEK = "ProtectedWeek"

    /** Loopback host the proxy binds to unless LAN sharing is on (F2). */
    const val LOOPBACK_HOST = "127.0.0.1"

    const val DEFAULT_PROXY_ADDR = "127.0.0.1:20800"
}
