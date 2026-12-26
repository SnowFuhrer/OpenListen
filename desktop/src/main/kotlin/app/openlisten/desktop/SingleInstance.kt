package app.openlisten.desktop

import java.io.File
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import kotlin.concurrent.thread

/**
 * Keeps a second copy from running. It would take the first one's unfinished recordings
 * for leftovers of a crash.
 */
object SingleInstance {
    /** Returns false if the app is already open, after asking it to show its window. */
    fun claim(socket: File, onShow: () -> Unit): Boolean {
        val address = UnixDomainSocketAddress.of(socket.path)
        try {
            SocketChannel.open(address).close()
            return false
        } catch (_: IOException) {
            // Nobody is listening, though a crash may have left the file behind.
        }
        try {
            socket.parentFile.mkdirs()
            Files.deleteIfExists(socket.toPath())
            val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(address)
            thread(isDaemon = true, name = "single instance") {
                while (true) {
                    server.accept().close()
                    onShow()
                }
            }
        } catch (_: IOException) {
            // Better to run without this than not at all.
        }
        return true
    }
}
