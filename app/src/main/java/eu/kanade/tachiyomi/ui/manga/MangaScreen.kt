package eu.kanade.tachiyomi.ui.manga

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.core.net.toUri
import androidx.palette.graphics.Palette
import coil3.asDrawable
import coil3.imageLoader
import coil3.request.ImageRequest
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.presentation.theme.TachiyomiTheme
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.theme.background.NoxAppBackground
import eu.kanade.tachiyomi.data.coil.getBestColor
import eu.kanade.tachiyomi.util.system.getBitmapOrNull
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.util.collectAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.core.util.ifSourcesLoaded
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.presentation.browse.components.RemoveMangaDialog
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.components.ManageMergeSourcesDialog
import eu.kanade.presentation.components.NavigatorAdaptiveSheet
import eu.kanade.presentation.manga.ChapterSettingsDialog
import eu.kanade.presentation.manga.DuplicateMangaDialog
import eu.kanade.presentation.manga.EditCoverAction
import eu.kanade.presentation.manga.MangaScreen
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.presentation.manga.components.DeleteChaptersDialog
import eu.kanade.presentation.manga.components.MangaCoverDialog
import eu.kanade.presentation.manga.components.ScanlatorFilterDialog
import eu.kanade.presentation.manga.components.SetIntervalDialog
import eu.kanade.presentation.util.AssistContentScreen
import eu.kanade.presentation.util.Screen
import eu.kanade.presentation.util.isTabletUi
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.isLocalOrStub
import tachiyomi.source.local.isLocal
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalAnimeSearchScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalNovelSearchScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.category.CategoryScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.manga.notes.MangaNotesScreen
import eu.kanade.tachiyomi.ui.manga.track.TrackInfoDialogHomeScreen
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import eu.kanade.tachiyomi.ui.webview.WebViewScreen
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.tachiyomi.util.system.toShareIntent
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.feature.migration.config.MigrationConfigScreen
import mihon.feature.migration.dialog.MigrateMangaDialog
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.merge.model.ContentType
import tachiyomi.presentation.core.screens.LoadingScreen
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.i18n.novel_epub_export_error
import tachiyomi.i18n.novel_epub_saved
import tachiyomi.i18n.novel_generating_epub

class MangaScreen(
    private val mangaId: Long,
    val fromSource: Boolean = false,
) : Screen(), AssistContentScreen {

    private var assistUrl: String? = null

    override fun onProvideAssistUrl() = assistUrl

    @Composable
    override fun Content() {
        if (!ifSourcesLoaded()) {
            LoadingScreen()
            return
        }

        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val haptic = LocalHapticFeedback.current
        val scope = rememberCoroutineScope()
        val viewModel = viewModel<MangaViewModel>(
            factory = MangaViewModel.Factory,
            extras = CreationExtras {
                set(MangaViewModel.MANGA_ID_KEY, mangaId)
                set(MangaViewModel.IS_FROM_SOURCE_KEY, fromSource)
            },
        )

        val state by viewModel.state.collectAsStateWithLifecycle()

        if (state is MangaViewModel.State.Loading) {
            LoadingScreen()
            return
        }

        val successState = state as MangaViewModel.State.Success
        // Route Streaming library works directly into the unified StreamingDetailScreen (R24)
        val rawUrl = successState.manga.url
        val isStreamingScheme = rawUrl.startsWith("stremio://", ignoreCase = true) ||
            rawUrl.startsWith("cs3://", ignoreCase = true) ||
            rawUrl.startsWith("nuvio://", ignoreCase = true) ||
            rawUrl.startsWith("streaming://", ignoreCase = true)
        if (isStreamingScheme) {
            val match = Regex("""^(stremio|cs3|nuvio|streaming)://([^/]+)/([^/]+)(?:/(.+))?$""", RegexOption.IGNORE_CASE).find(rawUrl)
            if (match != null) {
                val scheme = match.groupValues[1].lowercase()
                val provId = match.groupValues[2]
                val mType = if (match.groupValues[4].isNotEmpty()) match.groupValues[3] else "series"
                val mId = java.net.URLDecoder.decode(if (match.groupValues[4].isNotEmpty()) match.groupValues[4] else match.groupValues[3], "UTF-8")
                val addonEntry = remember(provId) {
                    eu.kanade.tachiyomi.ui.browse.external.ExternalAddonsStore.list(context).firstOrNull { it.id == provId }
                }
                val pluginEntry = remember(provId, scheme) {
                    if (scheme == "streaming" && addonEntry == null) {
                        eu.kanade.tachiyomi.ui.browse.external.ExternalAddonsStore.listPlugins(context).firstOrNull { it.id == provId }
                    } else {
                        null
                    }
                }
                val fmt = when (scheme) {
                    "stremio" -> "Stremio"
                    "nuvio" -> "Nuvio JS"
                    "streaming" -> addonEntry?.format ?: pluginEntry?.format ?: "CloudStream"
                    else -> "CloudStream"
                }
                eu.kanade.tachiyomi.ui.browse.external.StreamingDetailScreen(
                    sourceFormat = fmt,
                    providerId = provId,
                    providerName = addonEntry?.name ?: pluginEntry?.name ?: successState.manga.author.orEmpty().ifBlank { fmt },
                    providerUrl = addonEntry?.url.orEmpty(),
                    metaType = mType,
                    itemId = mId,
                    initialTitle = successState.manga.title,
                    initialPoster = successState.manga.thumbnailUrl.orEmpty(),
                    existingMangaId = successState.manga.id,
                ).Content()
                return
            }
        }
        val isHttpSource = remember(successState.manga.id, successState.source.id) {
            val s = successState.source
            s is HttpSource || s is eu.kanade.tachiyomi.animesource.online.AnimeHttpSource || s is eu.kanade.tachiyomi.novelsource.online.NovelHttpSource
        }

        LaunchedEffect(successState.manga, viewModel.source) {
            if (isHttpSource) {
                try {
                    withIOContext {
                        assistUrl = getMangaUrl(viewModel.manga, viewModel.source)
                    }
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e) { "Failed to get manga URL" }
                }
            }
        }

        val isNovel = successState.source is eu.kanade.tachiyomi.source.INovelSource
        val isLocalReflowableEpub = successState.chapters.any {
            eu.kanade.tachiyomi.ui.reader.ChapterReaderRouter.isLocalReflowableEpub(it.chapter.url)
        }
        val isLocalPdf = successState.chapters.any {
            it.chapter.url.substringBefore('#').endsWith(".pdf", ignoreCase = true)
        }
        val isAnime = (successState.source is eu.kanade.tachiyomi.animesource.AnimeSource) || successState.isAnime || viewModel.isAnime
        LaunchedEffect(successState.manga.id, successState.manga.title) {
            val incognito = runCatching {
                Injekt.get<eu.kanade.domain.base.BasePreferences>().incognitoMode.get()
            }.getOrDefault(false)
            val kindLabel = when {
                isAnime -> "Explorando anime"
                isNovel -> "Explorando novel"
                else -> "Explorando mangá"
            }
            Injekt.get<eu.kanade.tachiyomi.data.discord.DiscordRichPresenceManager>()
                .updateCustomNavigationPresence(
                    actionLabel = kindLabel,
                    contextLabel = successState.manga.title,
                    isIncognito = incognito,
                    smallLabel = successState.source.name,
                    screen = eu.kanade.tachiyomi.data.discord.DiscordAppScreen.WORK_DETAILS,
                )
        }

        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        val themeCoverBased by uiPreferences.themeCoverBased.collectAsState()
        var seedColor by remember { mutableStateOf<Color?>(null) }

        LaunchedEffect(successState.manga.thumbnailUrl, successState.manga.coverLastModified, themeCoverBased) {
            if (!themeCoverBased) {
                seedColor = null
                return@LaunchedEffect
            }
            withIOContext {
                try {
                    val request = ImageRequest.Builder(context)
                        .data(successState.manga)
                        .size(160, 240)
                        .build()
                    val result = context.imageLoader.execute(request)
                    val bitmap = result.image?.asDrawable(context.resources)?.getBitmapOrNull()
                    if (bitmap != null) {
                        val softwareBitmap = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
                            bitmap.config == android.graphics.Bitmap.Config.HARDWARE
                        ) {
                            bitmap.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                        } else {
                            bitmap
                        }
                        if (softwareBitmap != null) {
                            try {
                                val palette = Palette.from(softwareBitmap).generate()
                                val bestColor = palette.getBestColor()
                                if (bestColor != null) {
                                    seedColor = Color(bestColor)
                                }
                            } finally {
                                if (softwareBitmap !== bitmap) {
                                    softwareBitmap.recycle()
                                }
                            }
                        }
                    }
                } catch (_: Exception) {}
            }
        }

        val backgroundStyle by uiPreferences.appBackgroundStyle.collectAsState()
        val isDetailBackdropActive = backgroundStyle != AppBackgroundStyle.NONE &&
            !(themeCoverBased && seedColor != null)

        TachiyomiTheme(seedColor = seedColor) {
            CompositionLocalProvider(LocalNoxBackgroundActive provides isDetailBackdropActive) {
                val detailContent: @Composable () -> Unit = {
                    MangaScreen(
                        state = successState,
                        snackbarHostState = viewModel.snackbarHostState,
                        nextUpdate = successState.manga.expectedNextUpdate,
                        isTabletUi = isTabletUi(),
                        chapterSwipeStartAction = viewModel.chapterSwipeStartAction,
                        chapterSwipeEndAction = viewModel.chapterSwipeEndAction,
                        navigateUp = navigator::pop,
                        onChapterClicked = { openChapter(context, it, successState.source, isAnime) },
                        onDownloadChapter = viewModel::runChapterDownloadActions.takeIf { !successState.source.isLocalOrStub() },
                        onTranslationChapter = viewModel::runChapterTranslationActions.takeIf { !isAnime && !isLocalReflowableEpub && !isLocalPdf },
                        onExportTranslatedChaptersClicked = { items: List<ChapterList.Item> ->
                            viewModel.exportTranslatedChaptersToCbz(items, shareAfter = false)
                        }.takeIf { !isNovel && !isAnime && !isLocalReflowableEpub && !isLocalPdf },
                        onAddToLibraryClicked = {
                            if (successState.manga.favorite) {
                                viewModel.showRemoveFromLibraryDialog()
                            } else {
                                viewModel.toggleFavorite()
                            }
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        },
                        onWebViewClicked = {
                            openMangaInWebView(
                                navigator,
                                viewModel.manga,
                                viewModel.source,
                            )
                        }.takeIf { isHttpSource },
                        onWebViewLongClicked = {
                            copyMangaUrl(
                                context,
                                viewModel.manga,
                                viewModel.source,
                            )
                        }.takeIf { isHttpSource },
                        onTrackingClicked = {
                            if (!successState.hasLoggedInTrackers) {
                                navigator.push(SettingsScreen(SettingsScreen.Destination.Tracking))
                            } else {
                                viewModel.showTrackDialog()
                            }
                        },
                        onTagSearch = { scope.launch { performGenreSearch(navigator, it, viewModel.source!!, isAnime, isNovel) } },
                        onFilterButtonClicked = viewModel::showSettingsDialog,
                        onRefresh = viewModel::fetchAllFromSource,
                        onContinueReading = { continueReading(context, viewModel.getNextUnreadChapter(), successState.source, isAnime) },
                        onSearch = { query, global -> scope.launch { performSearch(navigator, query, global, isAnime, isNovel) } },
                        onCoverClicked = viewModel::showCoverDialog,
            onShareClicked = { shareManga(context, viewModel.manga, viewModel.source) }.takeIf { isHttpSource },
            onDownloadActionClicked = viewModel::runDownloadAction.takeIf { !successState.source.isLocalOrStub() },
            onTranslateDownloadedClicked = viewModel::translateDownloadedChapters
                .takeIf { !isNovel && !isAnime && !isLocalReflowableEpub && !isLocalPdf && successState.hasDownloadedChaptersToTranslate },
            onEditCategoryClicked = viewModel::showChangeCategoryDialog.takeIf { successState.manga.favorite },
            onEditFetchIntervalClicked = viewModel::showSetFetchIntervalDialog.takeIf {
                successState.manga.favorite
            },
            onMigrateClicked = {
                navigator.push(MigrationConfigScreen(successState.manga.id))
            }.takeIf { successState.manga.favorite },
            onEditNotesClicked = { navigator.push(MangaNotesScreen(manga = successState.manga)) },
            onToggleAutomaticTranslation = viewModel::toggleAutomaticTranslation.takeIf { !isNovel && !isAnime && !isLocalReflowableEpub && !isLocalPdf },
            onClickManageMergeSources = viewModel::showManageSourcesDialog.takeIf { successState.isMerged },
            onSelectMergeSource = viewModel::selectMergeSource.takeIf { successState.isMerged },
            onSplitMergeSource = { sourceId: Long -> viewModel.splitMergeSources(listOf(sourceId)) }.takeIf { successState.isMerged },
            onRecommendationClick = { navigator.push(MangaScreen(it.id)) },
            onExternalRecommendationClick = { item ->
                val local = item.localManga
                val srcId = item.sourceId
                when {
                    local != null -> navigator.push(MangaScreen(local.id, true))
                    srcId != null && item.url.isNotBlank() && (item.sourceId == srcId || !item.url.startsWith("http")) -> {
                        scope.launch {
                            val resolved = runCatching {
                                Injekt.get<tachiyomi.domain.manga.interactor.NetworkToLocalManga>().invoke(
                                    tachiyomi.domain.manga.model.Manga.create().copy(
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
                                val searchScreen = when {
                                    isAnime -> GlobalAnimeSearchScreen(item.title)
                                    isNovel -> GlobalNovelSearchScreen(item.title)
                                    else -> GlobalSearchScreen(item.title)
                                }
                                navigator.push(searchScreen)
                            }
                        }
                    }
                    else -> {
                        val searchScreen = when {
                            isAnime -> GlobalAnimeSearchScreen(item.title)
                            isNovel -> GlobalNovelSearchScreen(item.title)
                            else -> GlobalSearchScreen(item.title)
                        }
                        navigator.push(searchScreen)
                    }
                }
            },
            onSeeAllRecommendationsClick = {
                val mediaKind = when {
                    isAnime -> eu.kanade.tachiyomi.data.recommendations.RecommendationMediaKind.ANIME
                    isNovel -> eu.kanade.tachiyomi.data.recommendations.RecommendationMediaKind.NOVEL
                    else -> eu.kanade.tachiyomi.data.recommendations.RecommendationMediaKind.MANGA
                }
                navigator.push(
                    eu.kanade.tachiyomi.ui.manga.recommendations.RecommendationsScreen(
                        mangaId = successState.manga.id,
                        initialTitle = successState.manga.title,
                        mediaKind = mediaKind,
                    ),
                )
            },
            onEditInfoClicked = { navigator.push(EditMangaInfoScreen(successState.manga.id)) },
            onExportEpubClicked = if (isNovel) {
                {
                    context.toast(context.stringResource(MR.strings.novel_generating_epub))
                    scope.launch {
                        val result = eu.kanade.tachiyomi.extension.novel.epub.NovelEpubExporter.exportNovelToEpub(
                            context = context,
                            manga = successState.manga,
                            chapters = successState.chapters.map { it.chapter },
                            preferTranslated = true,
                        )
                        result.onSuccess { epubFile ->
                            context.toast(context.stringResource(MR.strings.novel_epub_saved))
                            eu.kanade.tachiyomi.extension.novel.epub.NovelEpubExporter.shareEpub(context, epubFile)
                        }.onFailure { err ->
                            context.toast(err.message ?: context.stringResource(MR.strings.novel_epub_export_error))
                        }
                    }
                }
            } else {
                null
            },
            onMultiBookmarkClicked = viewModel::bookmarkChapters,
            onMultiMarkAsReadClicked = viewModel::markChaptersRead,
            onMarkPreviousAsReadClicked = viewModel::markPreviousChapterRead,
            onMultiDeleteClicked = viewModel::showDeleteChapterDialog,
            onMultiDeleteTranslationsClicked = viewModel::showDeleteTranslationsDialog,
            onSelectTranslated = viewModel::selectTranslatedChapters,
            onChapterSwipe = viewModel::chapterSwipe,
            onChapterSelected = viewModel::toggleSelection,
            onAllChapterSelected = viewModel::toggleAllSelection,
            onInvertSelection = viewModel::invertSelection,
                    )
                }
                val uiPrefs = remember { Injekt.get<eu.kanade.domain.ui.UiPreferences>() }
                val currentLayoutStyle by uiPrefs.layoutStyle.collectAsState()
                val wrappedDetailContent = @Composable {
                    androidx.compose.runtime.CompositionLocalProvider(
                        eu.kanade.presentation.layout.LocalAppLayoutStyle provides currentLayoutStyle,
                    ) {
                        detailContent()
                    }
                }
                if (isDetailBackdropActive) {
                    NoxAppBackground(
                        modifier = Modifier.fillMaxSize(),
                        animationsOverride = if (navigator.lastItem != this) false else null,
                    ) {
                        wrappedDetailContent()
                    }
                } else {
                    wrappedDetailContent()
                }
            }

        var showScanlatorsDialog by remember { mutableStateOf(false) }

        val onDismissRequest = { viewModel.dismissDialog() }
        when (val dialog = successState.dialog) {
            null -> {}
            MangaViewModel.Dialog.RemoveFromLibrary -> {
                RemoveMangaDialog(
                    onDismissRequest = onDismissRequest,
                    onConfirm = {
                        if (successState.manga.favorite) viewModel.toggleFavorite()
                    },
                    mangaToRemove = successState.manga,
                    onConfirmGroup = viewModel::removeAllMergeSourcesFromLibrary.takeIf {
                        successState.isMerged && successState.selectedMergeSource == null
                    },
                )
            }
            is MangaViewModel.Dialog.ChangeCategory -> {
                ChangeCategoryDialog(
                    initialSelection = dialog.initialSelection,
                    onDismissRequest = onDismissRequest,
                    onEditCategories = { navigator.push(CategoryScreen()) },
                    onConfirm = { include, _ ->
                        viewModel.moveMangaToCategoriesAndAddToLibrary(dialog.manga, include)
                    },
                )
            }
            is MangaViewModel.Dialog.DeleteChapters -> {
                DeleteChaptersDialog(
                    onDismissRequest = onDismissRequest,
                    onConfirm = {
                        viewModel.toggleAllSelection(false)
                        viewModel.deleteChapters(dialog.chapters)
                    },
                    isAnime = isAnime,
                )
            }
            is MangaViewModel.Dialog.DeleteTranslations -> {
                val mb = String.format(java.util.Locale.US, "%.2f", dialog.estimatedBytes / (1024.0 * 1024.0))
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = onDismissRequest,
                    title = { androidx.compose.material3.Text("Excluir traduções?") },
                    text = {
                        androidx.compose.material3.Text(
                            "As traduções de ${dialog.chapters.size} capítulo(s) serão removidas (~$mb MB liberados). Os capítulos originais baixados serão mantidos.",
                        )
                    },
                    confirmButton = {
                        androidx.compose.material3.TextButton(
                            onClick = {
                                val target = dialog.chapters
                                viewModel.toggleAllSelection(false)
                                onDismissRequest()
                                viewModel.deleteTranslationsBatch(target) { msg ->
                                    context.toast(msg)
                                }
                            },
                        ) {
                            androidx.compose.material3.Text("Excluir traduções")
                        }
                    },
                    dismissButton = {
                        androidx.compose.material3.TextButton(onClick = onDismissRequest) {
                            androidx.compose.material3.Text("Cancelar")
                        }
                    },
                )
            }

            is MangaViewModel.Dialog.DuplicateManga -> {
                DuplicateMangaDialog(
                    duplicates = dialog.duplicates,
                    onDismissRequest = onDismissRequest,
                    onConfirm = { viewModel.toggleFavorite(onRemoved = {}, checkDuplicate = false) },
                    onOpenManga = { navigator.push(MangaScreen(it.id)) },
                    onMigrate = { viewModel.showMigrateDialog(it) },
                )
            }

            is MangaViewModel.Dialog.Migrate -> {
                MigrateMangaDialog(
                    current = dialog.current,
                    target = dialog.target,
                    // Initiated from the context of [dialog.target] so we show [dialog.current].
                    onClickTitle = { navigator.push(MangaScreen(dialog.current.id)) },
                    onDismissRequest = onDismissRequest,
                )
            }
            MangaViewModel.Dialog.ManageSources -> {
                ManageMergeSourcesDialog(
                    sources = successState.mergeSources,
                    isOverridden = successState.isMergeRankingOverridden,
                    onDismissRequest = onDismissRequest,
                    onReorder = viewModel::reorderMergeSources,
                    onResetOrder = viewModel::resetMergeSourceOrder,
                    onSplit = viewModel::splitMergeSources,
                    onRemoveFromLibrary = viewModel::removeMergeSourcesFromLibrary,
                    onRemoveAll = viewModel::removeAllMergeSourcesFromLibrary,
                )
            }
            MangaViewModel.Dialog.SettingsSheet -> ChapterSettingsDialog(
                onDismissRequest = onDismissRequest,
                manga = successState.manga,
                onDownloadFilterChanged = viewModel::setDownloadedFilter,
                onUnreadFilterChanged = viewModel::setUnreadFilter,
                onBookmarkedFilterChanged = viewModel::setBookmarkedFilter,
                onSortModeChanged = viewModel::setSorting,
                onDisplayModeChanged = viewModel::setDisplayMode,
                onSetAsDefault = viewModel::setCurrentSettingsAsDefault,
                onResetToDefault = viewModel::resetToDefaultSettings,
                scanlatorFilterActive = successState.scanlatorFilterActive,
                onScanlatorFilterClicked = { showScanlatorsDialog = true },
                translationFilter = successState.translationFilter,
                onTranslationFilterChanged = viewModel::setTranslationFilter.takeIf {
                    !isAnime && !isNovel && !successState.manga.isLocal()
                },
            )
            MangaViewModel.Dialog.TrackSheet -> {
                NavigatorAdaptiveSheet(
                    screen = TrackInfoDialogHomeScreen(
                        mangaId = successState.manga.id,
                        mangaTitle = successState.manga.title,
                        sourceId = successState.source.id,
                        mediaType = when {
                            isAnime -> ContentType.ANIME
                            isNovel -> ContentType.NOVEL
                            else -> ContentType.MANGA
                        },
                    ),
                    enableSwipeDismiss = { it.lastItem is TrackInfoDialogHomeScreen },
                    onDismissRequest = onDismissRequest,
                )
            }
            MangaViewModel.Dialog.FullCover -> {
                val sm = viewModel<MangaCoverViewModel>(
                    factory = MangaCoverViewModel.Factory,
                    extras = CreationExtras {
                        set(MangaCoverViewModel.MANGA_ID_KEY, successState.manga.id)
                    },
                )
                val manga by sm.state.collectAsState()
                if (manga != null) {
                    val getContent = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) {
                        if (it == null) return@rememberLauncherForActivityResult
                        sm.editCover(context, it)
                    }
                    MangaCoverDialog(
                        manga = manga!!,
                        snackbarHostState = sm.snackbarHostState,
                        isCustomCover = remember(manga) { manga!!.hasCustomCover() },
                        onShareClick = { sm.shareCover(context) },
                        onSaveClick = { sm.saveCover(context) },
                        onEditClick = {
                            when (it) {
                                EditCoverAction.EDIT -> getContent.launch("image/*")
                                EditCoverAction.DELETE -> sm.deleteCustomCover(context)
                            }
                        },
                        onDismissRequest = onDismissRequest,
                    )
                } else {
                    LoadingScreen(Modifier.systemBarsPadding())
                }
            }
            is MangaViewModel.Dialog.SetFetchInterval -> {
                SetIntervalDialog(
                    interval = dialog.manga.fetchInterval,
                    nextUpdate = dialog.manga.expectedNextUpdate,
                    onDismissRequest = onDismissRequest,
                    onValueChanged = { interval: Int -> viewModel.setFetchInterval(dialog.manga, interval) }
                        .takeIf { viewModel.isUpdateIntervalEnabled },
                )
            }
            is MangaViewModel.Dialog.ShowQualities -> {
                val safeDismiss = {
                    eu.kanade.presentation.manga.EpisodeOptionsDialogScreen.onDismissDialog = null
                    onDismissRequest()
                }
                eu.kanade.presentation.manga.EpisodeOptionsDialogScreen.onDismissDialog = safeDismiss
                androidx.compose.runtime.DisposableEffect(dialog.episode.id) {
                    onDispose {
                        eu.kanade.presentation.manga.EpisodeOptionsDialogScreen.onDismissDialog = null
                    }
                }
                val useExternalDownloader = remember {
                    uy.kohesive.injekt.Injekt.get<tachiyomi.domain.download.service.DownloadPreferences>().useExternalDownloader.get()
                }
                NavigatorAdaptiveSheet(
                    screen = eu.kanade.presentation.manga.EpisodeOptionsDialogScreen(
                        useExternalDownloader = useExternalDownloader,
                        episodeTitle = dialog.episode.name,
                        episodeId = dialog.episode.id,
                        animeId = dialog.anime.id,
                        sourceId = dialog.source.id,
                    ),
                    onDismissRequest = safeDismiss,
                )
            }
        }

        if (showScanlatorsDialog) {
            ScanlatorFilterDialog(
                availableScanlators = successState.availableScanlators,
                excludedScanlators = successState.excludedScanlators,
                onDismissRequest = { showScanlatorsDialog = false },
                onConfirm = viewModel::setExcludedScanlators,
            )
        }
        }
    }

    private fun continueReading(context: Context, unreadChapter: Chapter?, source: Source?, isAnime: Boolean = false) {
        if (unreadChapter != null) openChapter(context, unreadChapter, source, isAnime)
    }

    private fun openChapter(context: Context, chapter: Chapter, source: Source?, isAnime: Boolean = false) {
        context.startActivity(
            eu.kanade.tachiyomi.ui.reader.ChapterReaderRouter.newReaderIntent(
                context = context,
                manga = null,
                chapter = chapter,
                source = source,
                isAnimeOverride = isAnime,
            ),
        )
    }

    private fun getMangaUrl(manga_: Manga?, source_: Source?): String? {
        val manga = manga_ ?: return null
        return when (val source = source_) {
            is HttpSource -> {
                try {
                    source.getMangaUrl(manga.toSManga())
                } catch (e: Exception) {
                    null
                }
            }
            is eu.kanade.tachiyomi.animesource.online.AnimeHttpSource -> {
                val sAnime = (manga.toSManga() as? eu.kanade.tachiyomi.animesource.model.SAnime)
                    ?: eu.kanade.tachiyomi.animesource.model.SAnime.create().apply {
                        url = manga.url
                        title = manga.title
                    }
                runCatching { source.getAnimeUrl(sAnime) }.getOrNull()
                    ?: if (manga.url.startsWith("http://") || manga.url.startsWith("https://")) manga.url else "${source.baseUrl}/${manga.url.removePrefix("/")}"
            }
            is eu.kanade.tachiyomi.novelsource.online.NovelHttpSource -> {
                if (manga.url.startsWith("http://") || manga.url.startsWith("https://")) manga.url else "${source.baseUrl}/${manga.url.removePrefix("/")}"
            }
            else -> null
        }
    }

    private fun openMangaInWebView(navigator: Navigator, manga_: Manga?, source_: Source?) {
        getMangaUrl(manga_, source_)?.let { url ->
            navigator.push(
                WebViewScreen(
                    url = url,
                    initialTitle = manga_?.title,
                    sourceId = source_?.id,
                ),
            )
        }
    }

    private fun shareManga(context: Context, manga_: Manga?, source_: Source?) {
        try {
            getMangaUrl(manga_, source_)?.let { url ->
                val intent = url.toUri().toShareIntent(context, type = "text/plain")
                context.startActivity(intent)
            }
        } catch (e: Exception) {
            context.toast(e.message)
        }
    }

    /**
     * Perform a search using the provided query.
     *
     * @param query the search query to the parent controller
     */
    private suspend fun performSearch(navigator: Navigator, query: String, global: Boolean, isAnime: Boolean, isNovel: Boolean) {
        if (global) {
            when {
                isAnime -> navigator.push(GlobalAnimeSearchScreen(query))
                isNovel -> navigator.push(GlobalNovelSearchScreen(query))
                else -> navigator.push(GlobalSearchScreen(query))
            }
            return
        }

        if (navigator.size < 2) {
            return
        }

        when (val previousController = navigator.items[navigator.size - 2]) {
            is HomeScreen -> {
                navigator.pop()
                previousController.search(query)
            }

            is BrowseSourceScreen -> {
                navigator.pop()
                previousController.search(query)
            }
        }
    }

    /**
     * Performs a genre search using the provided genre name.
     *
     * @param genreName the search genre to the parent controller
     */
    private suspend fun performGenreSearch(navigator: Navigator, genreName: String, source: Source, isAnime: Boolean, isNovel: Boolean) {
        if (navigator.size >= 2) {
            val previousController = navigator.items[navigator.size - 2]
            if (previousController is BrowseSourceScreen && (
                    source is HttpSource ||
                        source is eu.kanade.tachiyomi.animesource.online.AnimeHttpSource ||
                        source is eu.kanade.tachiyomi.novelsource.online.NovelHttpSource
                    )
            ) {
                navigator.pop()
                previousController.searchGenre(genreName)
                return
            }
            if (previousController is HomeScreen || previousController is BrowseSourceScreen) {
                performSearch(navigator, genreName, global = false, isAnime, isNovel)
                return
            }
        }
        performSearch(navigator, genreName, global = true, isAnime, isNovel)
    }

    /**
     * Copy Manga URL to Clipboard
     */
    private fun copyMangaUrl(context: Context, manga_: Manga?, source_: Source?) {
        val url = getMangaUrl(manga_, source_) ?: return
        context.copyToClipboard(url, url)
    }
}
