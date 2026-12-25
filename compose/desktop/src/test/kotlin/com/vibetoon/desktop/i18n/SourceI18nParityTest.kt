package com.vibetoon.desktop.i18n

import java.io.InputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Baseline e867 resources only; does not assert that Desktop UI uses these strings. */
class SourceI18nParityTest {
    private fun parse(input: InputStream): Map<String, String> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
            isXIncludeAware = false
            isExpandEntityReferences = false
        }
        val root = factory.newDocumentBuilder().parse(input).documentElement
        require(root.tagName == "resources")
        val strings = root.getElementsByTagName("string")
        val result = linkedMapOf<String, String>()
        for (i in 0 until strings.length) {
            val e = strings.item(i) as org.w3c.dom.Element
            val key = e.getAttribute("name")
            require(key.isNotBlank() && !result.containsKey(key)) { "Empty or duplicate resource key: $key" }
            result[key] = e.textContent
        }
        return result
    }
    private fun resource(locale: String): Map<String, String> =
        checkNotNull(javaClass.getResourceAsStream("/i18n/$locale.xml")).use(::parse)

    /** '{}' is the source i18n contract; also track common explicit printf tokens, ignoring %% and ordinary percentages. */
    private data class Placeholders(val braces: Int, val sequential: List<String>, val positional: List<String>)
    private fun placeholders(text: String): Placeholders {
        var braces = 0
        val sequential = mutableListOf<String>()
        val positional = mutableListOf<String>()
        var i = 0
        val printf = Regex("%(?:[1-9][0-9]*\\$)?[sdf]")
        while (i < text.length) {
            when {
                text.startsWith("{}", i) -> { braces++; i += 2 }
                text.startsWith("%%", i) -> i += 2
                text[i] == '%' -> {
                    val m = printf.find(text, i)?.takeIf { it.range.first == i }
                    if (m != null) { (if ('$' in m.value) positional else sequential).add(m.value); i = m.range.last + 1 } else i++
                }
                else -> i++
            }
        }
        return Placeholders(braces, sequential, positional.sorted()) // Only numbered arguments may reorder.
    }
    private fun differences(base: Map<String, String>, other: Map<String, String>): List<String> {
        val differences = mutableListOf<String>()
        (base.keys - other.keys).sorted().forEach { differences += "missing:$it" }
        (other.keys - base.keys).sorted().forEach { differences += "extra:$it" }
        for (key in (base.keys intersect other.keys).sorted()) {
            if (placeholders(base.getValue(key)) != placeholders(other.getValue(key))) differences += "placeholders:$key"
        }
        return differences
    }

    @Test fun baselineKeysAndPlaceholdersMatchAllFourLocales() {
        val ru = resource("ru")
        assertEquals(3127, ru.size)
        listOf("ui_the_archive_contains_several_project", "ui_the_file_is_empty_it_probably_didn_t",
            "ui_this_is_a_web_page_not_a_project_fil", "ui_the_tsproj_file_is_damaged_or_incomp",
            "ui_the_layer_isn_t_ready_for_drawing_st").forEach { assertTrue(it in ru, it) }
        assertTrue(ru.values.count { "{}" in it } > 0)
        for (locale in listOf("en", "ja", "zh-CN")) assertEquals(emptyList(), differences(ru, resource(locale)), locale)
    }

    @Test fun catchesMissingExtraAndPlaceholderChanges() {
        val base = mapOf("a" to "{} {}", "b" to "%1\$s %2\$d", "only" to "literal 50%")
        val other = mapOf("a" to "{}", "b" to "%2\$d %1\$s", "extra" to "100%")
        assertEquals(listOf("missing:only", "extra:extra", "placeholders:a"), differences(base, other))
        assertEquals(listOf("placeholders:a"), differences(mapOf("a" to "%s %d"), mapOf("a" to "%d %s")))
        assertEquals(emptyList(), differences(mapOf("a" to "50% %%"), mapOf("a" to "70% %%")))
    }

    @Test fun rejectsDuplicateKeysAndDoctype() {
        fun xml(s: String) = s.byteInputStream(Charsets.UTF_8)
        assertFailsWith<IllegalArgumentException> { parse(xml("<resources><string name='x'>A</string><string name='x'>B</string></resources>")) }
        assertFailsWith<org.xml.sax.SAXException> { parse(xml("<!DOCTYPE resources [<!ENTITY x SYSTEM 'file:///secret'>]><resources/>")) }
    }
}
