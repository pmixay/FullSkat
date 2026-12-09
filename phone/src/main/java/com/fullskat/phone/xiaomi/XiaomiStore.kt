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

    /** Written at once (commit), not later: the key must survive the app being closed right after Connect. */
    fun save(address: String, name: String, key: ByteArray) {
        prefs.edit().putString(ADDRESS, address).putString(NAME, name).putString(KEY, key.hex())
            .putString(KEY_FOR + address.uppercase(), key.hex()).commit()
    }

    /**
     * Stops serving the watch. The keys stay ([keyFor]): the auth key of a watch does not change until it is reset
     * or paired again, and finding it again is the hard part of the setup.
     */
    fun forget() {
        prefs.edit().remove(ADDRESS).remove(NAME).remove(KEY).remove(LINKED).remove(LITE_VERSION).remove(LITE_TRIED)
            .remove(DRAFT).commit()
    }

    /** The auth key last used or entered for the watch at [address], or null. */
    fun keyFor(address: String): ByteArray? = prefs.getString(KEY_FOR + address.uppercase(), null)?.let(::parseKey)

    /** A valid key entered for [address] before Connect was tapped (typed, pasted, from the Mi account or the log). */
    fun remember(address: String, key: ByteArray) {
        prefs.edit().putString(KEY_FOR + address.uppercase(), key.hex()).commit()
    }

    /** What is in the key field, kept while the setup is left half done (also text that is not a key yet). */
    var draft: String
        get() = prefs.getString(DRAFT, null).orEmpty()
        set(value) = prefs.edit().putString(DRAFT, value).apply()

    /** FullSkat Lite on the watch talks for this account (set up on the phone; "Unlink" on the watch clears it). */
    var linked: Boolean
        get() = prefs.getBoolean(LINKED, false)
        set(value) = prefs.edit().putBoolean(LINKED, value).apply()

    var haptics: Boolean
        get() = prefs.getBoolean(HAPTICS, true)
        set(value) = prefs.edit().putBoolean(HAPTICS, value).apply()

    /** The device id this install shows the Mi account site (kept, so a second sign-in is not a "new device"). */
    val miDeviceId: String
        get() = prefs.getString(MI_DEVICE, null) ?: MiAccount.newDeviceId().also { prefs.edit().putString(MI_DEVICE, it).apply() }

    /** The versionCode of the FullSkat Lite this phone last installed on the watch; 0 when unknown. */
    var liteVersion: Int
        get() = prefs.getInt(LITE_VERSION, 0)
        set(value) = prefs.edit().putInt(LITE_VERSION, value).apply()

    /** The bundled versionCode last tried as an automatic update, so a refused package is not pushed on every connect. */
    var liteTried: Int
        get() = prefs.getInt(LITE_TRIED, 0)
        set(value) = prefs.edit().putInt(LITE_TRIED, value).apply()

    companion object {
        private const val ADDRESS = "address"
        private const val NAME = "name"
        private const val KEY = "key"
        private const val LINKED = "linked"
        private const val HAPTICS = "haptics"
        private const val LITE_VERSION = "lite_version"
        private const val LITE_TRIED = "lite_tried"
        private const val MI_DEVICE = "mi_device"
        private const val KEY_FOR = "key_for_"
        private const val DRAFT = "key_draft"

        /**
         * The 16-byte auth key from 32 hex characters (spaces, colons, dashes and a 0x prefix allowed), or from a
         * pasted Mi Fitness log line or database record that names it (encryptKey, authKey, auth_key, token): the
         * last such key in the text. Null if there is none.
         */
        fun parseKey(text: String): ByteArray? {
            val s = text.trim().removePrefix("0x").removePrefix("0X").filter { !it.isWhitespace() && it != ':' && it != '-' }
            if (s.length == 32 && s.all { Character.digit(it, 16) >= 0 }) return s.unhex()
            val named = NAMED_KEY.findAll(text).lastOrNull() ?: return null
            return named.groupValues[1].unhex()
        }

        private val NAMED_KEY =
            Regex("""(?:encryptKey|encrypt_key|authKey|auth_key|huamiAuthKey|token)\\?["']?\s*[:=]\s*\\?["']?(?:0x)?([0-9a-fA-F]{32})(?![0-9a-fA-F])""")

        /** Xiaomi / Redmi watches that speak the protocol FullSkat uses (Bluetooth names end in 4 hex digits). */
        val NAME_PATTERN = Regex("^(Redmi|REDMI|Xiaomi) (Watch|Smart Band|Band).*", RegexOption.IGNORE_CASE)
    }
}
