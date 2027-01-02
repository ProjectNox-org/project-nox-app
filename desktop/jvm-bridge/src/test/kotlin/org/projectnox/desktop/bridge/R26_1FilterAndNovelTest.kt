package org.projectnox.desktop.bridge

import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.source.model.Filter
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class R26_1FilterAndNovelTest {

    private class TextF(name: String, state: String = "") : Filter.Text(name, state)
    private class CheckF(name: String, state: Boolean = false) : Filter.CheckBox(name, state)
    private class SelectF(name: String, values: Array<String>, state: Int = 0) : Filter.Select<String>(name, values, state)
    private class TriF(name: String, state: Int = STATE_IGNORE) : Filter.TriState(name, state)
    private class SortF(name: String, values: Array<String>, state: Selection? = null) : Filter.Sort(name, values, state)
    private class GroupF(name: String, state: List<Filter<*>>) : Filter.Group<Filter<*>>(name, state)

    private class ATextF(name: String, state: String = "") : AnimeFilter.Text(name, state)
    private class ACheckF(name: String, state: Boolean = false) : AnimeFilter.CheckBox(name, state)
    private class ASelectF(name: String, values: Array<String>, state: Int = 0) : AnimeFilter.Select<String>(name, values, state)
    private class ATriF(name: String, state: Int = STATE_IGNORE) : AnimeFilter.TriState(name, state)
    private class ASortF(name: String, values: Array<String>, state: Selection? = null) : AnimeFilter.Sort(name, values, state)
    private class AGroupF(name: String, state: List<AnimeFilter<*>>) : AnimeFilter.Group<AnimeFilter<*>>(name, state)

    @Test
    fun `reteste 06 manga and anime Filter Text clears cleanly and never turns JsonNull into literal null`() {
        val mText = TextF("Autor", "Anterior")
        val aText = ATextF("Estudio", "Anterior")

        val sequence = listOf<Pair<kotlinx.serialization.json.JsonElement?, String>>(
            JsonPrimitive("Coração 日本語 العربية") to "Coração 日本語 العربية",
            JsonPrimitive("") to "",
            JsonPrimitive("   ") to "   ",
            JsonPrimitive("Preenchido") to "Preenchido",
            JsonNull to "",
        )
        for ((patchState, expected) in sequence) {
            val patches = buildJsonArray {
                add(buildJsonObject {
                    put("index", 0)
                    if (patchState != null) put("state", patchState)
                })
            }
            applyMangaFilterPatches(listOf(mText), patches)
            applyAnimeFilterPatches(listOf(aText), patches)
            assertEquals(expected, mText.state, "Manga Filter.Text mismatch for $patchState")
            assertEquals(expected, aText.state, "AnimeFilter.Text mismatch for $patchState")
            assertFalse(mText.state == "null")
            assertFalse(aText.state == "null")
        }

        // Omitted state field also clears to ""
        mText.state = "Residual"
        aText.state = "Residual"
        val omitted = buildJsonArray { add(buildJsonObject { put("index", 0) }) }
        applyMangaFilterPatches(listOf(mText), omitted)
        applyAnimeFilterPatches(listOf(aText), omitted)
        assertEquals("", mText.state)
        assertEquals("", aText.state)
    }

    @Test
    fun `reteste 05 nested groups sort checkbox tristate select preserve hierarchy and indices`() {
        val innerCheck = CheckF("Colorido", false)
        val innerTri = TriF("Ação", Filter.TriState.STATE_IGNORE)
        val innerGroup = GroupF("Subgrupo", listOf(innerCheck, innerTri))
        val rootSelect = SelectF("Idioma", arrayOf("Todos", "PT-BR", "EN"), 0)
        val rootSort = SortF("Ordem", arrayOf("Nome", "Data", "Nota"), Filter.Sort.Selection(0, true))
        val rootGroup = GroupF("Gêneros", listOf(Filter.Header("Topo"), Filter.Separator(), innerGroup))
        val rootList = listOf<Filter<*>>(rootSelect, rootSort, rootGroup)

        val patches = buildJsonArray {
            add(buildJsonObject { put("index", 0); put("state", 1) })
            add(buildJsonObject {
                put("index", 1)
                put("state", buildJsonObject { put("index", 2); put("ascending", false) })
            })
            add(buildJsonObject {
                put("index", 2)
                put("children", buildJsonArray {
                    add(buildJsonObject {
                        put("index", 2)
                        put("state", buildJsonArray {
                            add(buildJsonObject { put("index", 0); put("state", true) })
                            add(buildJsonObject { put("index", 1); put("state", Filter.TriState.STATE_EXCLUDE) })
                        })
                    })
                })
            })
        }
        applyMangaFilterPatches(rootList, patches)
        assertEquals(1, rootSelect.state)
        assertEquals(Filter.Sort.Selection(2, false), rootSort.state)
        assertTrue(innerCheck.state)
        assertEquals(Filter.TriState.STATE_EXCLUDE, innerTri.state)

        // JsonNull resets Sort to null cleanly
        applyMangaFilterPatches(rootList, buildJsonArray {
            add(buildJsonObject { put("index", 1); put("state", JsonNull) })
        })
        assertNull(rootSort.state)

        // Same recursive contract on AnimeFilter
        val aCheck = ACheckF("Dublado", false)
        val aTri = ATriF("Isekai", AnimeFilter.TriState.STATE_IGNORE)
        val aSub = AGroupF("Sub", listOf(aCheck, aTri))
        val aSel = ASelectF("Qualidade", arrayOf("Auto", "1080p", "720p"), 0)
        val aSort = ASortF("Ordem", arrayOf("Popular", "Recente"), null)
        val aRoot = AGroupF("Raiz", listOf(AnimeFilter.Header("H"), AnimeFilter.Separator(), aSub))
        applyAnimeFilterPatches(
            listOf<AnimeFilter<*>>(aSel, aSort, aRoot),
            buildJsonArray {
                add(buildJsonObject { put("index", 0); put("state", 99) }) // clamped to lastIndex = 2
                add(buildJsonObject {
                    put("index", 1)
                    put("state", buildJsonObject { put("index", 1); put("ascending", true) })
                })
                add(buildJsonObject {
                    put("index", 2)
                    put("children", buildJsonArray {
                        add(buildJsonObject {
                            put("index", 2)
                            put("children", buildJsonArray {
                                add(buildJsonObject { put("index", 0); put("state", true) })
                                add(buildJsonObject { put("index", 1); put("state", AnimeFilter.TriState.STATE_INCLUDE) })
                            })
                        })
                    })
                })
            },
        )
        assertEquals(2, aSel.state)
        assertEquals(AnimeFilter.Sort.Selection(1, true), aSort.state)
        assertTrue(aCheck.state)
        assertEquals(AnimeFilter.TriState.STATE_INCLUDE, aTri.state)
    }

    @Test
    fun `reteste 07 and 12 novel js filters escape line separators quotes unicode and return empty honestly`() {
        val tricky = "Linha1\nLinha2 \"aspas\" \\barra\\ \u2028sep1\u2029sep2 Coração 日本語 العربية"
        val patches = buildJsonArray {
            add(buildJsonObject { put("key", "q"); put("type", "text"); put("state", tricky) })
            add(buildJsonObject { put("key", "nullTxt"); put("type", "text"); put("state", JsonNull) })
            add(buildJsonObject { put("key", "sort"); put("type", "radio"); put("state", 1) })
            add(buildJsonObject {
                put("key", "tags")
                put("type", "multi_select")
                put("state", JsonArray(listOf(JsonPrimitive("acao"), JsonPrimitive("fantasia"))))
            })
            add(buildJsonObject {
                put("key", "genres")
                put("type", "group")
                put("children", buildJsonArray {
                    add(buildJsonObject { put("key", "drama"); put("type", "tristate"); put("state", 1) })
                    add(buildJsonObject { put("key", "horror"); put("type", "tristate"); put("state", 2) })
                    add(buildJsonObject { put("key", "ignored"); put("type", "tristate"); put("state", 0) })
                })
            })
        }
        val jsExpr = NovelRuntime.buildMergedNovelFiltersJs(patches)
        assertFalse(jsExpr.contains('\u2028'), "U+2028 must be escaped inside JS string literal")
        assertFalse(jsExpr.contains('\u2029'), "U+2029 must be escaped inside JS string literal")
        assertTrue(jsExpr.contains("\\u2028"))
        assertTrue(jsExpr.contains("\\u2029"))

        // Real Rhino execution verifying popular vs latest flag, tricky filter values, and honest []
        val pluginFile = File.createTempFile("r26-1-novel-", ".js").apply {
            writeText(
                """
                exports.default = {
                  id: 'r26-1-filter-lab',
                  name: 'R26.1 Filter Lab',
                  site: 'https://example.invalid',
                  lang: 'pt-BR',
                  version: '1.0.0',
                  filters: {
                    q: { type: 'Text', label: 'Busca', value: 'old' },
                    nullTxt: { type: 'Text', label: 'Nulo', value: 'old-not-null' },
                    sort: { type: 'Picker', label: 'Ordem', value: 'pop', options: [
                      { label: 'Popular', value: 'pop' },
                      { label: 'Recente', value: 'new' }
                    ]},
                    tags: { type: 'CheckboxGroup', label: 'Tags', value: [] },
                    genres: { type: 'ExcludableCheckboxGroup', label: 'Gêneros', value: { include: [], exclude: [] } }
                  },
                  popularNovels: function(page, opts) {
                    var f = (opts && opts.filters) || {};
                    if (f.q && f.q.value === 'EMPTY_HONEST') {
                      return [];
                    }
                    var mode = (opts && opts.showLatestNovels) ? 'LATEST' : 'POPULAR';
                    var summary = mode + '|p=' + page + '|sort=' + (f.sort && f.sort.value)
                      + '|null=' + (f.nullTxt && f.nullTxt.value === '' ? 'EMPTY' : String(f.nullTxt && f.nullTxt.value))
                      + '|tags=' + ((f.tags && f.tags.value) || []).join(',')
                      + '|inc=' + ((f.genres && f.genres.value && f.genres.value.include) || []).join(',')
                      + '|exc=' + ((f.genres && f.genres.value && f.genres.value.exclude) || []).join(',')
                      + '|qlen=' + ((f.q && f.q.value) ? f.q.value.length : -1);
                    return [{ name: summary, path: '/n/1', cover: '' }];
                  }
                };
                """.trimIndent(),
            )
        }
        try {
            val pop = NovelRuntime.popular(buildJsonObject {
                put("jsPath", pluginFile.absolutePath)
                put("page", 1)
                put("filters", patches)
            })
            assertEquals("rhino-lnreader-js", pop["runtime"]?.jsonPrimitive?.content)
            val titlePop = pop["novels"]!!.jsonArray[0].jsonObject["title"]!!.jsonPrimitive.content
            assertEquals(
                "POPULAR|p=1|sort=new|null=EMPTY|tags=acao,fantasia|inc=drama|exc=horror|qlen=${tricky.length}",
                titlePop,
            )

            val lat = NovelRuntime.latest(buildJsonObject {
                put("jsPath", pluginFile.absolutePath)
                put("page", 2)
                put("filters", patches)
            })
            assertEquals("rhino-lnreader-js", lat["runtime"]?.jsonPrimitive?.content)
            val titleLat = lat["novels"]!!.jsonArray[0].jsonObject["title"]!!.jsonPrimitive.content
            assertTrue(titleLat.startsWith("LATEST|p=2|"), "latest() must pass showLatestNovels=true, got: $titleLat")

            val empty = NovelRuntime.popular(buildJsonObject {
                put("jsPath", pluginFile.absolutePath)
                put("page", 1)
                put("filters", buildJsonArray {
                    add(buildJsonObject { put("key", "q"); put("type", "text"); put("state", "EMPTY_HONEST") })
                })
            })
            assertEquals("rhino-lnreader-js", empty["runtime"]?.jsonPrimitive?.content)
            assertTrue(empty["novels"]!!.jsonArray.isEmpty(), "Empty [] must remain honest without fallback")
        } finally {
            pluginFile.delete()
        }
    }
}
