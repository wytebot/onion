package com.dfox.onion.data

/**
 * Which files in a project's audio folder nothing refers to any more. Pure (names in, names out) so it runs on the JVM.
 *
 * A file is kept when it is referenced by the project or its undo/redo history, or when it is derived from a kept file:
 *  - `X.fx-<tag>.wav`            baked pitch / voice-effect render of X
 *  - `X.r<rate>.v2.cache.wav`    resampled cache of X (also of a baked file, so the chain is followed)
 * Everything else that ends in `.wav` is an orphan: replaced takes, polish/denoise results the user undid past, cancelled jobs.
 */
object OrphanAudio {
    private val derived = Regex("""^(.+?)(\.fx-[0-9a-f-]+\.wav|\.r\d+\.v2\.cache\.wav)$""")

    /** The file [name] was derived from, or null if it is a primary file. */
    fun baseOf(name: String): String? = derived.matchEntire(name)?.groupValues?.get(1)

    fun orphans(names: Collection<String>, referenced: Set<String>): List<String> = names.filter { n ->
        if (!n.endsWith(".wav", ignoreCase = true)) return@filter false
        var cur: String? = n
        var depth = 0
        while (cur != null && depth++ < 6) {
            if (cur in referenced) return@filter false
            cur = baseOf(cur)
        }
        true
    }

    /** Every audio file name a project (or one of its history snapshots) points at. */
    fun referencedNames(projects: Collection<Project>): Set<String> {
        val out = HashSet<String>()
        for (p in projects) for (t in p.tracks) {
            t.audioFile?.let { out += it.substringAfterLast('/') }
            t.sourceFile?.let { out += it.substringAfterLast('/') }
            t.render?.let { out += it.base.substringAfterLast('/'); out += it.last.substringAfterLast('/') }
        }
        return out
    }
}
