package app.openlisten.core

import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import app.openlisten.core.SoundKind.MUSIC
import app.openlisten.core.SoundKind.SINGING
import app.openlisten.core.SoundKind.TALKING

class SplitTest {
    private fun score(talking: Float = 0f, singing: Float = 0f, music: Float = 0f) =
        SoundModel.Scores().apply {
            add(0, talking)
            add(27, singing)
            add(137, music)
        }

    private val talk = score(talking = 0.8f)
    private val song = score(singing = 0.6f, music = 0.7f, talking = 0.3f)
    private val organ = score(music = 0.7f)
    private val quiet = score()

    /** Each pair is a sound and how many seconds of it. */
    private fun find(vararg parts: Pair<SoundModel.Scores, Int>) = Sections.find(
        parts.flatMap { (score, seconds) -> List(seconds / 2) { score } },
        parts.sumOf { it.second } * 1_000L + 3_000,
    )

    private fun kinds(vararg parts: Pair<SoundModel.Scores, Int>) = find(*parts).map { it.kind }

    @Test
    fun `finds each section and its time`() {
        val sections = find(talk to 60, song to 120, talk to 60)
        assertEquals(listOf(TALKING, SINGING, TALKING), sections.map { it.kind })
        assertEquals(0, sections.first().startMs)
        assertEquals(243_000, sections.last().endMs)
        assertEquals(60_500, sections[1].startMs)
        assertEquals(182_500, sections[1].endMs)
    }

    @Test
    fun `short interruptions do not split a song`() =
        assertEquals(listOf(SINGING), kinds(song to 60, talk to 8, song to 60, quiet to 4, song to 60))

    @Test
    fun `a pause splits songs but not talking`() {
        assertEquals(listOf(SINGING, SINGING), kinds(song to 60, quiet to 8, song to 60))
        assertEquals(listOf(TALKING), kinds(talk to 60, quiet to 4, organ to 2, quiet to 2, talk to 60))
    }

    @Test
    fun `an announcement does split two songs`() =
        assertEquals(listOf(SINGING, TALKING, SINGING), kinds(song to 60, talk to 20, song to 60))

    @Test
    fun `an introduction belongs to its song but a prelude does not`() {
        assertEquals(listOf(SINGING, TALKING), kinds(organ to 20, song to 60, talk to 30))
        assertEquals(listOf(MUSIC, SINGING), kinds(organ to 180, song to 60))
    }

    @Test
    fun `leaves out silence and very short sounds`() =
        assertEquals(listOf(TALKING), kinds(talk to 40, quiet to 30, song to 6, quiet to 30))

    @Test
    fun `names files and folders`() {
        assertEquals("01 Singing at 03m24s.mp3", SplitNames.file(1, Section(SINGING, 204_000, 300_000), "mp3"))
        assertEquals("12 Talking at 1h02m03s.m4a", SplitNames.file(12, Section(TALKING, 3_723_000, 3_800_000), "m4a"))
        assertEquals("My_church_20261228_140000_split", SplitNames.folder("My_church_20261228_140000.mp3"))
        assertTrue(SplitNames.isSplitFolder(SplitNames.folder("a.b/c.mp3")))
    }

    @Test
    fun `nothing to find`() {
        assertEquals(emptyList(), Sections.find(emptyList(), 1_000))
        assertEquals(emptyList(), find(quiet to 60))
    }

    @Test
    fun `windows overlap and keep their place when the rate changes`() {
        val rates = mutableListOf<Pair<Int, Int>>()
        val windows = SoundWindows { samples, rate -> talk.also { rates += samples.size to rate } }
        // Stereo in odd pieces, then mono at another rate.
        repeat(80) { windows.add(ShortArray(2_000), 2_000, 8_000, 2) }
        repeat(110) { windows.add(ShortArray(1_600), 1_600, 16_000, 1) }
        assertEquals(21_000, windows.durationMs)
        // One after 5 seconds and one for every 2 after that.
        assertEquals(9, rates.size)
        assertEquals(40_000 to 8_000, rates.first())
        assertEquals(80_000 to 16_000, rates.last())
        assertEquals(listOf(Section(TALKING, 0, 21_000)), windows.sections())
    }

    /** MPEG 1 layer 3, 128 kbit/s, 44.1 kHz: 417 bytes and about 26 ms. */
    private fun frame(fill: Int) = ByteArray(417) { fill.toByte() }.also {
        it[0] = 0xFF.toByte()
        it[1] = 0xFB.toByte()
        it[2] = 0x90.toByte()
        it[3] = 0
    }

    private fun cut(input: ByteArray, vararg ranges: LongRange): List<ByteArray?> {
        val outputs = arrayOfNulls<ByteArrayOutputStream>(ranges.size)
        Mp3Cutter.cut(
            input.inputStream(),
            ranges.mapIndexed { i, it -> Mp3Part(it.first, it.last) { ByteArrayOutputStream().also { o -> outputs[i] = o } } },
        )
        return outputs.map { it?.toByteArray() }
    }

    private fun join(vararg pieces: ByteArray) = pieces.reduce { a, b -> a + b }

    private val hundred = join(*Array(100) { frame(it) })

    @Test
    fun `cuts whole frames even where parts overlap`() {
        val (first, second, none) = cut(hundred, 0L..1_000L, 900L..2_000L, 60_000L..70_000L)
        assertTrue(join(*Array(39) { frame(it) }).contentEquals(first))
        assertTrue(join(*Array(42) { frame(it + 35) }).contentEquals(second))
        assertEquals(null, none)
    }

    @Test
    fun `skips tags, the index and damage`() {
        val tag = "ID3".toByteArray() + byteArrayOf(4, 0, 0, 0, 0, 1, 2) + ByteArray(130) { -1 }
        val index = frame(0).also { "Info".toByteArray().copyInto(it, 36) }
        // Looks like the start of a frame, but nothing fits after it.
        val damage = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 1, 2, 3)
        val (all) = cut(join(tag, index, frame(1), frame(2), damage, frame(3), frame(4)), 0L..5_000L)
        assertTrue(join(frame(1), frame(2), frame(3), frame(4)).contentEquals(all))
    }

    @Test
    fun `an input without MP3 audio gives nothing`() =
        assertEquals(listOf<ByteArray?>(null), cut(ByteArray(5_000) { it.toByte() }, 0L..5_000L))
}
