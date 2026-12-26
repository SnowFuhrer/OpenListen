package app.openlisten.desktop

import java.io.File
import java.io.IOException
import java.io.InputStream
import javazoom.jl.decoder.Bitstream
import javazoom.jl.decoder.BitstreamException
import javazoom.jl.decoder.Decoder
import javazoom.jl.decoder.Header
import javazoom.jl.decoder.JavaLayerException
import javazoom.jl.decoder.SampleBuffer

/** Interleaved 16-bit samples. The array is used again for the next frame. */
class Pcm(val samples: ShortArray, val length: Int, val rate: Int, val channels: Int)

/** Decodes MP3 audio one frame at a time, skipping any that are damaged. */
class Mp3Reader(input: InputStream) {
    private val bitstream = Bitstream(input)
    private var decoder = Decoder()
    private var format = 0 to false

    /** Blocks until there is a frame. Returns null at the end, or if the input failed. */
    fun next(): Pcm? {
        while (true) {
            val header = try {
                bitstream.readFrame() ?: return null
            } catch (_: BitstreamException) {
                return null
            }
            try {
                val newFormat = header.frequency() to (header.mode() == Header.SINGLE_CHANNEL)
                if (newFormat != format) {
                    // The decoder settles on one format for good.
                    decoder = Decoder()
                    format = newFormat
                }
                val buffer = decoder.decodeFrame(header, bitstream) as SampleBuffer
                return Pcm(
                    buffer.buffer, buffer.bufferLength, buffer.sampleFrequency, buffer.channelCount,
                )
            } catch (_: JavaLayerException) {
                // Try the next frame.
            } catch (_: IndexOutOfBoundsException) {
                // JLayer's way of reporting some damaged frames.
            } finally {
                bitstream.closeFrame()
            }
        }
    }

    companion object {
        /** Worked out from the bit rate, which these streams don't change along the way. */
        fun durationMs(file: File): Long = try {
            file.inputStream().buffered().use { input ->
                val header = Bitstream(input).readFrame()
                if (header == null) 0 else file.length() * 8_000 / header.bitrate()
            }
        } catch (_: IOException) {
            0
        } catch (_: JavaLayerException) {
            0
        }
    }
}
