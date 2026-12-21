package com.vibetoon.desktop.theme

/** Minimal KDE .colors reader. Unknown keys stay raw; required RGB tokens fail closed. */
internal class KdeColors private constructor(private val values: Map<Pair<String, String>, String>) {
    data class Rgb(val red: Int, val green: Int, val blue: Int)

    fun rgb(section: String, key: String): Rgb {
        val raw = requireNotNull(values[section to key]) { "Missing color [$section] $key" }
        val components = raw.split(',')
        require(components.size == 3) { "Expected RGB [$section] $key" }
        val v = components.map { it.trim().toIntOrNull()?.takeIf { n -> n in 0..255 }
            ?: throw IllegalArgumentException("Invalid RGB [$section] $key") }
        return Rgb(v[0], v[1], v[2])
    }

    companion object {
        fun parse(text: String): KdeColors {
            val result = mutableMapOf<Pair<String, String>, String>()
            var section: String? = null
            for ((index, line) in text.lineSequence().withIndex()) {
                val s = line.trim().removePrefix("\uFEFF")
                if (s.isEmpty() || s.startsWith('#') || s.startsWith(';')) continue
                if (s.startsWith('[') && s.endsWith(']')) {
                    section = s.substring(1, s.length - 1).trim().also { require(it.isNotEmpty()) }
                    continue
                }
                val equals = s.indexOf('=')
                require(section != null && equals > 0) { "Malformed .colors line ${index + 1}" }
                val key = s.substring(0, equals).trim()
                require(key.isNotEmpty()) { "Empty .colors key" }
                val pair = section to key
                require(pair !in result) { "Duplicate .colors key [$section] $key" }
                result[pair] = s.substring(equals + 1).trim()
            }
            return KdeColors(result)
        }

        fun loadResource(): KdeColors {
            val stream = checkNotNull(KdeColors::class.java.getResourceAsStream("/assets/catppuccin/CatppuccinFrappeBlue.colors"))
            return stream.bufferedReader(Charsets.UTF_8).use { parse(it.readText()) }
        }
    }
}
