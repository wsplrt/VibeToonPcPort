package com.vibetoon.domain.project

/**
 * Lexical validation of one ZIP entry name for a future Windows importer.
 * Returns a slash-separated relative path or null. This does not access the filesystem,
 * detect collisions or protect against symlinks, junctions, races or ZIP bombs.
 */
object DesktopArchivePath {
    fun normalize(name: String, directory: Boolean = false): String? {
        if (name.isEmpty() || name.length > 4096) return null
        var path = name.replace('\\', '/')
        if (path.startsWith('/')) return null // Includes root, UNC and device paths.
        if (directory && path.endsWith('/')) path = path.dropLast(1)
        if (path.isEmpty()) return null
        val parts = path.split('/')
        if (parts.any { !validSegment(it) }) return null
        return parts.joinToString("/")
    }

    private fun validSegment(part: String): Boolean {
        if (part.isEmpty() || part == "." || part == ".." || part.length > 255 ||
            part.endsWith(' ') || part.endsWith('.')) return false
        var i = 0
        while (i < part.length) {
            val c = part[i]
            if (c.code < 32 || c.code == 127 || c in "<>:\"|?*") return false
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= part.length || !Character.isLowSurrogate(part[i + 1])) return false
                i++
            } else if (Character.isLowSurrogate(c)) return false
            i++
        }
        // Windows device names remain reserved with an extension, in any directory.
        val stem = part.substringBefore('.').trimEnd(' ').uppercase(java.util.Locale.ROOT)
        if (stem in setOf("CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$") ||
            (stem.length == 4 && (stem.startsWith("COM") || stem.startsWith("LPT")) && stem[3] in "123456789¹²³")) return false
        return true
    }
}
