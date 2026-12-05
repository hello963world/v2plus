package com.hamkar.v2plus.data

import android.content.Context
import com.hamkar.v2plus.types.InstalledAppSerialized
import com.hamkar.v2plus.types.ServerConfig
import com.hamkar.v2plus.types.WarpConfig
import com.tencent.mmkv.MMKV

/**
 * Typed access to the single default MMKV store — the app's whole data layer.
 * Key names and defaults match the original 15-key schema exactly.
 */
object SettingsStore {

    private lateinit var kv: MMKV

    fun initialize(context: Context) {
        MMKV.initialize(context)
        kv = MMKV.defaultMMKV()
    }

    // -- plain values -------------------------------------------------------

    var subToken: String?
        get() = kv.decodeString(KEY_SUB_TOKEN)
        set(value) {
            if (value == null) kv.removeValueForKey(KEY_SUB_TOKEN) else kv.encode(KEY_SUB_TOKEN, value)
        }

    var selectedPos: Int
        get() = kv.decodeInt(KEY_SELECTED_POS, 0)
        set(value) {
            kv.encode(KEY_SELECTED_POS, value)
        }

    var isFirstTimeDone: Boolean
        get() = kv.decodeBool(KEY_FIRST_TIME_DONE, false)
        set(value) {
            kv.encode(KEY_FIRST_TIME_DONE, value)
        }

    var irDirectState: Boolean
        get() = kv.decodeBool(KEY_IR_DIRECT, false)
        set(value) {
            kv.encode(KEY_IR_DIRECT, value)
        }

    var darkModeState: Boolean
        get() = kv.decodeBool(KEY_DARK_MODE, false)
        set(value) {
            kv.encode(KEY_DARK_MODE, value)
        }

    var proxyAddr: String
        get() = kv.decodeString(KEY_PROXY_ADDR) ?: DEFAULT_PROXY_ADDR
        set(value) {
            kv.encode(KEY_PROXY_ADDR, value)
        }

    var updateSubHash: String
        get() = kv.decodeString(KEY_UPDATE_HASH) ?: ""
        set(value) {
            kv.encode(KEY_UPDATE_HASH, value)
        }

    var updateInterval: Int
        get() = kv.decodeInt(KEY_UPDATE_INTERVAL, 24)
        set(value) {
            kv.encode(KEY_UPDATE_INTERVAL, value)
        }

    var vpnMode: String
        get() = kv.decodeString(KEY_VPN_MODE) ?: "vpn"
        set(value) {
            kv.encode(KEY_VPN_MODE, value)
        }

    var traffic: String
        get() = kv.decodeString(KEY_TRAFFIC) ?: "-"
        set(value) {
            kv.encode(KEY_TRAFFIC, value)
        }

    var endDate: String
        get() = kv.decodeString(KEY_END_DATE) ?: "-"
        set(value) {
            kv.encode(KEY_END_DATE, value)
        }

    /** Read by the original only to be discarded; kept for schema parity. */
    var msgHash: String?
        get() = kv.decodeString(KEY_MSG_HASH)
        set(value) {
            if (value == null) kv.removeValueForKey(KEY_MSG_HASH) else kv.encode(KEY_MSG_HASH, value)
        }

    // -- serialized blobs ---------------------------------------------------

    var configs: ArrayList<ServerConfig>?
        get() = BlobCodec.deserialize(kv.decodeString(KEY_CONFIGS))
        set(value) {
            if (value == null) kv.removeValueForKey(KEY_CONFIGS)
            else kv.encode(KEY_CONFIGS, BlobCodec.serialize(value))
        }

    var blockedApps: ArrayList<InstalledAppSerialized>?
        get() = BlobCodec.deserialize(kv.decodeString(KEY_BLOCKED_APPS))
        set(value) {
            if (value == null) kv.removeValueForKey(KEY_BLOCKED_APPS)
            else kv.encode(KEY_BLOCKED_APPS, BlobCodec.serialize(value))
        }

    var warpConfig: WarpConfig?
        get() = BlobCodec.deserialize(kv.decodeString(KEY_WARP_CONFIG))
        set(value) {
            if (value == null) kv.removeValueForKey(KEY_WARP_CONFIG)
            else kv.encode(KEY_WARP_CONFIG, BlobCodec.serialize(value))
        }

    fun remove(key: String) = kv.removeValueForKey(key)

    const val KEY_SUB_TOKEN = "SubToken"
    const val KEY_CONFIGS = "Configs"
    const val KEY_BLOCKED_APPS = "BlockedApps"
    const val KEY_WARP_CONFIG = "WarpConfig"
    const val KEY_SELECTED_POS = "SelectedPos"
    const val KEY_FIRST_TIME_DONE = "IsFirstTimeDone"
    const val KEY_IR_DIRECT = "IrDirectState"
    const val KEY_DARK_MODE = "DarkModeState"
    const val KEY_PROXY_ADDR = "ProxyAddr"
    const val KEY_UPDATE_HASH = "UpdateSubHash"
    const val KEY_UPDATE_INTERVAL = "UpdateInterval"
    const val KEY_VPN_MODE = "VPNMode"
    const val KEY_TRAFFIC = "Traffic"
    const val KEY_END_DATE = "EndDate"
    const val KEY_MSG_HASH = "MsgHash"

    const val DEFAULT_PROXY_ADDR = "0.0.0.0:20800"
}
