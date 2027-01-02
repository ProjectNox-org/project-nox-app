package eu.kanade.tachiyomi.ui.manga.recommendations

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import coil3.compose.AsyncImage
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.recommendations.RecommendationItem
import eu.kanade.tachiyomi.data.recommendations.RecommendationMediaKind
import eu.kanade.tachiyomi.data.recommendations.RecommendationProviderResult
import eu.kanade.tachiyomi.data.recommendations.RecommendationsRepository
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalAnimeSearchScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalNovelSearchScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import kotlinx.coroutines.launch
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.i18n.manga_recommendations_empty
import tachiyomi.i18n.rec_library_category
import tachiyomi.i18n.rec_library_provider
import tachiyomi.i18n.rec_provider_community
import tachiyomi.i18n.rec_provider_similar
import tachiyomi.i18n.rec_querying_providers
import tachiyomi.i18n.rec_refresh
import tachiyomi.i18n.rec_retry
import tachiyomi.i18n.rec_saved_badge
import tachiyomi.i18n.rec_screen_title
import tachiyomi.i18n.rec_source_related_category
import tachiyomi.i18n.rec_source_related_title

class RecommendationsScreen(
    private val mangaId: Long,
    private val initialTitle: String,
    private val mediaKind: RecommendationMediaKind,
) : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val screenModel = rememberScreenModel { RecommendationsViewModel(mangaId, mediaKind) }
        val state by screenModel.state.collectAsState()
        val scope = rememberCoroutineScope()

        val openItem: (RecommendationItem) -> Unit = { item ->
            val local = item.localManga
            val srcId = item.sourceId
            when {
                local != null -> navigator.push(MangaScreen(local.id, true))
                srcId != null && item.url.isNotBlank() && (item.sourceId == srcId || !item.url.startsWith("http")) -> {
                    scope.launch {
                        val resolved = runCatching {
                            Injekt.get<NetworkToLocalManga>().invoke(
                                Manga.create().copy(
                                    source = srcId,
                                    url = item.url,
                                    title = item.title,
                                    thumbnailUrl = item.coverUrl,
                                    favorite = false,
                                ),
                            )
                        }.getOrNull()
                        if (resolved != null) {
                            navigator.push(MangaScreen(resolved.id, true))
                        } else {
                            val targetScreen = when (mediaKind) {
                                RecommendationMediaKind.ANIME -> GlobalAnimeSearchScreen(item.title)
                                RecommendationMediaKind.NOVEL -> GlobalNovelSearchScreen(item.title)
                                RecommendationMediaKind.MANGA -> GlobalSearchScreen(item.title)
                            }
                            navigator.push(targetScreen)
                        }
                    }
                }
                else -> {
                    val targetScreen = when (mediaKind) {
                        RecommendationMediaKind.ANIME -> GlobalAnimeSearchScreen(item.title)
                        RecommendationMediaKind.NOVEL -> GlobalNovelSearchScreen(item.title)
                        RecommendationMediaKind.MANGA -> GlobalSearchScreen(item.title)
                    }
                    navigator.push(targetScreen)
                }
            }
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = stringResource(MR.strings.rec_screen_title),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = state.workTitle.ifBlank { initialTitle }
                            if (sub.isNotBlank()) {
                                Text(
                                    text = sub,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { navigator.pop() }) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null)
                        }
                    },
                    actions = {
                        IconButton(onClick = { screenModel.load(forceRefresh = true) }) {
                            Icon(Icons.Outlined.Refresh, contentDescription = stringResource(MR.strings.rec_refresh))
                        }
                    },
                )
            },
        ) { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .navigationBarsPadding(),
            ) {
                if (state.isLoading && state.results.isNotEmpty()) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                when {
                    state.isLoading && state.results.isEmpty() -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CircularProgressIndicator()
                                Text(
                                    text = stringResource(MR.strings.rec_querying_providers),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    state.results.all { it.items.isEmpty() } -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(32.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(44.dp),
                                )
                                Text(
                                    text = stringResource(MR.strings.manga_recommendations_empty),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                TextButton(onClick = { screenModel.load(forceRefresh = true) }) {
                                    Text(stringResource(MR.strings.rec_retry))
                                }
                            }
                        }
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            items(state.results, key = { it.providerId }) { group ->
                                ProviderSection(
                                    result = group,
                                    onRetry = { screenModel.load(forceRefresh = true) },
                                    onItemClick = openItem,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderSection(
    result: RecommendationProviderResult,
    onRetry: () -> Unit,
    onItemClick: (RecommendationItem) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                val localizedTitle = when (result.providerId) {
                    RecommendationsViewModel.PROVIDER_ID_LOCAL -> stringResource(MR.strings.rec_library_provider)
                    RecommendationsRepository.SOURCE_RELATED_PROVIDER_ID -> stringResource(MR.strings.rec_source_related_title, result.providerName)
                    "mu_community" -> "MangaUpdates · ${stringResource(MR.strings.rec_provider_community)}"
                    "mu_similar" -> "MangaUpdates · ${stringResource(MR.strings.rec_provider_similar)}"
                    else -> result.providerName
                }
                val localizedCategory = when (result.providerId) {
                    RecommendationsViewModel.PROVIDER_ID_LOCAL -> stringResource(MR.strings.rec_library_category)
                    RecommendationsRepository.SOURCE_RELATED_PROVIDER_ID -> stringResource(MR.strings.rec_source_related_category)
                    "mu_similar" -> stringResource(MR.strings.rec_provider_similar)
                    else -> stringResource(MR.strings.rec_provider_community)
                }
                Text(
                    text = localizedTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = localizedCategory,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (result.items.isNotEmpty()) {
                Text(
                    text = "${result.items.size}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        if (result.errorMessage != null && result.items.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = result.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextButton(onClick = onRetry) {
                        Text(stringResource(MR.strings.rec_retry))
                    }
                }
            }
        } else if (result.items.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(result.items, key = { it.id }) { item ->
                    Column(
                        modifier = Modifier
                            .width(106.dp)
                            .clickable { onItemClick(item) },
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(106.dp)
                                .height(150.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                        ) {
                            AsyncImage(
                                model = item.coverUrl,
                                contentDescription = item.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            if (item.localManga != null) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(4.dp),
                                ) {
                                    Text(
                                        text = stringResource(MR.strings.rec_saved_badge),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
