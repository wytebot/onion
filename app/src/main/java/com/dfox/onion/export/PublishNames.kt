package com.dfox.onion.export

/** Where a finished export goes in shared storage, and what it is called. Pure rules, no Android APIs, so they run in JVM unit tests. */
object PublishNames {
    const val FOLDER = "Onion"

    /** A mix lands in Music/Onion, a stems zip in Download/Onion (MediaStore relative paths end with a slash). */
    fun relativePath(stems: Boolean): String = if (stems) "Download/$FOLDER/" else "Music/$FOLDER/"

    /** Human-readable place for messages. */
    fun placeLabel(stems: Boolean): String = if (stems) "Downloads/$FOLDER" else "Music/$FOLDER"

    /** Letters, digits, space, dot, dash and underscore only; never empty; at most 60 characters. */
    fun cleanTitle(name: String, fallback: String = "Onion mix"): String =
        name.replace(Regex("[^A-Za-z0-9 _.-]"), "_").trim().trim('.').take(60).trim().ifEmpty { fallback }

    /** File name shown in the Music or Files app: "<title>.<ext>", or "<title>-stems.zip". */
    fun displayName(projectName: String, format: String, stems: Boolean): String {
        val title = cleanTitle(projectName)
        return if (stems) "$title-stems.zip" else "$title.${if (format == "wav" || format == "mp3") format else "m4a"}"
    }
}
