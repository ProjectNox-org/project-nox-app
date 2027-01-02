package eu.kanade.presentation.manga.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Scale
import eu.kanade.presentation.util.rememberResourceBitmapPainter
import eu.kanade.tachiyomi.R

enum class MangaCover(val ratio: Float) {
    Square(1f / 1f),
    Book(2f / 3f),
    Panorama(16f / 9f),
    ;

    @Composable
    operator fun invoke(
        data: Any?,
        modifier: Modifier = Modifier,
        contentDescription: String = "",
        shape: Shape = CoverDefaultShape,
        onClick: (() -> Unit)? = null,
        onLongClick: (() -> Unit)? = null,
    ) {
        val context = LocalContext.current
        val isPanorama = this == Panorama
        val isBook = this == Book
        var srcAspect by remember(data) { mutableStateOf<Float?>(null) }
        var isLoading by remember(data) { mutableStateOf(false) }
        val shimmerProgress = if (isLoading) {
            val inf = rememberInfiniteTransition(label = "coverShimmer")
            inf.animateFloat(
                initialValue = -1f,
                targetValue = 2f,
                animationSpec = infiniteRepeatable(
                    animation = tween(1200, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "coverShimmerPos",
            ).value
        } else {
            -1f
        }
        val shimmerBase = MaterialTheme.colorScheme.surfaceContainerHighest
        val shimmerHighlight = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
        val model = when {
            isPanorama && data !is ImageRequest -> remember(data, context) {
                ImageRequest.Builder(context)
                    .data(data)
                    .scale(Scale.FIT)
                    .crossfade(false)
                    .build()
            }
            isBook && data !is ImageRequest -> remember(data, context) {
                ImageRequest.Builder(context)
                    .data(data)
                    .crossfade(false)
                    .build()
            }
            else -> data
        }
        val baseModifier = modifier
            .aspectRatio(ratio)
            .clip(shape)
            .then(
                if (isLoading) {
                    Modifier.drawWithContent {
                        drawContent()
                        val w = size.width
                        val brush = Brush.linearGradient(
                            colors = listOf(shimmerBase.copy(alpha = 0.25f), shimmerHighlight, shimmerBase.copy(alpha = 0.25f)),
                            start = Offset(w * shimmerProgress, 0f),
                            end = Offset(w * (shimmerProgress + 0.65f), size.height),
                        )
                        drawRect(brush)
                    }
                } else {
                    Modifier
                },
            )
            .then(
                if (isPanorama) {
                    Modifier.drawWithContent {
                        val aspect = srcAspect
                        if (aspect != null && aspect > 0f && size.width > 0f && size.height > 0f) {
                            val dstAspect = size.width / size.height
                            val sx = if (aspect < dstAspect) dstAspect / aspect else 1f
                            val sy = if (aspect > dstAspect) aspect / dstAspect else 1f
                            scale(scaleX = sx, scaleY = sy, pivot = center) {
                                this@drawWithContent.drawContent()
                            }
                        } else {
                            drawContent()
                        }
                    }
                } else {
                    Modifier
                },
            )
            .then(
                if (onClick != null || onLongClick != null) {
                    Modifier.combinedClickable(
                        role = Role.Button,
                        onClick = { onClick?.invoke() },
                        onLongClick = onLongClick,
                    )
                } else {
                    Modifier
                },
            )
        AsyncImage(
            model = model,
            placeholder = CoverPlaceholderPainter,
            error = rememberResourceBitmapPainter(id = R.drawable.cover_error),
            contentDescription = contentDescription,
            onLoading = { isLoading = true },
            onError = { isLoading = false },
            onSuccess = { state ->
                isLoading = false
                if (isPanorama) {
                    val w = state.result.image.width
                    val h = state.result.image.height
                    if (w > 0 && h > 0) {
                        srcAspect = w.toFloat() / h.toFloat()
                    }
                }
            },
            modifier = baseModifier,
            contentScale = if (isPanorama) ContentScale.Fit else ContentScale.Crop,
        )
    }
}

private val CoverDefaultShape = RoundedCornerShape(12.dp)
private val CoverPlaceholderColor = Color(0x1F888888)
private val CoverPlaceholderPainter = ColorPainter(CoverPlaceholderColor)
