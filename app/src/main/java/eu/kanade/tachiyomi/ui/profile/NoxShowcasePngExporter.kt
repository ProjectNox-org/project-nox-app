package eu.kanade.tachiyomi.ui.profile

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import eu.kanade.domain.gamification.GamificationState
import eu.kanade.domain.gamification.NoxGamificationManager
import eu.kanade.domain.gamification.ShowcaseProfile
import eu.kanade.tachiyomi.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.gamification_level
import tachiyomi.i18n.gamification_xp_progress
import tachiyomi.i18n.showcase_default_bio
import tachiyomi.i18n.showcase_default_name
import tachiyomi.i18n.showcase_stat_achievements
import tachiyomi.i18n.showcase_stat_chapters
import tachiyomi.i18n.showcase_stat_completed
import tachiyomi.i18n.showcase_stat_episodes
import tachiyomi.i18n.showcase_stat_library
import tachiyomi.i18n.showcase_stat_novels
import java.io.File

object NoxShowcasePngExporter {

    private const val WIDTH = 1080
    private const val HEIGHT = 1440

    suspend fun renderBitmap(
        context: Context,
        profile: ShowcaseProfile,
        state: GamificationState,
        gamificationEnabled: Boolean,
    ): Bitmap = withContext(Dispatchers.IO) {
        val bitmap = createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        // Background obsidian gradient
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                0f,
                WIDTH.toFloat(),
                HEIGHT.toFloat(),
                intArrayOf(0xFF090611.toInt(), 0xFF140B24.toInt(), 0xFF090611.toInt()),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), bgPaint)

        // Banner
        val bannerRect = RectF(0f, 0f, WIDTH.toFloat(), 360f)
        val bannerBmp = profile.bannerPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() }?.let {
            runCatching { BitmapFactory.decodeFile(it.absolutePath) }.getOrNull()
        }
        if (bannerBmp != null) {
            canvas.drawBitmap(bannerBmp, null, bannerRect, Paint(Paint.FILTER_BITMAP_FLAG))
            bannerBmp.recycle()
            canvas.drawRect(bannerRect, Paint().apply { color = 0x55090611.toInt() })
        } else {
            val bPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f,
                    0f,
                    WIDTH.toFloat(),
                    360f,
                    intArrayOf(0xFF3B1A78.toInt(), 0xFF1E1038.toInt(), 0xFF090611.toInt()),
                    null,
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(bannerRect, bPaint)
        }

        // Avatar
        var curY = 270f
        if (profile.showAvatar) {
            val cx = WIDTH / 2f
            val cy = 350f
            val radius = 92f
            val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFFBBF24.toInt()
                style = Paint.Style.STROKE
                strokeWidth = 6f
            }
            val avatarBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1F1633.toInt() }
            canvas.drawCircle(cx, cy, radius, avatarBg)

            val avatarBmp = profile.avatarPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() }?.let {
                runCatching { BitmapFactory.decodeFile(it.absolutePath) }.getOrNull()
            }
            if (avatarBmp != null) {
                canvas.save()
                val clipPath = Path().apply { addCircle(cx, cy, radius - 3f, Path.Direction.CW) }
                canvas.clipPath(clipPath)
                val dst = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
                canvas.drawBitmap(
                    avatarBmp,
                    Rect(0, 0, avatarBmp.width, avatarBmp.height),
                    dst,
                    Paint(Paint.FILTER_BITMAP_FLAG),
                )
                canvas.restore()
                avatarBmp.recycle()
            } else {
                val initPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xFFE9D5FF.toInt()
                    textSize = 64f
                    textAlign = Paint.Align.CENTER
                    typeface = Typeface.DEFAULT_BOLD
                }
                val initial = profile.displayName.ifBlank { "N" }.take(1).uppercase()
                canvas.drawText(initial, cx, cy + 22f, initPaint)
            }
            canvas.drawCircle(cx, cy, radius, ringPaint)
            curY = 490f
        } else {
            curY = 410f
        }

        // Display name & bio
        if (profile.showName) {
            val name = profile.displayName.ifBlank { context.stringResource(MR.strings.showcase_default_name) }
            val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFF8FAFC.toInt()
                textSize = 48f
                textAlign = Paint.Align.CENTER
                typeface = Typeface.DEFAULT_BOLD
            }
            canvas.drawText(name.take(32), WIDTH / 2f, curY, namePaint)
            curY += 46f
        }

        if (profile.showBio) {
            val bio = profile.bio.ifBlank { context.stringResource(MR.strings.showcase_default_bio) }
            val bioPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFCBD5E1.toInt()
                textSize = 28f
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(bio.take(64), WIDTH / 2f, curY, bioPaint)
            curY += 58f
        } else {
            curY += 20f
        }

        // Level & XP card
        if (gamificationEnabled && profile.showLevelXp) {
            val cardRect = RectF(72f, curY, WIDTH - 72f, curY + 148f)
            val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF171026.toInt() }
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF7C3AED.toInt()
                style = Paint.Style.STROKE
                strokeWidth = 2f
            }
            canvas.drawRoundRect(cardRect, 24f, 24f, cardPaint)
            canvas.drawRoundRect(cardRect, 24f, 24f, borderPaint)

            val lvlText = "${context.stringResource(
                MR.strings.gamification_level,
                state.level,
            )} • ${context.stringResource(state.levelNameRes)}"
            val xpText = context.stringResource(
                MR.strings.gamification_xp_progress,
                state.currentLevelXp,
                state.xpToNextLevel,
            )

            canvas.drawText(
                lvlText,
                104f,
                curY + 54f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xFFFBBF24.toInt()
                    textSize = 32f
                    typeface = Typeface.DEFAULT_BOLD
                },
            )
            canvas.drawText(
                xpText,
                WIDTH - 104f,
                curY + 54f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xFFE2D9F5.toInt()
                    textSize = 26f
                    textAlign = Paint.Align.RIGHT
                },
            )

            val barBg = RectF(104f, curY + 84f, WIDTH - 104f, curY + 108f)
            canvas.drawRoundRect(barBg, 12f, 12f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2D1F4B.toInt() })
            val frac = (state.currentLevelXp.toFloat() / state.xpToNextLevel.coerceAtLeast(1)).coerceIn(0f, 1f)
            val barFill = RectF(104f, curY + 84f, 104f + (WIDTH - 208f) * frac, curY + 108f)
            canvas.drawRoundRect(barFill, 12f, 12f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF9333EA.toInt() })
            curY += 184f
        }

        // Stats grid
        if (profile.showStats) {
            val stats = listOf(
                context.stringResource(MR.strings.showcase_stat_library) to state.libraryCount.toString(),
                context.stringResource(MR.strings.showcase_stat_completed) to
                    (state.mangaCompleted + state.animeCompleted + state.novelCompleted).toString(),
                context.stringResource(MR.strings.showcase_stat_chapters) to state.chaptersRead.toString(),
                context.stringResource(MR.strings.showcase_stat_episodes) to state.episodesWatched.toString(),
                context.stringResource(MR.strings.showcase_stat_novels) to state.novelChaptersRead.toString(),
                context.stringResource(MR.strings.showcase_stat_achievements) to
                    "${state.unlockedAt.size}/${NoxGamificationManager.ACHIEVEMENTS.size}",
            )
            val colW = (WIDTH - 168f) / 2f
            val rowH = 112f
            val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF151022.toInt() }
            val valPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFF8FAFC.toInt()
                textSize = 38f
                typeface = Typeface.DEFAULT_BOLD
            }
            val lblPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFA78BFA.toInt()
                textSize = 24f
            }
            stats.forEachIndexed { idx, (label, value) ->
                val col = idx % 2
                val row = idx / 2
                val x = 72f + col * (colW + 24f)
                val y = curY + row * (rowH + 18f)
                val rect = RectF(x, y, x + colW, y + rowH)
                val cx = rect.centerX()
                canvas.drawRoundRect(rect, 20f, 20f, cardPaint)
                canvas.drawText(
                    value,
                    cx,
                    y + 52f,
                    Paint(valPaint).apply { textAlign = Paint.Align.CENTER },
                )
                canvas.drawText(
                    label,
                    cx,
                    y + 88f,
                    Paint(lblPaint).apply { textAlign = Paint.Align.CENTER },
                )
            }
            curY += 3 * (rowH + 18f) + 20f
        }

        // Unlocked achievements summary
        if (gamificationEnabled && profile.showAchievements) {
            val unlockedDefs = NoxGamificationManager.ACHIEVEMENTS.filter {
                state.unlockedAt.containsKey(it.id)
            }.take(4)
            if (unlockedDefs.isNotEmpty()) {
                val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF21163A.toInt() }
                val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xFFFDE68A.toInt()
                    textSize = 25f
                }
                unlockedDefs.forEachIndexed { idx, def ->
                    val y = curY + idx * 54f
                    if (y + 44f < HEIGHT - 80f) {
                        canvas.drawRoundRect(RectF(72f, y, WIDTH - 72f, y + 44f), 14f, 14f, chipPaint)
                        canvas.drawText("★ ${context.stringResource(def.titleRes)}", 96f, y + 30f, textPaint)
                    }
                }
            }
        }

        // Footer
        canvas.drawText(
            "Project Nox • Showcase",
            WIDTH / 2f,
            HEIGHT - 36f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF94A3B8.toInt()
                textSize = 24f
                textAlign = Paint.Align.CENTER
            },
        )
        bitmap
    }

    suspend fun saveToGallery(context: Context, bitmap: Bitmap): Uri? = withContext(Dispatchers.IO) {
        val filename = "Nox_Showcase_${System.currentTimeMillis()}.png"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Nox")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri =
                context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return@withContext null
            val ok = runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
                true
            }.getOrDefault(false)
            if (!ok) {
                runCatching { context.contentResolver.delete(uri, null, null) }
                null
            } else {
                uri
            }
        } else {
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Nox").apply { mkdirs() }
            val file = File(dir, filename)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            Uri.fromFile(file)
        }
    }

    suspend fun prepareShareUri(context: Context, bitmap: Bitmap): Uri = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "showcase").apply { mkdirs() }
        val file = File(dir, "nox_showcase_share.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.provider", file)
    }
}
