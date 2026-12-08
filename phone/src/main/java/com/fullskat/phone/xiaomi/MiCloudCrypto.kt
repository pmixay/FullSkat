package com.fullskat.phone.xiaomi

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Request encryption of Xiaomi's health cloud (the Mi Fitness API), as documented by the MIT-licensed huami-token
 * project and checked against its captured traffic (see XiaomiAccountTest):
 *
 * - a nonce is 8 random bytes and the minute count since 1970 (big-endian int32), in Base64;
 * - the per-request key is SHA-256(ssecurity ‖ nonce), both Base64-decoded; it is used in Base64 form below;
 * - parameters, sorted by name, are signed as Base64(SHA-1("METHOD&path&k=v&…&key")) into `rc4_hash__`;
 * - then each value (in name order, one cipher stream) is RC4-encrypted with the key, dropping the first 1024 bytes
 *   of keystream, and Base64-encoded; the encrypted set is signed the same way into `signature`, and `_nonce` added;
 * - the response body is Base64 of the same RC4 stream over the JSON.
 */
object MiCloudCrypto {
    private val b64 = Base64.getEncoder()
    private val unb64 = Base64.getDecoder()

    fun nonce(nowMs: Long = System.currentTimeMillis(), random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(8).also(random::nextBytes)
        val minutes = ByteBuffer.allocate(4).putInt((nowMs / 60_000L).toInt()).array()
        return b64.encodeToString(bytes + minutes)
    }

    /** Base64(SHA-256(ssecurity ‖ nonce)). */
    fun requestKey(ssecurity: String, nonce: String): String =
        b64.encodeToString(MessageDigest.getInstance("SHA-256").digest(unb64.decode(ssecurity) + unb64.decode(nonce)))

    fun sign(method: String, path: String, params: Map<String, String>, key: String): String {
        val parts = buildList {
            if (method.isNotEmpty()) add(method.uppercase())
            if (path.isNotEmpty()) add(path)
            params.toSortedMap().forEach { (k, v) -> add("$k=$v") }
            add(key)
        }
        return b64.encodeToString(MessageDigest.getInstance("SHA-1").digest(parts.joinToString("&").toByteArray()))
    }

    /** The form fields of an encrypted request: the encrypted parameters, `rc4_hash__`, `signature` and `_nonce`. */
    fun encryptParams(method: String, path: String, params: Map<String, String>, nonce: String, ssecurity: String): Map<String, String> {
        val key = requestKey(ssecurity, nonce)
        val plain = params.toSortedMap().apply { put("rc4_hash__", sign(method, path, params, key)) }
        val rc4 = Rc4(unb64.decode(key))
        val encrypted = plain.mapValuesTo(sortedMapOf()) { (_, v) -> b64.encodeToString(rc4.crypt(v.toByteArray())) }
        return encrypted + mapOf("signature" to sign(method, path, encrypted, key), "_nonce" to nonce)
    }

    /** The plain values of an encrypted request (without `signature` and `_nonce`): for tests and fakes. */
    fun decryptParams(fields: Map<String, String>, nonce: String, ssecurity: String): Map<String, String> {
        val rc4 = Rc4(unb64.decode(requestKey(ssecurity, nonce)))
        return fields.filterKeys { it != "signature" && it != "_nonce" }.toSortedMap()
            .mapValues { (_, v) -> String(rc4.crypt(unb64.decode(v))) }
    }

    fun decryptBody(body: String, nonce: String, ssecurity: String): String =
        String(Rc4(unb64.decode(requestKey(ssecurity, nonce))).crypt(unb64.decode(body.trim())))

    fun encryptBody(json: String, nonce: String, ssecurity: String): String =
        b64.encodeToString(Rc4(unb64.decode(requestKey(ssecurity, nonce))).crypt(json.toByteArray()))

    /** The sign the account server's callback expects: Base64(SHA-1("nonce=<nonce>&<ssecurity>")). */
    fun clientSign(nonce: String, ssecurity: String): String =
        b64.encodeToString(MessageDigest.getInstance("SHA-1").digest("nonce=$nonce&$ssecurity".toByteArray()))

    /** RC4 with the first 1024 bytes of keystream dropped; one instance is one stream. */
    class Rc4(key: ByteArray) {
        private val s = IntArray(256) { it }
        private var i = 0
        private var j = 0

        init {
            var k = 0
            for (n in 0 until 256) {
                k = (k + s[n] + (key[n % key.size].toInt() and 0xff)) and 0xff
                val t = s[n]; s[n] = s[k]; s[k] = t
            }
            crypt(ByteArray(1024))
        }

        fun crypt(data: ByteArray): ByteArray = ByteArray(data.size) { n ->
            i = (i + 1) and 0xff
            j = (j + s[i]) and 0xff
            val t = s[i]; s[i] = s[j]; s[j] = t
            (data[n].toInt() xor s[(s[i] + s[j]) and 0xff]).toByte()
        }
    }
}
