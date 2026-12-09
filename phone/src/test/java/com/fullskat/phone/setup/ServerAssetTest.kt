package com.fullskat.phone.setup

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.fullskat.phone.ScreenshotApp
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.zip.GZIPInputStream

/**
 * The VDS installer uploads the server's code from the app's assets. The build once left it out (a Tar task wired as
 * a generated asset folder never ran on a clean build) and the asset merger renamed a ".tar.gz" to ".tar": both
 * made the server step fail as if SSH were unreachable. The assets here are the merged ones of this build.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = ScreenshotApp::class)
class ServerAssetTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun theServerArchiveIsAnAssetUnderTheNameTheInstallerOpens() {
        val names = mutableListOf<String>()
        app.assets.open(VdsInstaller.SERVER_ARCHIVE).use { raw ->
            val tar = GZIPInputStream(raw).readBytes()
            // ustar headers: a 100-byte name at the start of every 512-byte block that starts an entry
            var at = 0
            while (at + 512 <= tar.size) {
                val name = String(tar, at, 100, Charsets.US_ASCII).trimEnd('\u0000')
                if (name.isEmpty()) break
                names += name
                val size = String(tar, at + 124, 12, Charsets.US_ASCII).trim('\u0000', ' ').ifEmpty { "0" }.toLong(8)
                at += 512 + ((size + 511) / 512 * 512).toInt()
            }
        }
        assertTrue(names.toString(), "pyproject.toml" in names)
        assertTrue(names.toString(), "fullskat_server/app.py" in names)
        assertTrue(names.toString(), names.none { "__pycache__" in it })
    }
}
