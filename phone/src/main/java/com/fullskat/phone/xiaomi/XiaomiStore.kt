package com.fullskat.phone.xiaomi

import android.content.Context

/** The Xiaomi watch this phone serves (one at a time): its Bluetooth address, name and auth key, and Lite's settings. */
class XiaomiStore(context: Context) {
    data class Watch(val address: String, val name: String, val key: ByteArray)

    private val prefs = context.getSharedPreferences("xiaomi_watch", Context.MODE_PRIVATE)

    val watch: Watch?
        get() {
            val address = prefs.getString(ADDRESS, null) ?: return null
            val key = prefs.getString(KEY, null)?.let(::parseKey) ?: return null
            return Watch(address, prefs.getString(NAME, null) ?: address, key)
        }

    fun save(address: String, name: String, key: ByteArray) {
        prefs.edit().putString(ADDRESS, address).putString(NAME, name).putString(KEY, key.hex()).apply()
    }

    fun forget() = prefs.edit().clear().apply()

    /** FullSkat Lite on the watch talks for this account (set up on the phone; "Unlink" on the watch clears it). */
    var linked: Boolean
        get() = prefs.getBoolean(LINKED, false)
        set(value) = prefs.edit().putBoolean(LINKED, value).apply()

    var haptics: Boolean
        get() = prefs.getBoolean(HAPTICS, true)
        set(value) = prefs.edit().putBoolean(HAPTICS, value).apply()

    companion object {
        private const val ADDRESS = "address"
        private const val NAME = "name"
        private const val KEY = "key"
        private const val LINKED = "linked"
        private const val HAPTICS = "haptics"

        /** The 16-byte auth key from 32 hex characters (spaces and a 0x prefix allowed); null if it is not one. */
        fun parseKey(text: String): ByteArray? {
            val s = text.trim().removePrefix("0x").removePrefix("0X").filter { !it.isWhitespace() && it != ':' && it != '-' }
            if (s.length != 32 || s.any { Character.digit(it, 16) < 0 }) return null
            return s.unhex()
        }

        /** Xiaomi / Redmi watches that speak the protocol FullSkat uses (Bluetooth names end in 4 hex digits). */
        val NAME_PATTERN = Regex("^(Redmi|REDMI|Xiaomi) (Watch|Smart Band|Band).*", RegexOption.IGNORE_CASE)
    }
}
