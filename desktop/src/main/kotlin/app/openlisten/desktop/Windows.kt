package app.openlisten.desktop

import com.sun.jna.Function
import com.sun.jna.NativeLibrary
import com.sun.jna.ptr.PointerByReference
import java.awt.SystemTray
import java.awt.Toolkit
import java.awt.TrayIcon
import java.io.File
import java.util.concurrent.Executors

val isWindows = System.getProperty("os.name").startsWith("Windows")

/** What only Windows itself can do. Nothing here may be used on Linux, which lacks the library for it. */
object Windows {
    // Windows forgets what a thread asked for once that thread ends, so they all come from this one.
    private val awake = Executors.newSingleThreadExecutor { Thread(it, "awake").apply { isDaemon = true } }

    /** Null until there is something to tell. Windows shows messages next to an icon by the clock. */
    private var tray: TrayIcon? = null

    /** Called when the user clicks a message or its icon. */
    var onClick: () -> Unit = {}

    /** The user can have moved it, such as to OneDrive or another drive. */
    fun musicFolder(): File? = attempt {
        val path = PointerByReference()
        // The first field is stored in the order of this kind of processor, unlike the rest.
        val music = byteArrayOf(
            0x71, 0xD5.toByte(), 0xD8.toByte(), 0x4B, 0x19, 0x6D, 0xD3.toByte(), 0x48,
            0xBE.toByte(), 0x97.toByte(), 0x42, 0x22, 0x20, 0x08, 0x0E, 0x43,
        )
        val result = function("shell32", "SHGetKnownFolderPath").invokeInt(arrayOf(music, 0, null, path))
        val found = path.value ?: return@attempt null
        try {
            if (result == 0) File(found.getWideString(0)) else null
        } finally {
            function("ole32", "CoTaskMemFree").invokeVoid(arrayOf(found))
        }
    }

    fun keepAwake(on: Boolean) {
        awake.execute {
            attempt {
                function("kernel32", "SetThreadExecutionState")
                    .invokeInt(arrayOf(if (on) CONTINUOUS or SYSTEM_REQUIRED else CONTINUOUS))
            }
        }
    }

    fun notify(title: String, message: String) {
        attempt {
            val icon = tray ?: TrayIcon(
                Toolkit.getDefaultToolkit().createImage(javaClass.getResource("/icon.png")), "OpenListen",
            ).also {
                it.isImageAutoSize = true
                it.addActionListener { onClick() }
                SystemTray.getSystemTray().add(it)
                tray = it
            }
            icon.displayMessage(title, message, TrayIcon.MessageType.NONE)
        }
    }

    private fun function(library: String, name: String): Function =
        NativeLibrary.getInstance(library).getFunction(name)

    /** The app is still useful without any of this. */
    private fun <T> attempt(block: () -> T): T? = try {
        block()
    } catch (_: Exception) {
        null
    } catch (_: LinkageError) {
        null
    }

    private const val CONTINUOUS = 0x80000000.toInt()
    private const val SYSTEM_REQUIRED = 1
}
