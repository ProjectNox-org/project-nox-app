package eu.kanade.tachiyomi.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

class I18nCompletenessTest {

    private val targetLocales = listOf(
        "pt-rBR",
        "pt",
        "es",
        "ar",
        "ja",
        "ko",
        "ru",
        "zh-rCN",
        "zh-rTW",
    )

    private val modules = listOf("i18n", "i18n-at")

    private val printfSpecRegex = Regex("""%(?:[0-9]+\$)?(?:[a-zA-Z%]|\.[0-9]+[fF])""")

    private val ptLeakRegex = Regex(
        """\b(não|você|tópico|tópicos|capítulo|capítulos|configuração|configurações|tradução|traduções|usuário|usuários|biblioteca|histórico|salvar|enviar|baixar|excluir|obrigatório|padrão|disponível|nenhum|nenhuma|selecione|carregando|aguarde|concluir|avançar|voltar|fechar|obras|mangá|mangás|automático|automática|nuvem|arquivo|arquivos|guardar)\b""",
        RegexOption.IGNORE_CASE,
    )

    private fun resolveRepoRoot(): File {
        var cur: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (cur != null) {
            if (File(cur, "settings.gradle.kts").exists() && File(cur, "i18n").exists()) {
                return cur
            }
            cur = cur.parentFile
        }
        error("Could not locate project root from ${System.getProperty("user.dir")}")
    }

    private fun parseStringsXml(file: File): LinkedHashMap<String, Pair<Boolean, String>> {
        assertTrue(file.exists(), "Missing strings.xml: ${file.absolutePath}")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.documentElement.getElementsByTagName("string")
        val map = LinkedHashMap<String, Pair<Boolean, String>>(nodes.length)
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as Element
            val name = el.getAttribute("name")
            assertFalse(map.containsKey(name), "Duplicate <string name=\"$name\"> in ${file.absolutePath}")
            val translatable = el.getAttribute("translatable") != "false"
            map[name] = translatable to el.textContent
        }
        return map
    }

    @Test
    fun `all target locales have valid xml, zero duplicates, complete keys and placeholder parity`() {
        val root = resolveRepoRoot()
        for (mod in modules) {
            val baseFile = File(root, "$mod/src/commonMain/moko-resources/base/strings.xml")
            val baseStrings = parseStringsXml(baseFile)
            val translatableBase = baseStrings.filterValues { it.first }.mapValues { it.value.second }

            // Ensure base/strings.xml contains zero leaked Portuguese UI words
            val leaks = translatableBase.filter { (_, v) -> ptLeakRegex.containsMatchIn(v) }
            assertTrue(
                leaks.isEmpty(),
                "Portuguese text leaked into $mod/base/strings.xml: ${leaks.keys.take(10)}",
            )

            for (locale in targetLocales) {
                val locFile = File(root, "$mod/src/commonMain/moko-resources/$locale/strings.xml")
                val locStrings = parseStringsXml(locFile)
                val locValues = locStrings.mapValues { it.value.second }

                val missing = translatableBase.keys - locValues.keys
                assertTrue(
                    missing.isEmpty(),
                    "$mod/$locale missing ${missing.size} keys (first 10: ${missing.take(10)})",
                )

                val mismatched = mutableListOf<String>()
                for ((key, baseVal) in translatableBase) {
                    val locVal = locValues.getValue(key)
                    if (baseVal.isNotBlank() && locVal.isBlank()) {
                        mismatched += "$key: blank translation"
                        continue
                    }
                    val baseSpecs = printfSpecRegex.findAll(baseVal).map { it.value }.toSet()
                    val locSpecs = printfSpecRegex.findAll(locVal).map { it.value }.toSet()
                    if (baseSpecs != locSpecs) {
                        mismatched += "$key: base=$baseSpecs vs $locale=$locSpecs"
                    }
                }
                assertEquals(
                    emptyList<String>(),
                    mismatched,
                    "Format specifier mismatches in $mod/$locale",
                )
            }
        }
    }
}
