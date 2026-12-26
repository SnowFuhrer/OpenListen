package app.openlisten.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlainTextTest {
    @Test
    fun leavesPlainTextAlone() {
        for (text in listOf("Sunday Morning service 10:45", "5 < 6 & 7 > 2", "Tom & Jerry; AT&T")) {
            assertEquals(text, plainText(text))
        }
    }

    /** Shortened from the real "newtestament" stream. */
    @Test
    fun stripsMarkupAndStyles() {
        val markup = """<div style="text-align: justify;"><p style="color: rgb(99, 107, 111);">""" +
            """This bridge plays the New Testament in a never ending loop.</p>""" +
            """<p style="font-family: &quot;Helvetica Neue&quot;, Arial;">BIBLE COPYRIGHT</p>""" +
            """<div class="description"><p>Text: Public Domain.</p><p><br></p>""" +
            """<p><a href="https://listentochurch.com/a.mp3?x=1>2" target="_blank">Copyright""" +
            "\n   Information</a></p></div></div>"
        assertEquals(
            "This bridge plays the New Testament in a never ending loop.\n" +
                "BIBLE COPYRIGHT\nText: Public Domain.\nCopyright Information",
            plainText(markup),
        )
    }

    @Test
    fun dropsScriptsStylesAndComments() {
        assertEquals(
            "Hello there",
            plainText("<style>p > a { x: 1 }</style><!-- <b>no</b> -->Hello <SCRIPT>if (a<b) {}</SCRIPT>there"),
        )
        assertEquals("Hello", plainText("Hello<script>never closed"))
    }

    @Test
    fun decodesEntitiesOnce() {
        assertEquals("A & B “C” – é é ’", plainText("A&nbsp;&amp;&nbsp;B &ldquo;C&rdquo; &ndash; &#233; &#xE9; &rsquo;"))
        assertEquals("<b>&lt;", plainText("&lt;b&gt;&amp;lt;"))
        assertEquals("&unknown; ab", plainText("&unknown; a&#0;&#xD800;&#9999999;b"))
    }

    @Test
    fun blankMarkupIsNull() {
        assertNull(plainText(""))
        assertNull(plainText("<p>&nbsp;</p>\n<br/><p>&#8203;</p>"))
    }

    @Test
    fun copesWithVeryLongMarkup() {
        assertEquals("x", plainText("<p style=\"" + "a: b; ".repeat(50_000) + "\">x</p>"))
        assertEquals("x", plainText("<p " + "a='b' ".repeat(5_000) + ">x</p>"))
    }
}
