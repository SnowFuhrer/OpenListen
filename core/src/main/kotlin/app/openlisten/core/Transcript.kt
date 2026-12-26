package app.openlisten.core

/**
 * The most recent caption text, as one running paragraph.
 *
 * The recogniser hands over text in segments that can start in the middle of a word, so
 * segments are joined exactly as they come, with their own leading spaces.
 */
class Transcript(private val maxLength: Int = 600) {
    private var settled = ""

    /** The text so far, ending with a segment that may still change. */
    fun with(segment: String): String = shorten(settled + segment).trimStart()

    /** Keeps a segment that won't change any more. */
    fun settle(segment: String) {
        settled = shorten(settled + segment)
    }

    /** The audio jumped, so whatever comes next isn't part of the last word. */
    fun gap() {
        if (settled.isNotBlank()) settled = settled.trimEnd() + " … "
    }

    fun clear() {
        settled = ""
    }

    /** Drops the oldest text, up to a space so that no word is cut in half. */
    private fun shorten(text: String): String {
        if (text.length <= maxLength) return text
        val tail = text.takeLast(maxLength)
        val space = tail.indexOf(' ')
        return if (space < 0) tail else tail.substring(space)
    }
}
