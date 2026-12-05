package ai.andmore

import ai.andmore.device.AndroidWorkspace
import ai.andmore.device.NameMatcher
import android.os.Environment
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class WorkspaceDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Test
    fun understandsPinyinAndLooksUpRealPackageRecords() = runBlocking {
        assertTrue(NameMatcher("san jiao zhou xing dong").score("三角洲行动") >= 90)
        assertTrue(NameMatcher("xiechenglvxing").score("携程旅行") >= 90)
        val workspace = AndroidWorkspace(context)
        val app = workspace.app("com.android.settings")
        assertEquals("com.android.settings", app.pkg)
        assertTrue(app.apk.endsWith(".apk"))
        assertTrue(workspace.findApps("com.android.settings", false, false).apps.any { it.pkg == app.pkg })
    }

    @Test
    @Suppress("DEPRECATION")
    fun readsApkManifestEvenWhenFilenameIsUnrelated() = runBlocking {
        assumeTrue(Environment.isExternalStorageManager())
        val workspace = AndroidWorkspace(context)
        val fixture = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "andmore-fixture-random-name.apk")
        try {
            File(instrumentation.context.applicationInfo.sourceDir).copyTo(fixture, overwrite = true)
            val result = workspace.findApps(instrumentation.context.packageName, false)
            assertTrue(result.files.toString(), result.files.any {
                it.path == "Download/${fixture.name}" && it.kind == "apk_manifest" && it.pkg == instrumentation.context.packageName
            })
        } finally {
            fixture.delete()
        }
    }

    @Test
    fun alpineActuallyRunsWithoutRoot() = runBlocking {
        assumeTrue(networkTests())
        val linux = AppServices.of(context).linux
        linux.install()
        assertTrue(linux.status().installed)
        val result = linux.manual("id -u; cat /etc/alpine-release; printf andmore-linux")
        assertEquals(result.text, 0, result.exit)
        val lines = result.text.trim().lines()
        assertNotEquals("0", lines.first())
        assertEquals("3.23.8", lines[1])
        assertTrue(result.text.contains("andmore-linux"))
        linux.setAgent(true)
        try { assertTrue(linux.agent("os-release").contains("Alpine Linux")) }
        finally { linux.setAgent(false) }
    }

    @Test
    fun downloadsInSystemQueue() = runBlocking {
        assumeTrue(networkTests())
        val workspace = AndroidWorkspace(context)
        val suffix = System.currentTimeMillis()
        val download = workspace.download(
            "https://dl-cdn.alpinelinux.org/alpine/v3.23/releases/x86_64/alpine-minirootfs-3.23.8-x86_64.tar.gz.sha256",
            "andmore-download-$suffix.txt")
        try {
            val final = withTimeout(55_000) {
                var state = download
                while (!state.done && !state.failed) {
                    delay(350)
                    state = workspace.downloads(download.id).single()
                }
                state
            }
            assertTrue(final.toString(), final.done)
            assertTrue(final.bytes > 64)
            assertNotNull(workspace.downloadUri(download.id))
        } finally {
            context.getSystemService(android.app.DownloadManager::class.java).remove(download.id)
        }
    }

    private fun networkTests() = InstrumentationRegistry.getArguments().getString("andmore_network") == "enabled"
}
