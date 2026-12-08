package com.fullskat.phone.xiaomi

import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The keys of one authenticated session, derived from the watch's auth key and both nonces (docs/XIAOMI.md). */
class SessionKeys(okm: ByteArray) {
    /** Decrypts what the watch sends. */
    val watchKey: ByteArray = okm.copyOfRange(0, 16)
    /** Encrypts what the phone sends. */
    val appKey: ByteArray = okm.copyOfRange(16, 32)
    val watchNonce: ByteArray = okm.copyOfRange(32, 36)
    val appNonce: ByteArray = okm.copyOfRange(36, 40)
}

object XiaomiCrypto {
    fun hmacSha256(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        parts.forEach { mac.update(it) }
        return mac.doFinal()
    }

    /** RFC 5869 HKDF-SHA256. */
    fun hkdf(salt: ByteArray, ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        val prk = hmacSha256(salt, ikm)
        val out = java.io.ByteArrayOutputStream()
        var t = ByteArray(0)
        var i = 1
        while (out.size() < length) {
            t = hmacSha256(prk, t, info, byteArrayOf(i.toByte()))
            out.write(t)
            i++
        }
        return out.toByteArray().copyOf(length)
    }

    fun deriveKeys(authKey: ByteArray, phoneNonce: ByteArray, watchNonce: ByteArray): SessionKeys =
        SessionKeys(hkdf(phoneNonce + watchNonce, authKey, "miwear-auth".toByteArray(Charsets.US_ASCII), 64))

    /** AES-128-CTR whose counter starts at [iv] for this one buffer (V2 uses the key itself as the IV). */
    fun ctr(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/CTR/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return c.doFinal(data)
    }

    /**
     * AES-128-CCM with a 12-byte nonce, a [tagLength]-byte tag and no associated data, returning ciphertext || tag.
     * Written on AES-ECB because not every Android crypto provider offers CCM.
     */
    fun ccmEncrypt(key: ByteArray, nonce: ByteArray, plain: ByteArray, tagLength: Int = 4): ByteArray {
        require(nonce.size == 12) { "CCM nonce must be 12 bytes" }
        val aes = Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES")) }
        val l = 15 - nonce.size // bytes of the length / counter field (3)
        // CBC-MAC over B0 and the message, zero-padded to blocks.
        val b0 = ByteArray(16)
        b0[0] = ((((tagLength - 2) / 2) shl 3) or (l - 1)).toByte()
        nonce.copyInto(b0, 1)
        for (k in 0 until l) b0[15 - k] = (plain.size ushr (8 * k)).toByte()
        var x = aes.doFinal(b0)
        var off = 0
        while (off < plain.size) {
            val block = ByteArray(16)
            plain.copyInto(block, 0, off, minOf(off + 16, plain.size))
            for (k in 0 until 16) block[k] = (block[k].toInt() xor x[k].toInt()).toByte()
            x = aes.doFinal(block)
            off += 16
        }
        fun counterBlock(i: Int): ByteArray {
            val a = ByteArray(16)
            a[0] = (l - 1).toByte()
            nonce.copyInto(a, 1)
            for (k in 0 until l) a[15 - k] = (i ushr (8 * k)).toByte()
            return aes.doFinal(a)
        }
        val out = ByteArray(plain.size + tagLength)
        var i = 1
        off = 0
        while (off < plain.size) {
            val s = counterBlock(i++)
            for (k in 0 until minOf(16, plain.size - off)) out[off + k] = (plain[off + k].toInt() xor s[k].toInt()).toByte()
            off += 16
        }
        val s0 = counterBlock(0)
        for (k in 0 until tagLength) out[plain.size + k] = (x[k].toInt() xor s0[k].toInt()).toByte()
        return out
    }
}
