package com.fullskat.phone.xiaomi

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipInputStream

/** A quick-app package (.rpk, a zip with manifest.json) and how it is cut up for the watch's data upload. */
class RpkPackage(val bytes: ByteArray) {
    val id: String
    val name: String
    val versionName: String
    val versionCode: Int

    init {
        var manifest: JSONObject? = null
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.name == "manifest.json") {
                    manifest = JSONObject(zip.readBytes().toString(Charsets.UTF_8))
                    break
                }
            }
        }
        val m = requireNotNull(manifest) { "no manifest.json in the rpk" }
        id = m.getString("package")
        name = m.optString("name", id)
        versionName = m.optString("versionName", "")
        versionCode = m.optInt("versionCode", 1)
    }

    val md5: ByteArray by lazy { MessageDigest.getInstance("MD5").digest(bytes) }

    /** 00, file type, MD5, size (uint32 LE), the file from [resume] on, then CRC-32 of all that (uint32 LE). */
    fun uploadBlob(fileType: Int = XiaomiCommands.UPLOAD_RPK, resume: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0)
        out.write(fileType)
        out.write(md5)
        out.write(le32(bytes.size))
        out.write(bytes, resume, bytes.size - resume)
        val crc = CRC32().apply { update(out.toByteArray()) }.value
        out.write(le32(crc.toInt()))
        return out.toByteArray()
    }

    companion object {
        private fun le32(v: Int) = byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())

        /** The blob in parts of (chunkSize - 4) bytes, each led by total parts and its 1-based index (uint16 LE). */
        fun parts(blob: ByteArray, chunkSize: Int): List<ByteArray> {
            val size = (chunkSize - 4).coerceAtLeast(64)
            val total = (blob.size + size - 1) / size
            return List(total) { i ->
                val from = i * size
                val part = blob.copyOfRange(from, minOf(from + size, blob.size))
                byteArrayOf(total.toByte(), (total ushr 8).toByte(), (i + 1).toByte(), ((i + 1) ushr 8).toByte()) + part
            }
        }
    }
}
