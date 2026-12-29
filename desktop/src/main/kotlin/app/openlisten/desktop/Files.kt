package app.openlisten.desktop

import java.awt.Desktop
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay

/** Where things are kept, following the rules of Windows or the XDG ones of Linux. */
object Folders {
    private val home = File(System.getProperty("user.home"))
    private val config =
        if (isWindows) own("APPDATA", "AppData/Roaming") else own("XDG_CONFIG_HOME", ".config")

    /** Not in LocalAppData/OpenListen, which is the installed app. Removing that deletes everything in it. */
    val data =
        if (isWindows) own("LOCALAPPDATA", "AppData/Local", "OpenListen Data")
        else own("XDG_DATA_HOME", ".local/share")
    val runtime = System.getenv("XDG_RUNTIME_DIR")?.let(::File)?.takeIf { it.isDirectory } ?: data

    /** The user's music folder can have another name, such as in another language. */
    val recordings by lazy {
        val music = (if (isWindows) Windows.musicFolder() else output("xdg-user-dir", "MUSIC")?.let(::File))
            ?.takeIf { it.isAbsolute && it != home }
        File(music ?: File(home, "Music"), "OpenListen")
    }

    fun settings(name: String) = File(config, "$name.properties")

    private fun own(
        variable: String, fallback: String, name: String = if (isWindows) "OpenListen" else "openlisten",
    ): File {
        val base = System.getenv(variable)?.let(::File)?.takeIf { it.isAbsolute }
        return File(base ?: File(home, fallback), name)
    }
}

/** A small settings file that is saved on every change. Not thread-safe. */
class Settings(private val file: File) {
    private val values = Properties()

    init {
        try {
            if (file.exists()) file.reader().use(values::load)
        } catch (_: IOException) {
            // Start afresh. The next change writes a new file.
        } catch (_: IllegalArgumentException) {
        }
    }

    val all: Map<String, String> get() = values.entries.associate { "${it.key}" to "${it.value}" }

    fun isOn(key: String, default: Boolean) = values.getProperty(key)?.toBoolean() ?: default

    /** Removes the key if [value] is null. */
    fun set(key: String, value: String?) {
        if (value == null) values.remove(key) else values.setProperty(key, value)
        try {
            file.parentFile.mkdirs()
            // Written beside it first, so that a crash can't leave half a file.
            val new = File(file.path + ".new")
            new.writer().use { values.store(it, null) }
            // On Windows, File.renameTo doesn't replace a file.
            Files.move(new.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            // It still applies until the app closes.
        }
    }
}

/** Runs a program without waiting for it. Returns null if it isn't installed. */
fun launch(vararg command: String): Process? = try {
    ProcessBuilder(*command)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .apply { environment().remove("ALSA_CONFIG_PATH") } // only meant for this app
        .start()
} catch (_: IOException) {
    null
}

/** Opens a web page or folder in the user's own app for it. */
fun openExternally(target: String) {
    if (!isWindows) {
        launch("xdg-open", target)
        return
    }
    try {
        val desktop = Desktop.getDesktop()
        if (target.startsWith("https://")) desktop.browse(URI(target)) else desktop.open(File(target))
    } catch (_: IOException) {
        // Nothing is set up to open it.
    } catch (_: IllegalArgumentException) {
        // The folder is gone.
    }
}

/** Windows keeps a file that is still being closed, such as by the player, so this tries for a while. */
suspend fun deleteFile(file: File): Boolean {
    repeat(20) {
        if (file.delete() || !file.exists()) return true
        delay(100)
    }
    return false
}

private fun output(vararg command: String): String? = try {
    val process = ProcessBuilder(*command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    val text = process.inputStream.bufferedReader().readText().trim()
    process.waitFor(2, TimeUnit.SECONDS)
    text.ifEmpty { null }
} catch (_: IOException) {
    null
}

fun formatSize(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1e9)
    bytes >= 1_000_000 -> "%.0f MB".format(bytes / 1e6)
    else -> "%.0f kB".format(bytes / 1e3)
}

fun formatTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1_000
    val minutes = seconds / 60
    return if (minutes < 60) "%02d:%02d".format(minutes, seconds % 60)
    else "%d:%02d:%02d".format(minutes / 60, minutes % 60, seconds % 60)
}
