package com.vibetoon.desktop

import java.util.IdentityHashMap

/** Bounded, one-line diagnostics; does not change the underlying Throwable or recovery decision. */
internal fun diagnosticText(value: String?, fallback: String = "unknown"): String {
    val text = value ?: fallback
    val out = StringBuilder()
    var offset = 0
    while (offset < text.length) {
        val cp = Character.codePointAt(text, offset)
        val encoded = when (cp) {
            10 -> "\\n"
            13 -> "\\r"
            9 -> "\\t"
            else -> when {
                Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT.toInt() ||
                    cp == 0x2028 || cp == 0x2029 || cp in 0xD800..0xDFFF -> "?"
                else -> String(Character.toChars(cp))
            }
        }
        if (out.length + encoded.length > 240) { out.append("…"); return out.toString() }
        out.append(encoded)
        offset += Character.charCount(cp)
    }
    return out.toString()
}

internal fun diagnosticDetail(error: Throwable): String =
    "${error.javaClass.simpleName}: ${diagnosticText(error.message)}"

internal data class RelatedErrors(val errors: List<Throwable>, val truncated: Boolean)

/** Traverse cause/suppressed graphs by identity, including nested cleanup, with strict limits. */
internal fun relatedErrors(root: Throwable): RelatedErrors {
    val queue = ArrayDeque<Pair<Throwable, Boolean>>()
    val visited = IdentityHashMap<Throwable, Boolean>()
    val reported = IdentityHashMap<Throwable, Boolean>()
    val results = mutableListOf<Throwable>()
    queue.add(root to false)
    var truncated = false
    while (queue.isNotEmpty() && visited.size < 64) {
        val (node, accompanying) = queue.removeFirst()
        if (accompanying && node !== root && reported.put(node, true) == null) {
            if (results.size < 8) results.add(node) else truncated = true
        }
        if (visited.put(node, true) != null) continue
        for (suppressed in node.suppressed) {
            if (queue.size < 64) queue.addLast(suppressed to true) else truncated = true
        }
        node.cause?.let { if (queue.size < 64) queue.addLast(it to false) else truncated = true }
    }
    if (queue.isNotEmpty()) truncated = true
    return RelatedErrors(results, truncated)
}

internal fun relatedErrorLines(error: Throwable, prefix: String): List<String> {
    val related = relatedErrors(error)
    return related.errors.map { "$prefix: ${diagnosticDetail(it)}" } +
        if (related.truncated) listOf("$prefix: additional details omitted") else emptyList()
}
