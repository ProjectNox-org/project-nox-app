package eu.kanade.tachiyomi.ui.reader

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.util.LruCache
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.theme.TachiyomiTheme
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.reader.loader.PdfDocumentSession
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.core.common.Constants
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_bar_up_description
import tachiyomi.i18n.doc_action_add_library
import tachiyomi.i18n.pdf_render_error
import tachiyomi.presentation.core.i18n.stringResource
import kotlin.math.roundToInt
import tachiyomi.core.common.i18n.stringResource as ctxStringResource

/**
 * Direct standalone PDF viewer for external `content://` or `file://` files opened with "Read now".
 * Renders pages lazily on demand using [PdfDocumentSession] and persists last viewed page per URI.
 */
class ExternalPdfActivity : ComponentActivity() {

    private var pdfSession: PdfDocumentSession? = null
    private val bitmapCache = LruCache<Int, Bitmap>(6)

    override fun onDestroy() {
        bitmapCache.evictAll()
        pdfSession?.close()
        pdfSession = null
        super.onDestroy()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val uriString = intent.getStringExtra(EXTRA_PDF_URI)
        val docUri = uriString?.let { runCatching { Uri.parse(it) }.getOrNull() }
        val docTitle = intent.getStringExtra(EXTRA_PDF_TITLE) ?: "Documento PDF"

        if (docUri == null) {
            toast(MR.strings.pdf_render_error)
            finish()
            return
        }

        val prefs = getSharedPreferences("pdf_external_prefs", Context.MODE_PRIVATE)
        val uriKey = "page_${uriString.hashCode()}"

        setContent {
            TachiyomiTheme {
                val scope = rememberCoroutineScope()
                var pageCount by remember { mutableStateOf<Int?>(null) }
                var errorMsg by remember { mutableStateOf<String?>(null) }
                var menuVisible by remember { mutableStateOf(true) }
                var zoomScale by remember { mutableFloatStateOf(1f) }
                var panOffset by remember { mutableStateOf(Offset.Zero) }
                var isAddingToLibrary by remember { mutableStateOf(false) }

                val listState = rememberLazyListState(
                    initialFirstVisibleItemIndex = prefs.getInt(uriKey, 0).coerceAtLeast(0),
                )

                LaunchedEffect(docUri) {
                    withContext(Dispatchers.IO) {
                        try {
                            val opened = PdfDocumentSession.open(this@ExternalPdfActivity, docUri)
                            pdfSession = opened
                            withContext(Dispatchers.Main) {
                                pageCount = opened.pageCount
                            }
                        } catch (e: Throwable) {
                            withContext(Dispatchers.Main) {
                                errorMsg = e.message ?: ctxStringResource(MR.strings.pdf_render_error)
                            }
                        }
                    }
                }

                val currentPage by remember {
                    derivedStateOf {
                        val info = listState.layoutInfo
                        val vStart = info.viewportStartOffset
                        val vEnd = info.viewportEndOffset
                        info.visibleItemsInfo.maxByOrNull { item ->
                            minOf(item.offset + item.size, vEnd) - maxOf(item.offset, vStart)
                        }?.index ?: listState.firstVisibleItemIndex
                    }
                }

                LaunchedEffect(currentPage, pageCount) {
                    if (pageCount != null && currentPage >= 0) {
                        prefs.edit().putInt(uriKey, currentPage).apply()
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFF101014)),
                ) {
                    when {
                        errorMsg != null -> {
                            Column(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = errorMsg.orEmpty(),
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.titleMedium,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }

                        pageCount == null -> {
                            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                        }

                        else -> {
                            val totalPages = pageCount ?: 0
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .pointerInput(Unit) {
                                        detectTapGestures(
                                            onTap = { menuVisible = !menuVisible },
                                            onDoubleTap = {
                                                if (zoomScale > 1.05f) {
                                                    zoomScale = 1f
                                                    panOffset = Offset.Zero
                                                } else {
                                                    zoomScale = 2.0f
                                                }
                                            },
                                        )
                                    }
                                    .pointerInput(zoomScale) {
                                        detectTransformGestures { _, pan, zoom, _ ->
                                            val nextScale = (zoomScale * zoom).coerceIn(1f, 4f)
                                            zoomScale = nextScale
                                            if (nextScale <= 1.01f) {
                                                panOffset = Offset.Zero
                                            } else {
                                                panOffset += pan
                                            }
                                        }
                                    },
                            ) {
                                LazyColumn(
                                    state = listState,
                                    userScrollEnabled = zoomScale <= 1.05f,
                                    contentPadding = PaddingValues(
                                        top = 120.dp,
                                        bottom = 96.dp,
                                        start = 8.dp,
                                        end = 8.dp,
                                    ),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            scaleX = zoomScale
                                            scaleY = zoomScale
                                            translationX = panOffset.x
                                            translationY = panOffset.y
                                        },
                                ) {
                                    items(
                                        count = totalPages,
                                        key = { idx -> idx },
                                    ) { pageIdx ->
                                        val renderedBitmap by produceState<Bitmap?>(
                                            initialValue = bitmapCache.get(pageIdx),
                                            key1 = pageIdx,
                                            key2 = totalPages,
                                        ) {
                                            val cached = bitmapCache.get(pageIdx)
                                            if (cached != null && !cached.isRecycled) {
                                                value = cached
                                            } else {
                                                val bmp = withContext(Dispatchers.IO) {
                                                    runCatching {
                                                        pdfSession?.renderBitmap(pageIdx, maxSidePx = 1900)
                                                    }.getOrNull()
                                                }
                                                if (bmp != null) {
                                                    bitmapCache.put(pageIdx, bmp)
                                                    value = bmp
                                                }
                                            }
                                        }

                                        val bmp = renderedBitmap
                                        if (bmp != null && !bmp.isRecycled) {
                                            val ratio = (bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat())
                                                .coerceIn(0.3f, 3f)
                                            Image(
                                                bitmap = bmp.asImageBitmap(),
                                                contentDescription = "Página ${pageIdx + 1}",
                                                contentScale = ContentScale.FillWidth,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .aspectRatio(ratio)
                                                    .clip(RoundedCornerShape(4.dp)),
                                            )
                                        } else {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(420.dp)
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(Color(0xFF1C1B22)),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                CircularProgressIndicator()
                                            }
                                        }
                                    }
                                }
                            }

                            AnimatedVisibility(
                                visible = menuVisible,
                                enter = fadeIn(),
                                exit = fadeOut(),
                                modifier = Modifier.align(Alignment.TopCenter),
                            ) {
                                TopAppBar(
                                    modifier = Modifier
                                        .background(Color(0xF5120A1F))
                                        .statusBarsPadding(),
                                    windowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
                                    colors = TopAppBarDefaults.topAppBarColors(
                                        containerColor = Color(0xF5120A1F),
                                        titleContentColor = Color.White,
                                        navigationIconContentColor = Color.White,
                                        actionIconContentColor = Color.White,
                                    ),
                                    navigationIcon = {
                                        IconButton(onClick = { finish() }) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                                contentDescription = stringResource(
                                                    MR.strings.action_bar_up_description,
                                                ),
                                            )
                                        }
                                    },
                                    title = {
                                        Column {
                                            Text(
                                                text = docTitle,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                style = MaterialTheme.typography.titleMedium,
                                            )
                                            Text(
                                                text = "${currentPage + 1} / $totalPages",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Color.White.copy(alpha = 0.75f),
                                            )
                                        }
                                    },
                                    actions = {
                                        IconButton(
                                            enabled = !isAddingToLibrary,
                                            onClick = {
                                                isAddingToLibrary = true
                                                scope.launch {
                                                    val inspected = LocalDocumentImporter.inspectDocument(
                                                        this@ExternalPdfActivity,
                                                        docUri,
                                                        "application/pdf",
                                                    )
                                                    val result = LocalDocumentImporter.importToLocalLibrary(
                                                        this@ExternalPdfActivity,
                                                        docUri,
                                                        inspected,
                                                    )
                                                    isAddingToLibrary = false
                                                    result.onSuccess { mangaId ->
                                                        toast("Adicionado à biblioteca local")
                                                        startActivity(
                                                            Intent(
                                                                this@ExternalPdfActivity,
                                                                MainActivity::class.java,
                                                            ).apply {
                                                                action = Constants.SHORTCUT_MANGA
                                                                putExtra(Constants.MANGA_EXTRA, mangaId)
                                                                addFlags(
                                                                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                                                        Intent.FLAG_ACTIVITY_NEW_TASK,
                                                                )
                                                            },
                                                        )
                                                        finish()
                                                    }.onFailure { err ->
                                                        toast(err.message ?: "Erro ao importar PDF")
                                                    }
                                                }
                                            },
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.LibraryAdd,
                                                contentDescription = stringResource(MR.strings.doc_action_add_library),
                                            )
                                        }
                                    },
                                )
                            }

                            if (totalPages > 1) {
                                AnimatedVisibility(
                                    visible = menuVisible,
                                    enter = fadeIn(),
                                    exit = fadeOut(),
                                    modifier = Modifier.align(Alignment.BottomCenter),
                                ) {
                                    Surface(
                                        color = Color(0xCC120A1F),
                                        shape = RoundedCornerShape(16.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .navigationBarsPadding()
                                            .padding(horizontal = 16.dp, vertical = 14.dp),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                                        ) {
                                            Text(
                                                text = "${currentPage + 1} / $totalPages",
                                                color = Color.White,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                            Spacer(modifier = Modifier.padding(horizontal = 6.dp))
                                            Slider(
                                                value = currentPage.toFloat(),
                                                onValueChange = { target ->
                                                    val idx = target.roundToInt().coerceIn(0, totalPages - 1)
                                                    scope.launch { listState.scrollToItem(idx) }
                                                },
                                                valueRange = 0f..(totalPages - 1).toFloat(),
                                                modifier = Modifier.weight(1f),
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
    }

    companion object {
        const val EXTRA_PDF_URI = "external_pdf_uri"
        const val EXTRA_PDF_TITLE = "external_pdf_title"

        fun newIntent(context: Context, uri: Uri, title: String? = null): Intent {
            return Intent(context, ExternalPdfActivity::class.java).apply {
                putExtra(EXTRA_PDF_URI, uri.toString())
                if (!title.isNullOrBlank()) {
                    putExtra(EXTRA_PDF_TITLE, title)
                }
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }
    }
}
