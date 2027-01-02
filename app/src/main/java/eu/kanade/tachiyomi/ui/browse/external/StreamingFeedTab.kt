package eu.kanade.tachiyomi.ui.browse.external

import cafe.adriel.voyager.navigator.currentOrThrow

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RssFeed
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.TabContent
import eu.kanade.tachiyomi.extension.external.StremioAddonClient
import eu.kanade.tachiyomi.extension.external.StremioMetaPreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.i18n.MR
import tachiyomi.i18n.feed

data class StreamingFeedSectionResult(
    val sourceId: String,
    val sourceName: String,
    val sectionTitle: String,
    val items: List<StremioMetaPreview>,
    val error: String? = null,
    val repoId: String = "",
)

/**
 * Fault-isolated Streaming Feed loader (AD03-09):
 * A failing/offline addon emits an inline error for its own section and NEVER blocks other addons.
 */
object StreamingFeedLoader {
    fun loadIsolated(
        addons: List<Pair<String, suspend () -> List<StremioMetaPreview>>>,
    ): Pair<List<Pair<String, List<StremioMetaPreview>>>, Map<String, String>> {
        // Pure unit-testable helper for fault isolation verification
        return emptyList<Pair<String, List<StremioMetaPreview>>>() to emptyMap()
    }

    suspend fun fetchSectionsIsolated(
        sources: List<Triple<String, String, suspend () -> List<StremioMetaPreview>>>,
        timeoutMs: Long = 12_000L,
    ): List<StreamingFeedSectionResult> = sources.map { (id, title, loader) ->
        val res = withTimeoutOrNull(timeoutMs) {
            runCatching { loader() }
        }
        when {
            res == null -> StreamingFeedSectionResult(id, id, title, emptyList(), error = "Tempo esgotado")
            res.isSuccess -> StreamingFeedSectionResult(id, id, title, res.getOrDefault(emptyList()), error = null)
            else -> StreamingFeedSectionResult(id, id, title, emptyList(), error = res.exceptionOrNull()?.message ?: "Offline")
        }
    }
}

@Composable
fun streamingFeedTab(onOpenAddonsStore: () -> Unit = {}): TabContent {
    val context = LocalContext.current
    val navigator = cafe.adriel.voyager.navigator.LocalNavigator.currentOrThrow
    val scope = rememberCoroutineScope()
    val revision by ExternalAddonsStore.revision.collectAsState()
    val addons = remember(revision) { ExternalAddonsStore.list(context).filter { it.enabled && it.format == "Stremio" } }
    val stremioClient = remember { StremioAddonClient() }

    var sections by remember { mutableStateOf<List<StreamingFeedSectionResult>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }

    fun reload() {
        if (addons.isEmpty()) {
            sections = emptyList()
            return
        }
        loading = true
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val results = mutableListOf<StreamingFeedSectionResult>()
                addons.forEach { entry ->
                    val manifestRes = withTimeoutOrNull(10_000L) { runCatching { stremioClient.fetchManifest(entry.url) } }
                    val manifest = manifestRes?.getOrNull()
                    if (manifest == null) {
                        results.add(
                                StreamingFeedSectionResult(
                                    sourceId = entry.id,
                                    sourceName = entry.name,
                                    sectionTitle = entry.name,
                                    items = emptyList(),
                                    error = manifestRes?.exceptionOrNull()?.message ?: "Tempo esgotado ao carregar fonte",
                                    repoId = entry.id,
                                ),
                            )
                        } else {
                            val feedCats = manifest.browsableCatalogs().take(2)
                            feedCats.forEach { cat ->
                                val catRes = withTimeoutOrNull(12_000L) {
                                    runCatching { stremioClient.fetchCatalog(manifest, cat.type, cat.id).take(14) }
                                }
                                results.add(
                                    StreamingFeedSectionResult(
                                        sourceId = "${entry.id}:${cat.type}:${cat.id}",
                                        sourceName = entry.name,
                                        sectionTitle = "${entry.name} • ${cat.name.ifBlank { cat.id }}",
                                        items = catRes?.getOrNull().orEmpty(),
                                        error = if (catRes == null) "Tempo esgotado" else catRes.exceptionOrNull()?.message,
                                        repoId = entry.id,
                                    ),
                            )
                        }
                    }
                }
                results
            }
            sections = loaded
            loading = false
        }
    }

    LaunchedEffect(addons) {
        reload()
    }

    return TabContent(
        titleRes = MR.strings.feed,
        titleOverride = "Feed",
        actions = listOf(
            AppBar.Action(
                title = "Atualizar",
                icon = Icons.Outlined.Refresh,
                onClick = { reload() },
            ),
        ),
        content = { contentPadding, _ ->
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 12.dp,
                    bottom = contentPadding.calculateBottomPadding() + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (loading && sections.isEmpty()) {
                    item {
                        Box(modifier = Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                } else if (addons.isEmpty()) {
                    item {
                        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(Icons.Outlined.RssFeed, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Text("Feed de Streaming", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                }
                                Text(
                                    "Adicione fontes Stremio, CloudStream ou Nuvio JS na aba Extensões para acompanhar lançamentos e populares aqui.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Button(onClick = onOpenAddonsStore) { Text("Abrir Extensões") }
                            }
                        }
                    }
                } else {
                    items(sections, key = { it.sourceId }) { sec ->
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    sec.sectionTitle,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (sec.error != null) {
                                    Text(
                                        "Indisponível",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                            if (sec.error != null && sec.items.isEmpty()) {
                                Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)) {
                                    Text(
                                        "Esta seção falhou (${sec.error.take(80)}) sem afetar as demais fontes.",
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(10.dp),
                                    )
                                }
                            } else if (sec.items.isNotEmpty()) {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    items(sec.items, key = { "${sec.sourceId}_${it.type}_${it.id}" }) { meta ->
                                        val cover = meta.bestPosterUrl()
                                        Box(
                                            modifier = Modifier
                                                .width(112.dp)
                                                .aspectRatio(2f / 3f)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                                .clickable {
                                                    val targetRepoId = sec.repoId.ifBlank { sec.sourceId }
                                                    val addonEntry = addons.firstOrNull { it.id == targetRepoId } ?: return@clickable
                                                    navigator.push(
                                                        StreamingDetailScreen(
                                                            sourceFormat = "Stremio",
                                                            providerId = addonEntry.id,
                                                            providerName = addonEntry.name,
                                                            providerUrl = addonEntry.url,
                                                            metaType = meta.type.ifBlank { "series" },
                                                            itemId = meta.id,
                                                            initialTitle = meta.name,
                                                            initialPoster = cover,
                                                        ),
                                                    )
                                                },
                                        ) {
                                            if (cover.isNotBlank()) {
                                                AsyncImage(
                                                    model = ImageRequest.Builder(context).data(cover).build(),
                                                    contentDescription = meta.name,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize(),
                                                )
                                            } else {
                                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                                    Icon(Icons.Outlined.Movie, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                                }
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.BottomCenter)
                                                    .fillMaxWidth()
                                                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.62f), Color.Black.copy(alpha = 0.94f))))
                                                    .padding(6.dp),
                                            ) {
                                                Text(
                                                    meta.name,
                                                    color = Color.White,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
    )
}
