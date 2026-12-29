package app.openlisten.desktop

import com.k2fsa.sherpa.onnx.VersionInfo
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** What can differ between Linux and Windows. The build runs these on both. */
class SystemTest {
    private val folder = Files.createTempDirectory("openlisten").toFile()

    @AfterTest
    fun cleanUp() {
        folder.deleteRecursively()
    }

    @Test
    fun settingsCanBeSavedMoreThanOnce() {
        val file = File(folder, "settings/test.properties")
        Settings(file).apply {
            set("first", "1")
            set("second", "2")
        }
        assertEquals(mapOf("first" to "1", "second" to "2"), Settings(file).all)
    }

    @Test
    fun deletesFileThatIsStillBeingClosed() {
        val file = File(folder, "recording.mp3").apply { writeText("audio") }
        val input = file.inputStream()
        thread {
            Thread.sleep(300)
            input.close()
        }
        assertTrue(runBlocking { deleteFile(file) })
        assertFalse(file.exists())
    }

    @Test
    fun secondCopyShowsTheFirst() {
        val socket = File(folder, "test.sock")
        val shown = CountDownLatch(1)
        assertTrue(SingleInstance.claim(socket) { shown.countDown() })
        assertFalse(SingleInstance.claim(socket) {})
        assertTrue(shown.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun recogniserLoads() {
        assertTrue(VersionInfo.getVersion().isNotEmpty())
    }

    @Test
    fun windowsKnowsTheMusicFolder() {
        if (isWindows) assertTrue(assertNotNull(Windows.musicFolder()).isAbsolute)
    }
}
