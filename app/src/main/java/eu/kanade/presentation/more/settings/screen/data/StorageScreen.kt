package eu.kanade.presentation.more.settings.screen.data

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.hippo.unifile.UniFile
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.theme.background.NoxAppBackground
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.core.common.i18n.stringResource as ctxStringResource
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_clear
import tachiyomi.i18n.storage_bucket_autobackups_desc
import tachiyomi.i18n.storage_bucket_autobackups_title
import tachiyomi.i18n.storage_bucket_chapter_cache_desc
import tachiyomi.i18n.storage_bucket_chapter_cache_title
import tachiyomi.i18n.storage_bucket_cover_cache_desc
import tachiyomi.i18n.storage_bucket_cover_cache_title
import tachiyomi.i18n.storage_bucket_dl_anime_desc
import tachiyomi.i18n.storage_bucket_dl_anime_title
import tachiyomi.i18n.storage_bucket_dl_manga_desc
import tachiyomi.i18n.storage_bucket_dl_manga_title
import tachiyomi.i18n.storage_bucket_dl_novel_desc
import tachiyomi.i18n.storage_bucket_dl_novel_title
import tachiyomi.i18n.storage_bucket_ocr_cache_desc
import tachiyomi.i18n.storage_bucket_ocr_cache_title
import tachiyomi.i18n.storage_bucket_ocr_models_desc
import tachiyomi.i18n.storage_bucket_ocr_models_title
import tachiyomi.i18n.storage_bucket_tr_orphans_desc
import tachiyomi.i18n.storage_bucket_tr_orphans_title
import tachiyomi.i18n.storage_bucket_translations_desc
import tachiyomi.i18n.storage_bucket_translations_title
import tachiyomi.i18n.storage_clear_confirm_body
import tachiyomi.i18n.storage_clear_confirm_title
import tachiyomi.i18n.storage_library_safe_note
import tachiyomi.i18n.storage_overview_title
import tachiyomi.i18n.storage_scanning
import tachiyomi.i18n.storage_total_managed
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState as collectPrefAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

private data class StorageBucket(
    val id: String,
    val title: String,
    val description: String,
    val bytes: Long,
    val canClear: Boolean,
    val clearAction: suspend () -> Unit,
)

/**
 * Storage breakdown overview (inspired by Mihon PR #1974 / Kumo storage screen).
 * Keeps library works safe by default and requires explicit confirmation per bucket.
 */
object StorageScreen : Screen() {

    private fun uniFileSize(dir: UniFile?): Long {
        if (dir == null || !dir.exists()) return 0L
        if (dir.isFile) return dir.length().coerceAtLeast(0L)
        var total = 0L
        dir.listFiles()?.forEach { child ->
            total += if (child.isDirectory) uniFileSize(child) else child.length().coerceAtLeast(0L)
        }
        return total
    }

    private fun deleteUniFileContents(dir: UniFile?) {
        if (dir == null || !dir.exists() || !dir.isDirectory) return
        dir.listFiles()?.forEach { child ->
            runCatching { child.delete() }
        }
    }

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = androidx.compose.ui.platform.LocalContext.current
        val scope = rememberCoroutineScope()
        val chapterCache = remember { Injekt.get<ChapterCache>() }
        val storageManager = remember { Injekt.get<StorageManager>() }

        var reloadTick by remember { mutableIntStateOf(0) }
        var isScanning by remember { mutableStateOf(true) }
        var buckets by remember { mutableStateOf<List<StorageBucket>>(emptyList()) }
        var confirmTarget by remember { mutableStateOf<StorageBucket?>(null) }

        LaunchedEffect(reloadTick) {
            isScanning = true
            buckets = withContext(Dispatchers.IO) {
                val chapterCacheDir = File(context.cacheDir, "chapter_disk_cache")
                val chapterCacheBytes = DiskUtil.getDirectorySize(chapterCacheDir)
                val coverCacheDir = context.getExternalFilesDir("covers") ?: File(context.filesDir, "covers")
                val coverCacheBytes = DiskUtil.getDirectorySize(coverCacheDir)
                val translationsDir = storageManager.getTranslationsDirectory()
                val translationsBytes = uniFileSize(translationsDir)
                val ocrCacheDir = File(context.cacheDir, "ocr_cache")
                val ocrCacheBytes = DiskUtil.getDirectorySize(ocrCacheDir)
                val ocrModelsDir = File(context.filesDir, "ocr_models")
                val ocrModelsBytes = DiskUtil.getDirectorySize(ocrModelsDir)
                val trTmpFiles = mutableListOf<UniFile>()
                val trOrphanDirs = mutableListOf<UniFile>()
                fun scanTrExtras(dir: UniFile?) {
                    if (dir == null || !dir.exists() || !dir.isDirectory) return
                    dir.listFiles()?.forEach { child ->
                        val n = child.name.orEmpty().lowercase()
                        if (child.isFile && (n.endsWith(".tmp") || n.endsWith(".part") || child.length() == 0L)) {
                            trTmpFiles.add(child)
                        } else if (child.isDirectory) {
                            val sub = child.listFiles().orEmpty()
                            if (sub.isEmpty()) trOrphanDirs.add(child) else scanTrExtras(child)
                        }
                    }
                }
                scanTrExtras(translationsDir)
                val trTmpBytes = trTmpFiles.sumOf { it.length().coerceAtLeast(0L) }
                val backupsDir = storageManager.getAutomaticBackupsDirectory()
                val backupsBytes = uniFileSize(backupsDir)
                val mangaDlDir = storageManager.getDownloadsDirectory()
                val mangaDlBytes = uniFileSize(mangaDlDir)
                val animeDlDir = storageManager.getAnimeDownloadsDirectory()
                val animeDlBytes = uniFileSize(animeDlDir)
                val novelDlDir = storageManager.getNovelDownloadsDirectory()
                val novelDlBytes = uniFileSize(novelDlDir)

                listOf(
                    StorageBucket(
                        id = "chapter_cache",
                        title = context.ctxStringResource(MR.strings.storage_bucket_chapter_cache_title),
                        description = context.ctxStringResource(MR.strings.storage_bucket_chapter_cache_desc),
                        bytes = chapterCacheBytes,
                        canClear = chapterCacheBytes > 0L,
                        clearAction = { chapterCache.clear() },
                    ),
                    StorageBucket(
                        id = "cover_cache",
                        title = context.ctxStringResource(MR.strings.storage_bucket_cover_cache_title),
                        description = context.ctxStringResource(MR.strings.storage_bucket_cover_cache_desc),
                        bytes = coverCacheBytes,
                        canClear = coverCacheBytes > 0L,
                        clearAction = { coverCacheDir.listFiles()?.forEach { f -> if (f.name != "custom") f.deleteRecursively() } },
                    ),
                    StorageBucket(
                        id = "translations",
                        title = context.ctxStringResource(MR.strings.storage_bucket_translations_title),
                        description = context.ctxStringResource(MR.strings.storage_bucket_translations_desc),
                        bytes = translationsBytes,
                        canClear = translationsBytes > 0L,
                        clearAction = {
                            deleteUniFileContents(translationsDir)
                            eu.kanade.translation.TranslatedChapterIndex.invalidate()
                        },
                    ),
                    StorageBucket(
                        id = "ocr_cache",
                        title = context.ctxStringResource(MR.strings.storage_bucket_ocr_cache_title),
                        description = context.ctxStringResource(MR.strings.storage_bucket_ocr_cache_desc),
                        bytes = ocrCacheBytes,
                        canClear = ocrCacheBytes > 0L,
                        clearAction = { ocrCacheDir.deleteRecursively() },
                    ),
                    StorageBucket(
                        id = "ocr_models",
                        title = context.ctxStringResource(MR.strings.storage_bucket_ocr_models_title),
                        description = context.ctxStringResource(MR.strings.storage_bucket_ocr_models_desc),
                        bytes = ocrModelsBytes,
                        canClear = ocrModelsBytes > 0L,
                        clearAction = { ocrModelsDir.deleteRecursively() },
                    ),
                    StorageBucket(
                        id = "translation_temp_orphans",
                        title = context.ctxStringResource(MR.strings.storage_bucket_tr_orphans_title, trTmpFiles.size, trOrphanDirs.size),
                        description = context.ctxStringResource(MR.strings.storage_bucket_tr_orphans_desc),
                        bytes = trTmpBytes,
                        canClear = trTmpFiles.isNotEmpty() || trOrphanDirs.isNotEmpty(),
                        clearAction = {
                            trTmpFiles.forEach { runCatching { it.delete() } }
                            trOrphanDirs.forEach { runCatching { it.delete() } }
                            eu.kanade.translation.TranslatedChapterIndex.invalidate()
                        },
                    ),
                    StorageBucket(
                        id = "autobackups",
                        title = context.ctxStringResource(MR.strings.storage_bucket_autobackups_title),
                        description = context.ctxStringResource(MR.strings.storage_bucket_autobackups_desc),
                        bytes = backupsBytes,
                        canClear = backupsBytes > 0L,
                        clearAction = { deleteUniFileContents(backupsDir) },
                    ),
                    StorageBucket(
                        id = "downloads_manga",
                        title = context.ctxStringResource(MR.strings.storage_bucket_dl_manga_title),
                        description = context.ctxStringResource(MR.strings.storage_bucket_dl_manga_desc),
                        bytes = mangaDlBytes,
                        canClear = mangaDlBytes > 0L,
                        clearAction = { deleteUniFileContents(mangaDlDir) },
                    ),
                    StorageBucket(
                        id = "downloads_anime",
                        title = context.ctxStringResource(MR.strings.storage_bucket_dl_anime_title),
                        description = context.ctxStringResource(MR.strings.storage_bucket_dl_anime_desc),
                        bytes = animeDlBytes,
                        canClear = animeDlBytes > 0L,
                        clearAction = { deleteUniFileContents(animeDlDir) },
                    ),
                    StorageBucket(
                        id = "downloads_novel",
                        title = context.ctxStringResource(MR.strings.storage_bucket_dl_novel_title),
                        description = context.ctxStringResource(MR.strings.storage_bucket_dl_novel_desc),
                        bytes = novelDlBytes,
                        canClear = novelDlBytes > 0L,
                        clearAction = { deleteUniFileContents(novelDlDir) },
                    ),
                )
            }
            isScanning = false
        }

        val totalBytes = remember(buckets) {
            buckets.filterNot { it.id == "translation_temp_orphans" }.sumOf { it.bytes }
        }

        val parentBgActive = LocalNoxBackgroundActive.current
        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        val bgStyle by uiPreferences.appBackgroundStyle.collectPrefAsState()
        val bgActive = parentBgActive || bgStyle != AppBackgroundStyle.NONE
        val scaffoldContent: @Composable () -> Unit = {
        Scaffold(
            containerColor = if (bgActive) Color.Transparent else MaterialTheme.colorScheme.background,
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(MR.strings.storage_overview_title),
                    navigateUp = navigator::pop,
                    scrollBehavior = scrollBehavior,
                    backgroundColor = if (bgActive) Color.Transparent else null,
                )
            },
        ) { paddingValues ->
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    top = paddingValues.calculateTopPadding() + 12.dp,
                    bottom = paddingValues.calculateBottomPadding() + 24.dp,
                    start = 16.dp,
                    end = 16.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "storage_summary") {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            StorageInfo()
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = if (isScanning) {
                                    stringResource(MR.strings.storage_scanning)
                                } else {
                                    stringResource(
                                        MR.strings.storage_total_managed,
                                        Formatter.formatFileSize(context, totalBytes),
                                    )
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = stringResource(MR.strings.storage_library_safe_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (isScanning) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                }

                items(buckets, key = { it.id }) { bucket ->
                    val share = if (totalBytes > 0L) (bucket.bytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = bucket.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 8.dp),
                                )
                                Text(
                                    text = Formatter.formatFileSize(context, bucket.bytes),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            LinearProgressIndicator(
                                progress = { share },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = bucket.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (bucket.canClear) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    TextButton(
                                        onClick = { confirmTarget = bucket },
                                        colors = ButtonDefaults.textButtonColors(
                                            contentColor = MaterialTheme.colorScheme.error,
                                        ),
                                    ) {
                                        Text(stringResource(MR.strings.action_clear))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        confirmTarget?.let { bucket ->
            AlertDialog(
                onDismissRequest = { confirmTarget = null },
                title = { Text(stringResource(MR.strings.storage_clear_confirm_title, bucket.title)) },
                text = {
                    Text(
                        stringResource(
                            MR.strings.storage_clear_confirm_body,
                            Formatter.formatFileSize(context, bucket.bytes),
                        ),
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val target = bucket
                            confirmTarget = null
                            scope.launch {
                                runCatching {
                                    withContext(Dispatchers.IO) { target.clearAction() }
                                }.onSuccess {
                                    context.toast("${target.title} ✓")
                                }.onFailure {
                                    context.toast("${target.title} ✕")
                                }
                                reloadTick++
                            }
                        },
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text(stringResource(MR.strings.action_clear))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmTarget = null }) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }
        }

        if (parentBgActive) {
            scaffoldContent()
        } else {
            CompositionLocalProvider(LocalNoxBackgroundActive provides bgActive) {
                NoxAppBackground(
                    modifier = Modifier.fillMaxSize(),
                    animationsOverride = if (navigator.lastItem != this) false else null,
                ) {
                    scaffoldContent()
                }
            }
        }
    }
}
