package eu.kanade.translation.recognizer

import android.net.Uri
import eu.kanade.translation.detection.DbnetAssociationMetadata
import eu.kanade.translation.detection.DbnetCleanupMask
import eu.kanade.translation.model.ServerPatch
import java.io.InputStream

data class OcrPoint(
    val x: Float,
    val y: Float,
)

data class OcrTextFragment(
    val text: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val symbolWidth: Float,
    val symbolHeight: Float,
    val angle: Float,
)

data class OcrTextBlock(
    val text: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val symbolWidth: Float,
    val symbolHeight: Float,
    val angle: Float,
    val confidence: Float? = null,
    val dbnetCleanupMask: DbnetCleanupMask? = null,
    val textColor: Int? = null,
    val outlineColor: Int? = null,
    val balloonIndex: Int? = null,
    val panel: Int? = null,
    val readingOrder: Int? = null,
    val soundEffect: Boolean = false,
    val fontStyle: String? = null,
    val gradientTop: Int? = null,
    val gradientBottom: Int? = null,
    val outlineWidth: Float? = null,
    val caption: Boolean = false,
    val sourceEngine: String? = null,
    val fragments: List<OcrTextFragment> = emptyList(),
)

data class OcrPage(
    val width: Int,
    val height: Int,
    val blocks: List<OcrTextBlock>,
    val metrics: OcrPerformanceMetrics? = null,
    val dbnetAssociation: DbnetAssociationMetadata? = null,
    val balloons: List<OcrBalloon> = emptyList(),
    val patches: List<ServerPatch> = emptyList(),
    val layout: String? = null,
    val refineId: String? = null,
    val panels: List<List<Float>> = emptyList(),
    val textCorrections: Map<String, String> = emptyMap(),
)

data class OcrBalloon(
    val polygon: List<OcrPoint>,
    val confidence: Float,
    val backgroundColor: Int? = null,
    val textColor: Int? = null,
    val kind: String? = null,
)

data class OcrPerformanceMetrics(
    val initializationTimeMs: Long,
    val ocrTimeMs: Long,
    val totalTimeMs: Long,
    val detectionTimeMs: Long? = null,
    val recognitionTimeMs: Long? = null,
    val engineTag: String? = null,
)

class OcrImage(
    val uri: Uri,
    val openInputStream: () -> InputStream,
)
