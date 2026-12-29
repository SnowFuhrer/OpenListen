package app.openlisten.core

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** [open] is called when the first audio of this part is reached, and never if there is none. */
class Mp3Part(val startMs: Long, val endMs: Long, val open: () -> OutputStream)

/**
 * Copies parts of an MP3 file as they are, so the sound stays exactly the same and it takes
 * seconds. An MP3 is a row of independent frames of about 26 ms, which is how exact the cuts are.
 */
object Mp3Cutter {
    /** The parts may overlap. Damaged stretches are left out. Stops early if [isWanted] says no. */
    @Throws(IOException::class)
    fun cut(input: InputStream, parts: List<Mp3Part>, isWanted: () -> Boolean = { true }) {
        val outputs = arrayOfNulls<OutputStream>(parts.size)
        val end = parts.maxOfOrNull { it.endMs } ?: return
        try {
            val reader = FrameReader(input)
            while (isWanted()) {
                val timeMs = reader.timeMs
                if (timeMs >= end) break
                val frame = reader.next() ?: break
                // It holds the length of the whole file, which would be wrong for a part of it.
                if (frame.isIndex()) continue
                parts.forEachIndexed { i, part ->
                    if (timeMs >= part.startMs && timeMs < part.endMs) {
                        val output = outputs[i] ?: part.open().also { outputs[i] = it }
                        output.write(frame)
                    }
                }
            }
        } finally {
            closeAll(outputs.filterNotNull())
        }
    }

    private fun closeAll(outputs: List<OutputStream>) {
        var problem: IOException? = null
        for (output in outputs) {
            try {
                output.close()
            } catch (e: IOException) {
                problem = e
            }
        }
        problem?.let { throw it }
    }

    private fun ByteArray.isIndex(): Boolean {
        val start = String(this, 0, minOf(size, 48), Charsets.ISO_8859_1)
        return "Xing" in start || "Info" in start || "VBRI" in start
    }

    private class FrameReader(input: InputStream) {
        private val input = input.buffered(64 * 1024)
        private var seconds = 0.0

        /** Where the next frame starts. */
        val timeMs: Long get() = (seconds * 1_000).toLong()

        init {
            skipTag()
        }

        fun next(): ByteArray? {
            while (true) {
                input.mark(MAX_FRAME + 4)
                val head = read(4)
                if (head.size < 4) return null
                val header = Header.parse(head)
                if (header != null) {
                    val rest = read(header.length - 4)
                    if (rest.size < header.length - 4) return null
                    // Damaged audio can look like a header, so the next frame has to fit too.
                    val following = read(4)
                    if (following.size < 4 || Header.parse(following) != null) {
                        input.reset()
                        skip(header.length)
                        seconds += header.samples.toDouble() / header.rate
                        return head + rest
                    }
                }
                input.reset()
                input.read()
            }
        }

        /** Shorter than [count] only at the end. Older Android versions lack readNBytes. */
        private fun read(count: Int): ByteArray {
            val bytes = ByteArray(count)
            var size = 0
            while (size < count) {
                val more = input.read(bytes, size, count - size)
                if (more < 0) return bytes.copyOf(size)
                size += more
            }
            return bytes
        }

        private fun skip(count: Int) {
            var left = count
            while (left > 0) left -= read(minOf(left, 64 * 1024)).size.also { if (it == 0) return }
        }

        /** Titles and cover pictures at the start. */
        private fun skipTag() {
            input.mark(10)
            val head = read(10)
            if (head.size == 10 && String(head, 0, 3, Charsets.ISO_8859_1) == "ID3") {
                var size = 0
                for (i in 6..9) size = (size shl 7) or (head[i].toInt() and 0x7F)
                skip(size)
            } else {
                input.reset()
            }
        }
    }

    private class Header(val length: Int, val samples: Int, val rate: Int) {
        companion object {
            private val RATES = intArrayOf(44_100, 48_000, 32_000)
            private val KBPS_1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
            private val KBPS_2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)

            fun parse(bytes: ByteArray): Header? {
                val b1 = bytes[1].toInt() and 0xFF
                val b2 = bytes[2].toInt() and 0xFF
                if (bytes[0].toInt() and 0xFF != 0xFF || b1 and 0xE0 != 0xE0) return null
                val version = (b1 shr 3) and 3 // 3 is MPEG 1, 2 is MPEG 2, 0 is MPEG 2.5
                val isLayer3 = (b1 shr 1) and 3 == 1
                val bitrate = b2 shr 4
                val rateIndex = (b2 shr 2) and 3
                if (version == 1 || !isLayer3 || bitrate == 0 || bitrate == 15 || rateIndex == 3) return null
                val isFirst = version == 3
                val rate = RATES[rateIndex] shr (if (isFirst) 0 else if (version == 2) 1 else 2)
                val kbps = (if (isFirst) KBPS_1 else KBPS_2)[bitrate]
                val padding = (b2 shr 1) and 1
                val length = (if (isFirst) 144 else 72) * kbps * 1_000 / rate + padding
                return Header(length, if (isFirst) 1_152 else 576, rate)
            }
        }
    }

    private const val MAX_FRAME = 2_881
}
