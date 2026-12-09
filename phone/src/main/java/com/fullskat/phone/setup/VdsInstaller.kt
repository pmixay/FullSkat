package com.fullskat.phone.setup

import android.content.Context
import com.fullskat.core.ServerEndpoint
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/** How to reach the VDS: [host] is an IP address or a host name, with an optional SSH port. */
data class VdsLogin(val host: String, val port: Int, val user: String, val password: String) {
    companion object {
        /** "1.2.3.4", "1.2.3.4:2222", "[2001:db8::1]:22", "vds.example.com" → host and port (22 by default). */
        fun parseAddress(raw: String): Pair<String, Int>? {
            val s = raw.trim().removePrefix("ssh://").trimEnd('/')
            if (s.isEmpty() || s.any { it.isWhitespace() || it == '/' || it == '@' }) return null
            if (s.startsWith("[")) {
                val end = s.indexOf(']').takeIf { it > 1 } ?: return null
                val port = s.substring(end + 1).removePrefix(":").ifEmpty { "22" }.toIntOrNull() ?: return null
                return if (port in 1..65535) s.substring(1, end) to port else null
            }
            if (s.count { it == ':' } > 1) return s to 22 // a bare IPv6 address
            val host = s.substringBefore(':')
            val port = if (':' in s) s.substringAfter(':').toIntOrNull() ?: return null else 22
            return if (host.isNotEmpty() && port in 1..65535) host to port else null
        }
    }
}

/** One step of the installation, shown in the progress list. */
enum class InstallStep { CONNECT, PACKAGES, SERVER, CERTIFICATE, SERVICE, CODEX_LB }

/** A failed step: [message] is what the server printed last (or why the connection failed). */
class InstallException(val step: InstallStep, val reason: Reason, message: String) : Exception(message) {
    enum class Reason { UNREACHABLE, LOGIN, NO_SUDO, FAILED }
}

/**
 * Installs the FullSkat server on a VDS over SSH, as root (directly or through sudo with the same password), and,
 * when asked, Codex LB next to it. The scripts are the app's assets `setup/` (each step one script after
 * `common.sh`); the server's code is the asset `fullskat-server.tgz`, built from this repository's `server/`.
 *
 * The server serves HTTPS on [PORT] with a self-signed certificate made for the address; the certificate is read
 * back over SSH (already a trusted channel: the user logged in with their password), so the app can pin it.
 */
class VdsInstaller(private val context: Context, private val login: VdsLogin) : Closeable {
    private var session: Session? = null
    private var sudo = false

    /** Connects and checks that the user is root or may use sudo with the password. */
    suspend fun connect() = io(InstallStep.CONNECT) {
        val jsch = JSch()
        val s = try {
            jsch.getSession(login.user, login.host, login.port).apply {
                setPassword(login.password.toByteArray(Charsets.UTF_8))
                // There is no known host key to check against on first contact; the password login is the trust.
                setConfig("StrictHostKeyChecking", "no")
                setConfig("PreferredAuthentications", "password,keyboard-interactive")
                connect(CONNECT_TIMEOUT_MS)
            }
        } catch (e: JSchException) {
            val text = e.message.orEmpty()
            val reason = if ("Auth fail" in text || "auth" in text.lowercase()) InstallException.Reason.LOGIN else InstallException.Reason.UNREACHABLE
            throw InstallException(InstallStep.CONNECT, reason, text)
        }
        session = s
        val uid = exec("id -u").output.trim()
        if (uid != "0") {
            val check = exec("sudo -S -p '' true", stdin = ByteArrayInputStream((login.password + "\n").toByteArray()))
            if (check.exit != 0) throw InstallException(InstallStep.CONNECT, InstallException.Reason.NO_SUDO, check.output.trim())
            sudo = true
        }
    }

    /** Installs or updates the server and returns where the apps reach it, with the pin of its certificate. */
    suspend fun installServer(onStep: (InstallStep) -> Unit): ServerEndpoint {
        onStep(InstallStep.PACKAGES)
        runStep(InstallStep.PACKAGES, "1-packages.sh")
        onStep(InstallStep.SERVER)
        val archive = "/tmp/fullskat-server-${System.currentTimeMillis()}.tar.gz"
        io(InstallStep.SERVER) {
            // A missing asset is this build's fault, not the connection's: say so instead of "can't connect".
            val asset = try {
                context.assets.open(SERVER_ARCHIVE)
            } catch (e: java.io.IOException) {
                throw InstallException(InstallStep.SERVER, InstallException.Reason.FAILED, "this build of the app carries no $SERVER_ARCHIVE")
            }
            asset.use { upload(it, archive) }
        }
        runStep(InstallStep.SERVER, "2-server.sh", archive)
        onStep(InstallStep.CERTIFICATE)
        val certOut = runStep(InstallStep.CERTIFICATE, "3-certificate.sh", bareHost(login.host))
        val pem = certOut.substringAfter("@@CERT", "").trim()
        val cert = runCatching {
            CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(pem.toByteArray())) as X509Certificate
        }.getOrElse { throw InstallException(InstallStep.CERTIFICATE, InstallException.Reason.FAILED, "no certificate") }
        onStep(InstallStep.SERVICE)
        runStep(InstallStep.SERVICE, "4-service.sh", PORT.toString())
        val host = if (':' in login.host) "[${login.host}]" else login.host
        return ServerEndpoint("https://$host:$PORT", ServerEndpoint.pinOf(cert))
    }

    /** Installs Codex LB on the same machine and points the server at it (it restarts). */
    suspend fun installCodexLb(onStep: (InstallStep) -> Unit) {
        onStep(InstallStep.CODEX_LB)
        runStep(InstallStep.CODEX_LB, "5-codex-lb.sh")
    }

    override fun close() {
        session?.disconnect()
        session = null
    }

    // ---------------------------------------------------------------- plumbing

    private data class Result(val exit: Int, val output: String)

    /** Uploads `common.sh` + the step's script and runs it as root; returns its output, or throws with its tail. */
    private suspend fun runStep(step: InstallStep, script: String, vararg args: String): String = io(step) {
        val body = context.assets.open("setup/common.sh").use { it.readBytes() } + "\n".toByteArray() +
            context.assets.open("setup/$script").use { it.readBytes() }
        val path = "/tmp/fullskat-$script"
        upload(ByteArrayInputStream(body), path)
        val quoted = args.joinToString(" ") { shellQuote(it) }
        val command = if (sudo) "sudo -S -p '' bash $path $quoted; s=\$?; rm -f $path; exit \$s"
        else "bash $path $quoted; s=\$?; rm -f $path; exit \$s"
        val stdin = if (sudo) ByteArrayInputStream((login.password + "\n").toByteArray()) else null
        val result = exec(command, stdin, STEP_TIMEOUT_MS)
        if (result.exit != 0) {
            val tail = result.output.lines().filter { it.isNotBlank() }.takeLast(12).joinToString("\n")
            throw InstallException(step, InstallException.Reason.FAILED, tail.ifBlank { "exit code ${result.exit}" })
        }
        result.output
    }

    /** Writes [data] to [path] on the server as the SSH user (no sudo: /tmp is writable by everyone). */
    private fun upload(data: InputStream, path: String) {
        val r = exec("cat > ${shellQuote(path)} && chmod 600 ${shellQuote(path)}", data)
        if (r.exit != 0) throw IllegalStateException("upload failed: ${r.output.trim()}")
    }

    private fun exec(command: String, stdin: InputStream? = null, timeoutMs: Long = 60_000): Result {
        val s = session ?: throw IllegalStateException("not connected")
        val channel = s.openChannel("exec") as ChannelExec
        val out = ByteArrayOutputStream()
        channel.setCommand(command)
        channel.setInputStream(null)
        channel.setOutputStream(out)
        channel.setErrStream(out)
        val input = channel.outputStream
        channel.connect(CONNECT_TIMEOUT_MS)
        if (stdin != null) stdin.copyTo(input)
        input.close()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!channel.isClosed) {
            if (System.currentTimeMillis() > deadline) {
                channel.disconnect()
                return Result(124, out.toString(Charsets.UTF_8.name()) + "\n(timed out)")
            }
            Thread.sleep(100)
        }
        val exit = channel.exitStatus
        channel.disconnect()
        return Result(exit, out.toString(Charsets.UTF_8.name()))
    }

    private suspend fun <T> io(step: InstallStep, block: suspend () -> T): T = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        try {
            block()
        } catch (e: InstallException) {
            throw e
        } catch (e: JSchException) {
            throw InstallException(step, InstallException.Reason.UNREACHABLE, e.message.orEmpty())
        } catch (e: java.io.IOException) {
            throw InstallException(step, InstallException.Reason.UNREACHABLE, e.message.orEmpty())
        } catch (e: IllegalStateException) {
            throw InstallException(step, InstallException.Reason.FAILED, e.message.orEmpty())
        }
    }

    companion object {
        const val PORT = 8443
        const val SERVER_ARCHIVE = "fullskat-server.tgz"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val STEP_TIMEOUT_MS = 20 * 60_000L

        fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

        private fun bareHost(host: String) = host.removePrefix("[").removeSuffix("]")
    }
}
