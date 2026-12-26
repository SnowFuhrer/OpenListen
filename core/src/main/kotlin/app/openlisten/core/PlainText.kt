package app.openlisten.core

private val HIDDEN = Regex("(?is)<!--.*?-->|<(script|style)\\b.*?(?:</\\1\\s*>|\\z)")
private val LINE_BREAK = Regex(
    "(?i)</?(?:br|p|div|li|ul|ol|h[1-6]|tr|table|blockquote|section|article|hr)\\b[^>]*>",
)
private val TAG = Regex("<[/!?a-zA-Z](?:\"[^\"]*\"|'[^']*'|[^'\">]++)*+>")
private val ENTITY = Regex("&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z]+);")
private val INVISIBLE = Regex("[\\u00AD\\u200B\\uFEFF]")
private val SPACES = Regex("[\\s\\u00A0]+")

private val NAMED = mapOf(
    "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
    "ndash" to "–", "mdash" to "—", "hellip" to "…", "bull" to "•", "middot" to "·",
    "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”", "copy" to "©",
    "reg" to "®", "trade" to "™", "deg" to "°", "eacute" to "é", "egrave" to "è",
    "aacute" to "á", "iacute" to "í", "oacute" to "ó", "uacute" to "ú", "ntilde" to "ñ",
    "uuml" to "ü", "ouml" to "ö", "auml" to "ä", "ccedil" to "ç", "szlig" to "ß",
)

/** Turns a description that may be web page markup into plain lines, or null if it is blank. */
internal fun plainText(markup: String): String? {
    var text = markup
    if (TAG.containsMatchIn(text)) {
        text = text.replace(HIDDEN, "").replace(SPACES, " ")
            .replace(LINE_BREAK, "\n").replace(TAG, "")
    }
    return text.replace(ENTITY) { decode(it.groupValues[1]) ?: it.value }
        .replace(INVISIBLE, "")
        .lines()
        .map { it.replace(SPACES, " ").trim() }
        .filter { it.isNotEmpty() }
        .joinToString("\n")
        .ifEmpty { null }
}

private fun decode(entity: String): String? {
    if (!entity.startsWith("#")) return NAMED[entity]
    val code = if (entity[1] in "xX") entity.drop(2).toInt(16) else entity.drop(1).toInt()
    val valid = Character.isValidCodePoint(code) && code !in 0xD800..0xDFFF
    return if (valid && (code >= 32 || code == 9 || code == 10)) String(Character.toChars(code))
    else ""
}
