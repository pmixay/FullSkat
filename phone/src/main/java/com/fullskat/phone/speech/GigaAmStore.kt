package com.fullskat.phone.speech

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** Where the phone's speech model stands, for Settings and the mic button. */
sealed interface ModelState {
    /** Not on the phone. [bytes]: its download size once known (from the manifest), else null. */
    data class Absent(val bytes: Long? = null) : ModelState

    data class Downloading(val done: Long, val total: Long) : ModelState {
        val fraction: Float get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    }

    data class Ready(val bytes: Long) : ModelState

    data class Failed(val reason: Reason, val bytes: Long? = null) : ModelState

    enum class Reason {
        /** No connection, or it broke off (a retry continues where it stopped). */
        NETWORK,

        /** The release with the model is not there (yet: CI publishes it). */
        NOT_PUBLISHED,

        /** Not enough free storage. */
        NO_SPACE,

        /** A file arrived damaged (its SHA-256 does not match). */
        CORRUPT,
    }
}

/**
 * GigaAM-v4 on the phone: downloads it on request from the GitHub release CI publishes ([baseUrl], see
 * tools/gigaam), checks every file's size and SHA-256 against the manifest gigaam-v4.json, and keeps it in no-backup
 * storage under the release's [tag]. The manifest is written last, so its presence means the model is complete. A
 * broken-off download continues where it stopped (HTTP range requests). Copies of other releases are removed.
 */
class GigaAmStore(
    private val root: File,
    private val baseUrl: String,
    private val tag: String,
    private val scope: CoroutineScope,
    private val http: OkHttpClient = defaultClient(),
) {
    private val dir = File(root, tag)
    private val _state = MutableStateFlow<ModelState>(if (installed()) ModelState.Ready(installedBytes()) else ModelState.Absent())
    val state: StateFlow<ModelState> = _state.asStateFlow()

    private var job: Job? = null

    /** Called before the files go away (delete): the engine closes the model. */
    var beforeDelete: () -> Unit = {}

    init {
        scope.launch(Dispatchers.IO) { root.listFiles()?.filter { it.name != tag }?.forEach { it.deleteRecursively() } }
    }

    /** The model's folder when it is complete, else null. */
    fun installedDir(): File? = dir.takeIf { installed() }

    private fun installed(): Boolean = File(dir, GigaAmSpec.FILE).isFile

    private fun installedBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    /** Starts the download (or continues it); nothing if it is running or done. */
    fun download() {
        if (job?.isActive == true || installed()) return
        job = scope.launch(Dispatchers.IO) {
            val known = (_state.value as? ModelState.Failed)?.bytes ?: (_state.value as? ModelState.Absent)?.bytes
            _state.value = ModelState.Downloading(0, known ?: 0)
            _state.value = try {
                fetch()
                ModelState.Ready(installedBytes())
            } catch (e: CancellationException) {
                _state.value = ModelState.Absent(known)
                throw e
            } catch (e: ModelFailure) {
                Log.w(TAG, "download failed: ${e.reason}", e)
                ModelState.Failed(e.reason, e.bytes ?: known)
            } catch (e: IOException) {
                Log.w(TAG, "download failed", e)
                ModelState.Failed(ModelState.Reason.NETWORK, known)
            }
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }

    /** Removes the model (the partial files of a download too). */
    fun delete() {
        cancel()
        beforeDelete()
        val bytes = (state.value as? ModelState.Ready)?.bytes
        dir.deleteRecursively()
        _state.value = ModelState.Absent(bytes)
    }

    private suspend fun fetch() {
        val manifest = get("${baseUrl}${GigaAmSpec.FILE}").use { r ->
            if (r.code == 404) throw ModelFailure(ModelState.Reason.NOT_PUBLISHED)
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body.string()
        }
        val spec = runCatching { GigaAmSpec.parse(manifest) }.getOrElse { throw ModelFailure(ModelState.Reason.CORRUPT) }
        val total = spec.totalBytes
        dir.mkdirs()
        val have = spec.files.sumOf { f -> File(dir, f.name).length().coerceAtMost(f.size) + File(dir, f.name + PART).length().coerceAtMost(f.size) }
        if (dir.usableSpace < total - have + SPARE_BYTES) throw ModelFailure(ModelState.Reason.NO_SPACE, total)
        var done = 0L
        for (f in spec.files) {
            coroutineContext.ensureActive()
            val target = File(dir, f.name)
            if (target.length() == f.size && sha256(target) == f.sha256) {
                done += f.size
                _state.value = ModelState.Downloading(done, total)
                continue
            }
            target.delete()
            val part = File(dir, f.name + PART)
            if (part.length() > f.size) part.delete()
            if (part.length() < f.size) download(f, part, done, total)
            if (sha256(part) != f.sha256) {
                part.delete()
                throw ModelFailure(ModelState.Reason.CORRUPT, total)
            }
            if (!part.renameTo(target)) throw IOException("cannot move ${part.name}")
            done += f.size
            _state.value = ModelState.Downloading(done, total)
        }
        // The manifest last: from here on the model counts as installed.
        val tmp = File(dir, GigaAmSpec.FILE + PART)
        tmp.writeText(manifest)
        if (!tmp.renameTo(File(dir, GigaAmSpec.FILE))) throw IOException("cannot publish the manifest")
    }

    private suspend fun download(f: GigaAmSpec.ModelFile, part: File, before: Long, total: Long) {
        val start = part.length()
        val request = Request.Builder().url(baseUrl + f.name).apply { if (start > 0) header("Range", "bytes=$start-") }.build()
        http.newCall(request).execute().use { r ->
            if (r.code == 404) throw ModelFailure(ModelState.Reason.NOT_PUBLISHED, total)
            if (!r.isSuccessful) throw IOException("HTTP ${r.code} for ${f.name}")
            val append = start > 0 && r.code == 206
            var written = if (append) start else 0L
            FileOutputStream(part, append).use { out ->
                val input = r.body.byteStream()
                val buffer = ByteArray(64 * 1024)
                var reported = 0L
                while (true) {
                    coroutineContext.ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    written += n
                    if (written - reported >= REPORT_BYTES) {
                        reported = written
                        _state.value = ModelState.Downloading(before + written, total)
                    }
                }
            }
            if (written != f.size) throw IOException("${f.name}: got $written of ${f.size} bytes")
        }
    }

    private fun get(url: String) = http.newCall(Request.Builder().url(url).build()).execute()

    private class ModelFailure(val reason: ModelState.Reason, val bytes: Long? = null) : Exception(reason.name)

    companion object {
        private const val TAG = "GigaAmStore"
        private const val PART = ".part"
        private const val REPORT_BYTES = 512L * 1024
        /** Room left over after the download, for the phone's other needs. */
        private const val SPARE_BYTES = 100L * 1024 * 1024

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
