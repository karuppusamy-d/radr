package net.techbuz.ridehud.i18n

import org.junit.Assert.fail
import org.junit.Test
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class TranslationParityTest {

    private data class LocaleResources(
        val translatableStrings: MutableMap<String, String> = linkedMapOf(),
        val nonTranslatableStrings: MutableSet<String> = linkedSetOf(),
        val translatablePlurals: MutableMap<String, Map<String, String>> = linkedMapOf(),
        val nonTranslatablePlurals: MutableSet<String> = linkedSetOf(),
    )

    @Test
    fun appResourcesHaveParityAcrossAllSupportedLocales() {
        val resDir = resolveResDir("src/main/res", "app/src/main/res")
        assertModuleParity("app", resDir, SUPPORTED_NON_ENGLISH_LOCALES)
    }

    @Test
    fun wearResourcesHaveParityAcrossAllSupportedLocales() {
        val resDir = resolveResDir("../wear/src/main/res", "wear/src/main/res")
        assertModuleParity("wear", resDir, SUPPORTED_NON_ENGLISH_LOCALES)
    }

    private fun resolveResDir(vararg candidates: String): File {
        for (path in candidates) {
            val file = File(path)
            if (file.isDirectory) return file
        }
        error("Could not locate res directory from cwd=${File(".").absolutePath}; tried ${candidates.joinToString()}")
    }

    private fun assertModuleParity(moduleName: String, resDir: File, locales: List<String>) {
        val errors = mutableListOf<String>()
        val baseDir = File(resDir, "values")
        if (!baseDir.isDirectory) {
            fail("$moduleName: missing base directory ${baseDir.path}")
        }
        val base = loadLocaleResources(baseDir, "$moduleName/values", errors)
        for (locale in locales) {
            val targetDir = File(resDir, "values-$locale")
            if (!targetDir.isDirectory) {
                errors += "$moduleName/values-$locale: missing directory"
                continue
            }
            val translated = loadLocaleResources(targetDir, "$moduleName/values-$locale", errors)
            val prefix = "$moduleName/values-$locale"
            checkStrings(prefix, base, translated, errors)
            checkPlurals(prefix, locale, base, translated, errors)
        }
        if (errors.isNotEmpty()) {
            fail("Translation parity violations (${errors.size}):\n${errors.joinToString("\n")}")
        }
    }

    private fun checkStrings(
        prefix: String,
        base: LocaleResources,
        translated: LocaleResources,
        errors: MutableList<String>,
    ) {
        val allTranslated = translated.translatableStrings.keys + translated.nonTranslatableStrings
        for (key in base.nonTranslatableStrings) {
            if (key in allTranslated) {
                errors += "$prefix: non-translatable string '$key' must not be translated"
            }
        }
        for (key in base.translatableStrings.keys) {
            val targetValue = translated.translatableStrings[key]
            if (targetValue == null) {
                if (key in translated.nonTranslatableStrings) {
                    errors += "$prefix: string '$key' must be translatable"
                } else {
                    errors += "$prefix: missing string '$key'"
                }
                continue
            }
            if (targetValue.isBlank()) {
                errors += "$prefix: string '$key' is blank"
                continue
            }
            val expectedSpecs = formatSpecifiers(base.translatableStrings.getValue(key))
            val actualSpecs = formatSpecifiers(targetValue)
            if (expectedSpecs != actualSpecs) {
                errors += "$prefix: string '$key' format specifiers mismatch: expected $expectedSpecs, got $actualSpecs"
            }
        }
        for (key in allTranslated) {
            if (key !in base.translatableStrings && key !in base.nonTranslatableStrings) {
                errors += "$prefix: extra string '$key' not present in base values/"
            }
        }
    }

    private fun checkPlurals(
        prefix: String,
        locale: String,
        base: LocaleResources,
        translated: LocaleResources,
        errors: MutableList<String>,
    ) {
        val allTranslated = translated.translatablePlurals.keys + translated.nonTranslatablePlurals
        for (key in base.nonTranslatablePlurals) {
            if (key in allTranslated) {
                errors += "$prefix: non-translatable plurals '$key' must not be translated"
            }
        }
        for ((key, baseItems) in base.translatablePlurals) {
            val targetItems = translated.translatablePlurals[key]
            if (targetItems == null) {
                if (key in translated.nonTranslatablePlurals) {
                    errors += "$prefix: plurals '$key' must be translatable"
                } else {
                    errors += "$prefix: missing plurals '$key'"
                }
                continue
            }
            val quantities = when (locale) {
                "ja", "ko" -> setOf("other")
                "es", "fr", "it" -> setOf("one", "many", "other")
                else -> baseItems.keys
            }
            if (targetItems.keys != quantities) {
                errors += "$prefix: plurals '$key' expected $quantities, got ${targetItems.keys.sorted()}"
            }
            for ((quantity, targetValue) in targetItems) {
                if (targetValue.isBlank()) {
                    errors += "$prefix: plurals '$key' quantity '$quantity' is blank"
                    continue
                }
                // Extra CLDR quantities such as French 'many' fall back to the base 'other' specifiers.
                val reference = baseItems[quantity] ?: baseItems["other"] ?: continue
                val expectedSpecs = formatSpecifiers(reference)
                val actualSpecs = formatSpecifiers(targetValue)
                if (expectedSpecs != actualSpecs) {
                    errors += "$prefix: plurals '$key' quantity '$quantity' format specifiers mismatch: expected $expectedSpecs, got $actualSpecs"
                }
            }
        }
        for (key in allTranslated) {
            if (key !in base.translatablePlurals && key !in base.nonTranslatablePlurals) {
                errors += "$prefix: extra plurals '$key' not present in base values/"
            }
        }
    }

    private fun loadLocaleResources(
        dir: File,
        label: String,
        errors: MutableList<String>,
    ): LocaleResources {
        val resources = LocaleResources()
        val xmlFiles = dir.listFiles { file -> file.isFile && file.extension == "xml" }?.sortedBy { it.name }.orEmpty()
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val builder = factory.newDocumentBuilder()
        var foundStringOrPluralFile = false
        for (file in xmlFiles) {
            val document = builder.parse(file)
            val root = document.documentElement ?: continue
            if (root.tagName != "resources") continue
            val children = root.childNodes
            for (i in 0 until children.length) {
                val node = children.item(i)
                if (node.nodeType != Node.ELEMENT_NODE) continue
                val element = node as Element
                val name = element.getAttribute("name").takeIf { it.isNotBlank() } ?: continue
                val translatable = element.getAttribute("translatable") != "false"
                when (element.tagName) {
                    "string" -> {
                        foundStringOrPluralFile = true
                        if (name in resources.translatableStrings || name in resources.nonTranslatableStrings) {
                            errors += "$label/${file.name}: duplicate string '$name'"
                            continue
                        }
                        if (translatable) {
                            resources.translatableStrings[name] = element.textContent
                        } else {
                            resources.nonTranslatableStrings += name
                        }
                    }
                    "plurals" -> {
                        foundStringOrPluralFile = true
                        if (name in resources.translatablePlurals || name in resources.nonTranslatablePlurals) {
                            errors += "$label/${file.name}: duplicate plurals '$name'"
                            continue
                        }
                        val items = linkedMapOf<String, String>()
                        val itemNodes = element.childNodes
                        for (j in 0 until itemNodes.length) {
                            val itemNode = itemNodes.item(j)
                            if (itemNode.nodeType != Node.ELEMENT_NODE) continue
                            val itemEl = itemNode as Element
                            if (itemEl.tagName != "item") continue
                            val quantity = itemEl.getAttribute("quantity").takeIf { it.isNotBlank() } ?: continue
                            if (quantity in items) {
                                errors += "$label/${file.name}: duplicate quantity '$quantity' in plurals '$name'"
                                continue
                            }
                            items[quantity] = itemEl.textContent
                        }
                        if (translatable) {
                            resources.translatablePlurals[name] = items
                        } else {
                            resources.nonTranslatablePlurals += name
                        }
                    }
                }
            }
        }
        if (!foundStringOrPluralFile) {
            errors += "$label: no <string> or <plurals> entries found"
        }
        return resources
    }

    private fun formatSpecifiers(value: String): Set<String> =
        SPECIFIER_REGEX.findAll(value.replace("%%", ""))
            .map { it.value }
            .toSet()

    companion object {
        private val SUPPORTED_NON_ENGLISH_LOCALES = listOf("de", "fr", "es", "it", "nl", "ja", "ko", "ta", "hi")
        private val SPECIFIER_REGEX = Regex("""%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[bBhHsScCdoxXeEfgGaAtT]""")
    }
}
