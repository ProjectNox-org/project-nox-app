package eu.kanade.tachiyomi.extension.novel

import eu.kanade.tachiyomi.extension.novel.runtime.NovelJsModuleRegistry
import eu.kanade.tachiyomi.extension.novel.runtime.NovelJsRuntime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NovelJsPluginErrorCompatTest {

    @Test
    fun `registry exposes pluginError, novelStatus extended keys, fetchViaWebview, and typesConstants PluginError`() {
        val registry = NovelJsModuleRegistry()
        val modules = registry.modules().associateBy { it.name }

        val pluginErrorScript = modules["pluginError.js"]?.script
        assertNotNull(pluginErrorScript)
        assertTrue(pluginErrorScript!!.contains("__defineModule(\"@libs/pluginError\""))
        assertTrue(pluginErrorScript.contains("PluginError"))
        assertTrue(pluginErrorScript.contains("createPluginError"))
        assertTrue(pluginErrorScript.contains("httpError"))
        assertTrue(pluginErrorScript.contains("checkResponse"))
        assertTrue(pluginErrorScript.contains("isChallengeHtml"))
        assertTrue(pluginErrorScript.contains("assertNoChallenge"))
        assertTrue(pluginErrorScript.contains("isPluginError"))

        val novelStatusScript = modules["novelStatus.js"]?.script ?: ""
        assertTrue(novelStatusScript.contains("STUB: \"Stub\""))
        assertTrue(novelStatusScript.contains("Inactive: \"Inactive\""))

        val fetchScript = modules["fetch.js"]?.script ?: ""
        assertTrue(fetchScript.contains("function fetchViaWebview"))
        assertTrue(fetchScript.contains("exports.fetchViaWebview = fetchViaWebview"))

        val typesConstantsScript = modules["typesConstants.js"]?.script ?: ""
        assertTrue(typesConstantsScript.contains("require(\"@libs/pluginError\")"))
        assertTrue(typesConstantsScript.contains("PluginError: errorModule.PluginError"))
    }

    @Test
    fun `bootstrapScript normalizes @-slash-lib prefixes and module extensions`() {
        val bootstrap = NovelJsRuntime.bootstrapScript

        assertTrue(bootstrap.contains("@/lib/"))
        assertTrue(bootstrap.contains("@libs/"))
        assertTrue(bootstrap.contains("stripped"))
        assertEquals(true, bootstrap.contains("Module not found:"))
    }
}
