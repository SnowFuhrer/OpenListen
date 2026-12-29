package app.openlisten.core

/** Where split sections are saved: a folder of their own beside the recordings. */
object SplitNames {
    private const val SUFFIX = "_split"

    /** [fileName] is that of the file that was split. */
    fun folder(fileName: String): String =
        StreamRecorder.sanitizeFileName(fileName.substringBeforeLast('.')) + SUFFIX

    fun isSplitFolder(folder: String?) = folder?.endsWith(SUFFIX) == true

    /** Such as "02 Singing at 1h03m25s.mp3", so that sorting by name keeps the order. */
    fun file(number: Int, section: Section, extension: String): String {
        val kind = when (section.kind) {
            SoundKind.SINGING -> "Singing"
            SoundKind.TALKING -> "Talking"
            SoundKind.MUSIC -> "Music"
        }
        val seconds = section.startMs / 1_000
        val hours = if (seconds >= 3_600) "${seconds / 3_600}h" else ""
        return "%02d %s at %s%02dm%02ds.%s".format(
            number, kind, hours, seconds / 60 % 60, seconds % 60, extension,
        )
    }
}
