package com.wycstudios.runner.android.ui.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class LocalizationResourceParityTest {

    private val placeholderRegex = Regex("""%(?:(\d+)\$)?([-#+ 0,(<]*)(\d+)?(\.\d+)?([bBhHsScCdoxXeEfgGaAtT%n])""")

    private fun resDir(): File {
        val candidates = listOf(
            File("src/main/res"),
            File("app/src/main/res"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate app/src/main/res from ${File(".").absolutePath}")
    }

    private fun parseStrings(file: File): Map<String, String> {
        assertTrue("Missing resource file: ${file.path}", file.isFile)
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val map = LinkedHashMap<String, String>()
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as Element
            val name = el.getAttribute("name")
            assertFalse("Blank string name in ${file.path}", name.isBlank())
            assertFalse("Duplicate string key '$name' in ${file.path}", name in map)
            map[name] = el.textContent
        }
        return map
    }

    private fun parsePlurals(file: File): Map<String, Map<String, String>> {
        assertTrue("Missing resource file: ${file.path}", file.isFile)
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val pluralNodes = doc.getElementsByTagName("plurals")
        val map = LinkedHashMap<String, Map<String, String>>()
        for (i in 0 until pluralNodes.length) {
            val el = pluralNodes.item(i) as Element
            val name = el.getAttribute("name")
            assertFalse("Blank plurals name in ${file.path}", name.isBlank())
            assertFalse("Duplicate plurals key '$name' in ${file.path}", name in map)
            val items = LinkedHashMap<String, String>()
            val itemNodes = el.getElementsByTagName("item")
            for (j in 0 until itemNodes.length) {
                val itemEl = itemNodes.item(j) as Element
                val qty = itemEl.getAttribute("quantity")
                assertFalse("Blank quantity in plurals '$name' (${file.path})", qty.isBlank())
                assertFalse("Duplicate quantity '$qty' in plurals '$name' (${file.path})", qty in items)
                items[qty] = itemEl.textContent
            }
            map[name] = items
        }
        return map
    }

    private fun extractPlaceholders(value: String, key: String, localeLabel: String): Set<Pair<Int, String>> {
        val placeholders = LinkedHashSet<Pair<Int, String>>()
        var unindexedCount = 0
        for (match in placeholderRegex.findAll(value)) {
            val conversion = match.groupValues[5]
            if (conversion == "%" || conversion == "n") continue
            val rawPos = match.groupValues[1]
            val pos = if (rawPos.isNotEmpty()) {
                rawPos.toInt()
            } else {
                unindexedCount++
                unindexedCount
            }
            placeholders.add(pos to conversion)
        }
        if (placeholders.size > 1) {
            assertEquals(
                "Key '$key' in $localeLabel has multiple placeholders and must use explicit positional specifiers (e.g. %1\$s)",
                0,
                unindexedCount,
            )
        }
        return placeholders
    }

    @Test
    fun englishAndSimplifiedChineseStringResourcesHaveExactKeyAndPlaceholderParity() {
        val res = resDir()
        val enFile = File(res, "values/strings.xml")
        val zhFile = File(res, "values-zh-rCN/strings.xml")

        val enStrings = parseStrings(enFile)
        val zhStrings = parseStrings(zhFile)

        val missingInZh = enStrings.keys - zhStrings.keys
        val extraInZh = zhStrings.keys - enStrings.keys
        assertTrue("Keys missing in values-zh-rCN/strings.xml: $missingInZh", missingInZh.isEmpty())
        assertTrue("Extra keys in values-zh-rCN/strings.xml: $extraInZh", extraInZh.isEmpty())
        assertTrue("Expected substantial string catalog", enStrings.size >= 250)

        for ((key, enValue) in enStrings) {
            val zhValue = zhStrings.getValue(key)
            assertFalse("Blank EN string for '$key'", enValue.trim().isEmpty())
            assertFalse("Blank ZH string for '$key'", zhValue.trim().isEmpty())
            val enPlaceholders = extractPlaceholders(enValue, key, "en")
            val zhPlaceholders = extractPlaceholders(zhValue, key, "zh-rCN")
            assertEquals(
                "Format placeholder mismatch for '$key': EN='$enValue' vs ZH='$zhValue'",
                enPlaceholders,
                zhPlaceholders,
            )
        }
    }

    @Test
    fun englishAndSimplifiedChinesePluralsHaveExactKeyQuantitiesAndPlaceholders() {
        val res = resDir()
        val enPlurals = parsePlurals(File(res, "values/strings.xml"))
        val zhPlurals = parsePlurals(File(res, "values-zh-rCN/strings.xml"))

        assertEquals("Plurals key mismatch", enPlurals.keys, zhPlurals.keys)
        assertTrue("Expected plurals entries", enPlurals.isNotEmpty())

        // Android CLDR plural rules: English requires exactly {one, other}; Simplified Chinese uses only {other}.
        val expectedEnQuantities = setOf("one", "other")
        val expectedZhQuantities = setOf("other")

        for ((key, enItems) in enPlurals) {
            val zhItems = zhPlurals.getValue(key)
            assertEquals("EN plurals '$key' must define exactly $expectedEnQuantities", expectedEnQuantities, enItems.keys)
            assertEquals("ZH plurals '$key' must define exactly $expectedZhQuantities", expectedZhQuantities, zhItems.keys)

            val zhOtherValue = zhItems.getValue("other")
            assertFalse("Blank ZH plural '$key[other]'", zhOtherValue.trim().isEmpty())
            val zhPlaceholders = extractPlaceholders(zhOtherValue, key, "zh-rCN")

            for ((qty, value) in enItems) {
                assertFalse("Blank EN plural '$key[$qty]'", value.trim().isEmpty())
                val enQtyPlaceholders = extractPlaceholders(value, key, "en[$qty]")
                assertEquals(
                    "Plural placeholder mismatch between EN '$key[$qty]' and ZH '$key[other]'",
                    enQtyPlaceholders,
                    zhPlaceholders,
                )
            }
        }
    }

    @Test
    fun localesConfigAndResourceDirsStrictlyAllowOnlyEnglishAndSimplifiedChinese() {
        val res = resDir()
        val localesConfig = File(res, "xml/locales_config.xml")
        assertTrue("Missing xml/locales_config.xml", localesConfig.isFile)

        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(localesConfig)
        val localeNodes = doc.getElementsByTagName("locale")
        val declared = (0 until localeNodes.length).map { idx ->
            val el = localeNodes.item(idx) as Element
            el.getAttribute("android:name")
        }
        assertEquals(listOf("en", "zh-Hans"), declared)

        val stringResourceDirs = res.listFiles()
            .orEmpty()
            .filter { it.isDirectory && it.name.startsWith("values") && File(it, "strings.xml").isFile }
            .map { it.name }
            .sorted()
        assertEquals(listOf("values", "values-zh-rCN"), stringResourceDirs)
    }
}
