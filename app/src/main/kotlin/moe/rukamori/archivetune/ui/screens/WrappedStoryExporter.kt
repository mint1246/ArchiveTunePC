/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.ui.screens

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.statistics.wrapped.WrappedEngine
import moe.rukamori.archivetune.statistics.wrapped.WrappedReport
import moe.rukamori.archivetune.statistics.wrapped.WrappedSlideKind
import moe.rukamori.archivetune.statistics.wrapped.WrappedStoryTheme
import moe.rukamori.archivetune.utils.ComposeToImage
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Android 1080x1920 (9:16) Wrapped Story card renderer & sharing pipeline.
 *
 * Supports:
 * - Direct Instagram Stories handoff (`com.instagram.share.ADD_TO_STORY`)
 * - System Share Sheet (`Intent.ACTION_SEND` `image/png`)
 * - Save to Gallery (`Pictures/ArchiveTune` via MediaStore)
 * - Share Text Recap
 */
object AndroidWrappedStoryExporter {
    const val STORY_WIDTH = 1080
    const val STORY_HEIGHT = 1920
    private const val INSTAGRAM_PACKAGE = "com.instagram.android"
    private const val INSTAGRAM_STORY_ACTION = "com.instagram.share.ADD_TO_STORY"

    fun isInstagramStoryAvailable(context: Context): Boolean {
        val probe =
            Intent(INSTAGRAM_STORY_ACTION).apply {
                type = "image/png"
                setPackage(INSTAGRAM_PACKAGE)
            }
        return context.packageManager.resolveActivity(probe, 0) != null
    }

    suspend fun renderStoryBitmap(
        context: Context,
        report: WrappedReport,
        slide: WrappedSlideKind,
        theme: WrappedStoryTheme,
        selectedArtistIndex: Int = 0,
    ): Bitmap =
        withContext(Dispatchers.IO) {
            val heroUrl =
                when (slide) {
                    WrappedSlideKind.INTRO_TRACK -> report.introTrack?.track?.artworkUrl ?: report.topSong?.artworkUrl
                    WrappedSlideKind.TOP_SONG_SPOTLIGHT, WrappedSlideKind.TOP_SONG_QUIZ, WrappedSlideKind.TOP_SONGS_LIST ->
                        report.topSong?.artworkUrl
                    WrappedSlideKind.ARTIST_TRADING_CARDS ->
                        report.artistCards.getOrNull(selectedArtistIndex)?.artist?.artworkUrl ?: report.topArtist?.artworkUrl
                    WrappedSlideKind.YEAR_AS_BOOK_AND_ALBUMS ->
                        report.topAlbum?.artworkUrl ?: report.topArtist?.artworkUrl
                    else -> report.topArtist?.artworkUrl ?: report.topSong?.artworkUrl
                }
            val artwork = heroUrl?.let { loadArtworkBitmap(context, it) }
            drawStoryCanvas(report, slide, theme, artwork, selectedArtistIndex)
        }

    suspend fun postToInstagramStory(
        context: Context,
        bitmap: Bitmap,
        theme: WrappedStoryTheme,
        fileName: String,
    ): Boolean {
        val uri = writeTempShareFile(context, bitmap, fileName)
        val igIntent =
            Intent(INSTAGRAM_STORY_ACTION).apply {
                setDataAndType(uri, "image/png")
                setPackage(INSTAGRAM_PACKAGE)
                putExtra("top_background_color", toHexColor(theme.backgroundStartHex))
                putExtra("bottom_background_color", toHexColor(theme.backgroundEndHex))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        return if (context.packageManager.resolveActivity(igIntent, 0) != null) {
            context.grantUriPermission(INSTAGRAM_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(igIntent)
            true
        } else {
            shareViaSystemSheet(context, uri, "Post ArchiveTune Wrapped Story")
            false
        }
    }

    suspend fun shareStoryImage(
        context: Context,
        bitmap: Bitmap,
        fileName: String,
    ) {
        val uri = writeTempShareFile(context, bitmap, fileName)
        shareViaSystemSheet(context, uri, "Share ArchiveTune Wrapped Story")
    }

    suspend fun saveStoryToGallery(
        context: Context,
        bitmap: Bitmap,
        fileName: String,
    ): Uri =
        withContext(Dispatchers.IO) {
            ComposeToImage.saveBitmapAsFile(context = context, bitmap = bitmap, fileName = fileName)
        }

    fun shareRecapText(
        context: Context,
        report: WrappedReport,
    ) {
        val shareIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, WrappedEngine.buildTextShareRecap(report))
            }
        context.startActivity(Intent.createChooser(shareIntent, "Share ${report.period.displayLabel}"))
    }

    private suspend fun writeTempShareFile(
        context: Context,
        bitmap: Bitmap,
        fileName: String,
    ): Uri =
        withContext(Dispatchers.IO) {
            val cacheDir = File(context.cacheDir, "images").apply { mkdirs() }
            val file = File(cacheDir, "$fileName.png")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            FileProvider.getUriForFile(context, "${context.packageName}.FileProvider", file)
        }

    private fun shareViaSystemSheet(
        context: Context,
        uri: Uri,
        chooserTitle: String,
    ) {
        val intent =
            Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        context.startActivity(Intent.createChooser(intent, chooserTitle))
    }

    private suspend fun loadArtworkBitmap(
        context: Context,
        url: String,
    ): Bitmap? =
        runCatching {
            val loader = ImageLoader(context)
            val req =
                ImageRequest
                    .Builder(context)
                    .data(url)
                    .allowHardware(false)
                    .size(720)
                    .build()
            loader.execute(req).image?.toBitmap()
        }.getOrNull()

    private fun drawStoryCanvas(
        report: WrappedReport,
        slide: WrappedSlideKind,
        theme: WrappedStoryTheme,
        artwork: Bitmap?,
        selectedArtistIndex: Int,
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(STORY_WIDTH, STORY_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val bgStart = theme.backgroundStartHex.toInt()
        val bgEnd = theme.backgroundEndHex.toInt()
        val accent = theme.accentHex.toInt()
        val accent2 = theme.secondaryAccentHex.toInt()
        val fg = theme.onBackgroundHex.toInt()
        val contour = theme.contourHex.toInt()

        // 1. Background gradient
        val bgPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, 0f, STORY_WIDTH.toFloat(), STORY_HEIGHT.toFloat(), bgStart, bgEnd, Shader.TileMode.CLAMP)
            }
        canvas.drawRect(0f, 0f, STORY_WIDTH.toFloat(), STORY_HEIGHT.toFloat(), bgPaint)

        // 2. Radial aura glows
        val glow1 =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader =
                    RadialGradient(
                        STORY_WIDTH * 0.85f,
                        STORY_HEIGHT * 0.16f,
                        620f,
                        withAlpha(accent, 95),
                        withAlpha(accent, 0),
                        Shader.TileMode.CLAMP,
                    )
            }
        canvas.drawRect(0f, 0f, STORY_WIDTH.toFloat(), STORY_HEIGHT.toFloat(), glow1)

        val glow2 =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader =
                    RadialGradient(
                        STORY_WIDTH * 0.14f,
                        STORY_HEIGHT * 0.82f,
                        680f,
                        withAlpha(accent2, 85),
                        withAlpha(accent2, 0),
                        Shader.TileMode.CLAMP,
                    )
            }
        canvas.drawRect(0f, 0f, STORY_WIDTH.toFloat(), STORY_HEIGHT.toFloat(), glow2)

        // 3. 2026 Topographic Contours
        drawTopographicContours(canvas, contour, accent)

        // 4. Header pill
        drawPill(canvas, 76f, 92f, "ARCHIVETUNE · ${report.period.shortBadge} WRAPPED", withAlpha(fg, 24), withAlpha(fg, 65), fg)

        // 5. Slide-specific body
        when (slide) {
            WrappedSlideKind.MINUTES_AND_STREAK -> drawMinutesBody(canvas, report, fg, accent, accent2)
            WrappedSlideKind.SOUND_STATUS -> drawSoundStatusBody(canvas, report, fg, accent, accent2)
            WrappedSlideKind.TOP_SONG_SPOTLIGHT, WrappedSlideKind.TOP_SONG_QUIZ ->
                drawTopSongBody(canvas, report, artwork, fg, accent, accent2)
            WrappedSlideKind.ARTIST_TRADING_CARDS ->
                drawArtistCardBody(canvas, report, selectedArtistIndex, artwork, fg, accent, accent2)
            WrappedSlideKind.LISTENING_PLACE -> drawListeningPlaceBody(canvas, report, fg, accent, accent2)
            WrappedSlideKind.YEAR_AS_BOOK_AND_ALBUMS -> drawYearBookBody(canvas, report, fg, accent, accent2)
            else -> drawSummaryPosterBody(canvas, report, artwork, fg, accent, accent2)
        }

        // 6. Footer branding
        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(fg, 44) }
        canvas.drawRect(76f, STORY_HEIGHT - 168f, STORY_WIDTH - 76f, STORY_HEIGHT - 166f, dividerPaint)

        val brandPaint = textPaint(30f, fg, bold = true)
        canvas.drawText("ArchiveTune", 76f, STORY_HEIGHT - 104f, brandPaint)

        val rightPaint = textPaint(26f, withAlpha(fg, 175), bold = false)
        val rightLabel = "${report.period.displayLabel} · #ArchiveTuneWrapped"
        val rw = rightPaint.measureText(rightLabel)
        canvas.drawText(rightLabel, STORY_WIDTH - 76f - rw, STORY_HEIGHT - 104f, rightPaint)

        return bitmap
    }

    private fun drawTopographicContours(
        canvas: Canvas,
        contour: Int,
        accent: Int,
    ) {
        val strokePaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.4f
            }
        for (ring in 1..9) {
            val radius = 140f + ring * 78f
            val path = Path()
            val cx = STORY_WIDTH * 0.78f
            val cy = STORY_HEIGHT * 0.22f
            for (step in 0..84) {
                val theta = (step / 84f) * 2f * PI.toFloat()
                val wobble = sin(theta * 3f + ring * 0.5f) * 26f + cos(theta * 5f - ring * 0.3f) * 14f
                val x = cx + cos(theta) * (radius + wobble)
                val y = cy + sin(theta) * (radius * 0.82f + wobble)
                if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            strokePaint.color = withAlpha(if (ring % 2 == 0) contour else accent, (48 - ring * 3).coerceAtLeast(14))
            canvas.drawPath(path, strokePaint)
        }
    }

    private fun drawSummaryPosterBody(
        canvas: Canvas,
        report: WrappedReport,
        artwork: Bitmap?,
        fg: Int,
        accent: Int,
        accent2: Int,
    ) {
        val artSize = 420f
        drawRoundedArtwork(canvas, artwork, (STORY_WIDTH - artSize) / 2f, 200f, artSize, 42f, accent, report.topArtist?.title ?: "AT")

        val minsPaint = textPaint(56f, accent, bold = true)
        val minsText = "${WrappedEngine.formatNumber(report.totalMinutes)} MINUTES"
        canvas.drawText(minsText, (STORY_WIDTH - minsPaint.measureText(minsText)) / 2f, 706f, minsPaint)

        val pPaint = textPaint(30f, withAlpha(fg, 225), bold = true)
        val pText = "${report.personality.title}  ·  [${report.personality.code}]"
        canvas.drawText(pText, (STORY_WIDTH - pPaint.measureText(pText)) / 2f, 756f, pPaint)

        val cardRect = RectF(72f, 820f, STORY_WIDTH - 72f, 1480f)
        drawGlassCard(canvas, cardRect, withAlpha(fg, 44))

        val colW = (cardRect.width() - 108f) / 2f
        val leftX = cardRect.left + 44f
        val rightX = leftX + colW + 24f

        canvas.drawText("TOP ARTISTS", leftX, cardRect.top + 66f, textPaint(24f, accent, bold = true))
        canvas.drawText("TOP SONGS", rightX, cardRect.top + 66f, textPaint(24f, accent2, bold = true))

        val rankPaintL = textPaint(34f, accent, bold = true)
        val rankPaintR = textPaint(34f, accent2, bold = true)
        val titlePaint = textPaint(29f, fg, bold = true)
        val subPaint = textPaint(21f, withAlpha(fg, 160), bold = false)

        report.topArtists.take(5).forEachIndexed { idx, item ->
            val y = cardRect.top + 132f + idx * 96f
            canvas.drawText("${idx + 1}", leftX, y, rankPaintL)
            canvas.drawText(ellipsize(titlePaint, item.title, colW - 44f), leftX + 42f, y, titlePaint)
            canvas.drawText("${WrappedEngine.formatDurationCompact(item.listeningMs)} · ${item.playCount} plays", leftX + 42f, y + 30f, subPaint)
        }
        report.topSongs.take(5).forEachIndexed { idx, item ->
            val y = cardRect.top + 132f + idx * 96f
            canvas.drawText("${idx + 1}", rightX, y, rankPaintR)
            canvas.drawText(ellipsize(titlePaint, item.title, colW - 44f), rightX + 42f, y, titlePaint)
            canvas.drawText(ellipsize(subPaint, item.subtitle.ifBlank { "${item.playCount} plays" }, colW - 44f), rightX + 42f, y + 30f, subPaint)
        }

        val badgeW = (STORY_WIDTH - 168f) / 2f
        drawStatBox(canvas, 72f, 1528f, badgeW, 178f, "SOUND STATUS", report.soundStatus.statusTitle, report.soundStatus.tagline, accent, fg)
        drawStatBox(canvas, 72f + badgeW + 24f, 1528f, badgeW, 178f, "LISTENING PLACE", report.listeningPlace.name, report.listeningPlace.peakTimeWindow, accent2, fg)
    }

    private fun drawMinutesBody(
        canvas: Canvas,
        report: WrappedReport,
        fg: Int,
        accent: Int,
        accent2: Int,
    ) {
        canvas.drawText("TOTAL AUDIBLE TIME", 76f, 290f, textPaint(32f, accent, bold = true))
        canvas.drawText(WrappedEngine.formatNumber(report.totalMinutes), 72f, 470f, textPaint(160f, fg, bold = true))
        canvas.drawText("MINUTES LISTENED", 76f, 550f, textPaint(58f, accent2, bold = true))
        drawParagraph(canvas, report.comparison.headline, 76f, 640f, STORY_WIDTH - 152, textPaint(44f, fg, bold = true))
        drawParagraph(canvas, report.comparison.detail, 76f, 740f, STORY_WIDTH - 152, textPaint(34f, withAlpha(fg, 200), bold = false))

        val boxW = (STORY_WIDTH - 176f) / 2f
        drawStatBox(canvas, 76f, 980f, boxW, 240f, "LONGEST STREAK", "${report.longestStreakDays} days", "across ${report.activeDays} active days", accent, fg)
        drawStatBox(
            canvas,
            76f + boxW + 24f,
            980f,
            boxW,
            240f,
            "PEAK LISTENING DAY",
            report.peakDay?.dateLabel ?: "—",
            report.peakDay?.let { "${it.minutes} min · ${it.playCount} plays" } ?: "Keep listening",
            accent2,
            fg,
        )
        drawStatBox(canvas, 76f, 1260f, STORY_WIDTH - 152f, 220f, "TOTAL EXPLORED", "${report.uniqueSongs} songs · ${report.uniqueArtists} artists", "${report.totalPlays} counted plays across ${report.uniqueAlbums} albums", accent, fg)
    }

    private fun drawSoundStatusBody(
        canvas: Canvas,
        report: WrappedReport,
        fg: Int,
        accent: Int,
        accent2: Int,
    ) {
        canvas.drawText("YOUR 2026 SOUND STATUS", 76f, 300f, textPaint(32f, accent2, bold = true))
        drawPill(canvas, 76f, 360f, report.soundStatus.badgeLabel, withAlpha(accent, 65), accent, fg)
        drawParagraph(canvas, report.soundStatus.statusTitle, 76f, 460f, STORY_WIDTH - 152, textPaint(92f, fg, bold = true))
        drawParagraph(canvas, report.soundStatus.tagline, 76f, 700f, STORY_WIDTH - 152, textPaint(42f, accent, bold = true))
        drawParagraph(canvas, report.soundStatus.description, 76f, 800f, STORY_WIDTH - 152, textPaint(35f, withAlpha(fg, 215), bold = false))

        val boxW = (STORY_WIDTH - 176f) / 2f
        drawStatBox(canvas, 76f, 1180f, boxW, 240f, "TOP ARTIST LOYALTY", "${report.soundStatus.loyaltyPercent}%", "of your total time", accent, fg)
        drawStatBox(canvas, 76f + boxW + 24f, 1180f, boxW, 240f, "REPLAY FACTOR", "${"%.1f".format(report.soundStatus.replayRate)}x", "avg plays per song", accent2, fg)
    }

    private fun drawTopSongBody(
        canvas: Canvas,
        report: WrappedReport,
        artwork: Bitmap?,
        fg: Int,
        accent: Int,
        accent2: Int,
    ) {
        val song = report.topSong
        canvas.drawText("YOUR #1 SONG OF ${report.period.shortBadge}", 76f, 285f, textPaint(32f, accent, bold = true))

        val discCx = 660f
        val discCy = 620f
        val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(18, 18, 22) }
        canvas.drawCircle(discCx, discCy, 220f, discPaint)
        val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(fg, 45)
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        canvas.drawCircle(discCx, discCy, 185f, groovePaint)
        canvas.drawCircle(discCx, discCy, 145f, groovePaint)
        val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
        canvas.drawCircle(discCx, discCy, 64f, centerPaint)

        drawRoundedArtwork(canvas, artwork, 160f, 360f, 520f, 42f, accent, song?.title ?: "01")
        drawParagraph(canvas, song?.title ?: "No track yet", 76f, 940f, STORY_WIDTH - 152, textPaint(68f, fg, bold = true))
        drawParagraph(canvas, song?.subtitle.orEmpty(), 76f, 1120f, STORY_WIDTH - 152, textPaint(38f, accent2, bold = true))

        val boxW = (STORY_WIDTH - 176f) / 2f
        drawStatBox(canvas, 76f, 1280f, boxW, 230f, "PLAY COUNT", "${song?.playCount ?: 0}x", "on heavy repeat", accent, fg)
        drawStatBox(canvas, 76f + boxW + 24f, 1280f, boxW, 230f, "TIME TOGETHER", WrappedEngine.formatDurationCompact(song?.listeningMs ?: 0L), "pure audible playback", accent2, fg)
    }

    private fun drawArtistCardBody(
        canvas: Canvas,
        report: WrappedReport,
        selectedArtistIndex: Int,
        artwork: Bitmap?,
        fg: Int,
        accent: Int,
        accent2: Int,
    ) {
        val card = report.artistCards.getOrNull(selectedArtistIndex) ?: report.artistCards.firstOrNull()
        val rarityColor = card?.rarity?.accentHex?.toInt() ?: accent

        canvas.drawText("TOP ARTIST TRADING CARD", 76f, 265f, textPaint(32f, rarityColor, bold = true))
        val frame = RectF(100f, 330f, STORY_WIDTH - 100f, 1580f)
        drawGlassCard(canvas, frame, rarityColor, strokeWidth = 8f)

        drawPill(canvas, frame.left + 40f, frame.top + 44f, "#${card?.rank ?: 1} · ${card?.rarity?.label ?: "MYTHIC"}", withAlpha(rarityColor, 70), rarityColor, fg)
        val serialPaint = textPaint(24f, withAlpha(fg, 175), bold = true, mono = true)
        val serial = card?.serialCode ?: "AT26-01"
        canvas.drawText(serial, frame.right - 40f - serialPaint.measureText(serial), frame.top + 86f, serialPaint)

        val artSize = frame.width() - 280f
        drawRoundedArtwork(canvas, artwork, frame.left + 140f, frame.top + 150f, artSize, artSize / 2f, rarityColor, card?.artist?.title ?: "A")

        val titleY = frame.top + 150f + artSize + 90f
        val namePaint = textPaint(56f, fg, bold = true)
        val name = ellipsize(namePaint, card?.artist?.title ?: "Top Artist", frame.width() - 80f)
        canvas.drawText(name, frame.centerX() - namePaint.measureText(name) / 2f, titleY, namePaint)

        val badgePaint = textPaint(28f, rarityColor, bold = true)
        val badge = card?.devotionBadge.orEmpty()
        canvas.drawText(badge, frame.centerX() - badgePaint.measureText(badge) / 2f, titleY + 50f, badgePaint)

        val statY = titleY + 100f
        val swBox = (frame.width() - 104f) / 3f
        drawStatBox(canvas, frame.left + 32f, statY, swBox, 180f, "SHARE", "${card?.sharePercent ?: 0}%", "of year", rarityColor, fg)
        drawStatBox(canvas, frame.left + 52f + swBox, statY, swBox, 180f, "TIME", WrappedEngine.formatDurationCompact(card?.artist?.listeningMs ?: 0L), "listened", accent2, fg)
        drawStatBox(canvas, frame.left + 72f + swBox * 2f, statY, swBox, 180f, "PLAYS", "${card?.artist?.playCount ?: 0}", "${card?.artist?.uniqueSongs ?: 0} songs", accent, fg)
    }

    private fun drawListeningPlaceBody(
        canvas: Canvas,
        report: WrappedReport,
        fg: Int,
        accent: Int,
        accent2: Int,
    ) {
        val place = report.listeningPlace
        canvas.drawText("YOUR 2026 LISTENING PLACE", 76f, 295f, textPaint(32f, accent2, bold = true))
        drawPill(canvas, 76f, 350f, place.regionTag, withAlpha(accent, 65), accent, fg)
        drawParagraph(canvas, place.name, 76f, 450f, STORY_WIDTH - 152, textPaint(80f, fg, bold = true))
        drawParagraph(canvas, place.description, 76f, 700f, STORY_WIDTH - 152, textPaint(35f, withAlpha(fg, 215), bold = false))

        val chartLeft = 76f
        val chartBottom = 1350f
        val chartH = 260f
        val barW = (STORY_WIDTH - 152f) / 24f
        val maxVal = report.hourlyBuckets.maxOfOrNull { it.listeningMs }?.coerceAtLeast(1L) ?: 1L
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        report.hourlyBuckets.forEachIndexed { idx, bucket ->
            val ratio = (bucket.listeningMs.toFloat() / maxVal.toFloat()).coerceIn(0.06f, 1f)
            val bh = chartH * ratio
            barPaint.color = if (ratio > 0.72f) accent else withAlpha(accent2, 195)
            val left = chartLeft + idx * barW + 4f
            canvas.drawRoundRect(RectF(left, chartBottom - bh, left + barW - 8f, chartBottom), 10f, 10f, barPaint)
        }

        val boxW = (STORY_WIDTH - 176f) / 2f
        drawStatBox(canvas, 76f, 1420f, boxW, 210f, "PEAK HOUR", place.peakHourLabel, place.peakTimeWindow, accent, fg)
        drawStatBox(canvas, 76f + boxW + 24f, 1420f, boxW, 210f, "PEAK DAY", place.peakDayLabel, report.peakMonthLabel?.let { "Peak: $it" } ?: "Weekly surge", accent2, fg)
    }

    private fun drawYearBookBody(
        canvas: Canvas,
        report: WrappedReport,
        fg: Int,
        accent: Int,
        accent2: Int,
    ) {
        val book = report.yearBook
        canvas.drawText("YOUR YEAR AS A BOOK", 76f, 280f, textPaint(32f, accent, bold = true))

        val rect = RectF(160f, 350f, STORY_WIDTH - 160f, 1270f)
        val coverPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom, book.coverPrimaryHex.toInt(), Color.rgb(20, 16, 28), Shader.TileMode.CLAMP)
            }
        canvas.drawRoundRect(rect, 34f, 34f, coverPaint)
        val spinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(95, 0, 0, 0) }
        canvas.drawRect(rect.left, rect.top, rect.left + 50f, rect.bottom, spinePaint)

        canvas.drawText(book.editionLabel, rect.left + 84f, rect.top + 96f, textPaint(24f, withAlpha(fg, 220), bold = true, mono = true))
        drawParagraph(canvas, book.title, rect.left + 84f, rect.top + 150f, (rect.width() - 130f).toInt(), textPaint(70f, fg, bold = true, serif = true))
        drawParagraph(canvas, book.subtitle, rect.left + 84f, rect.top + 460f, (rect.width() - 130f).toInt(), textPaint(30f, withAlpha(fg, 210), bold = false))

        val chPaint = textPaint(26f, accent2, bold = true)
        canvas.drawText(ellipsize(chPaint, book.chapterOne, rect.width() - 130f), rect.left + 84f, rect.top + 690f, chPaint)
        canvas.drawText(ellipsize(chPaint, book.chapterTwo, rect.width() - 130f), rect.left + 84f, rect.top + 742f, chPaint)
        canvas.drawText(ellipsize(chPaint, book.chapterThree, rect.width() - 130f), rect.left + 84f, rect.top + 794f, chPaint)

        report.topAlbum?.let { album ->
            drawStatBox(canvas, 76f, 1340f, STORY_WIDTH - 152f, 230f, "TOP ALBUM", album.title, "${album.subtitle} · ${WrappedEngine.formatDurationCompact(album.listeningMs)}", accent, fg)
        }
    }

    private fun drawRoundedArtwork(
        canvas: Canvas,
        artwork: Bitmap?,
        x: Float,
        y: Float,
        size: Float,
        radius: Float,
        accent: Int,
        fallbackLabel: String,
    ) {
        val rect = RectF(x, y, x + size, y + size)
        val clipPath = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(clipPath)
        if (artwork != null) {
            val scale = maxOf(size / artwork.width, size / artwork.height)
            val dw = artwork.width * scale
            val dh = artwork.height * scale
            val dst = RectF(x + (size - dw) / 2f, y + (size - dh) / 2f, x + (size + dw) / 2f, y + (size + dh) / 2f)
            canvas.drawBitmap(artwork, null, dst, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        } else {
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(x, y, x + size, y + size, accent, Color.rgb(24, 24, 34), Shader.TileMode.CLAMP)
            }
            canvas.drawRect(rect, fillPaint)
            val initials = fallbackLabel.trim().take(2).uppercase().ifBlank { "AT" }
            val tp = textPaint(size / 3f, Color.WHITE, bold = true)
            val bounds = Rect()
            tp.getTextBounds(initials, 0, initials.length, bounds)
            canvas.drawText(initials, rect.centerX() - bounds.exactCenterX(), rect.centerY() - bounds.exactCenterY(), tp)
        }
        canvas.restore()

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(75, 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        canvas.drawRoundRect(rect, radius, radius, borderPaint)
    }

    private fun drawGlassCard(
        canvas: Canvas,
        rect: RectF,
        borderColor: Int,
        strokeWidth: Float = 2.5f,
    ) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 14, 16, 22) }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = borderColor
            style = Paint.Style.STROKE
            this.strokeWidth = strokeWidth
        }
        canvas.drawRoundRect(rect, 44f, 44f, fill)
        canvas.drawRoundRect(rect, 44f, 44f, stroke)
    }

    private fun drawPill(
        canvas: Canvas,
        x: Float,
        y: Float,
        text: String,
        fillColor: Int,
        strokeColor: Int,
        textColor: Int,
    ) {
        val tp = textPaint(24f, textColor, bold = true)
        val tw = tp.measureText(text)
        val rect = RectF(x, y, x + tw + 52f, y + 58f)
        canvas.drawRoundRect(rect, 29f, 29f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fillColor })
        canvas.drawRoundRect(
            rect,
            29f,
            29f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = strokeColor
                style = Paint.Style.STROKE
                strokeWidth = 2f
            },
        )
        canvas.drawText(text, x + 26f, y + 38f, tp)
    }

    private fun drawStatBox(
        canvas: Canvas,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        label: String,
        value: String,
        sub: String,
        accent: Int,
        fg: Int,
    ) {
        val rect = RectF(x, y, x + w, y + h)
        drawGlassCard(canvas, rect, withAlpha(accent, 115), strokeWidth = 2.2f)
        canvas.drawText(label, x + 28f, y + 48f, textPaint(21f, accent, bold = true))
        val valPaint = textPaint(36f, fg, bold = true)
        canvas.drawText(ellipsize(valPaint, value, w - 56f), x + 28f, y + 106f, valPaint)
        val subPaint = textPaint(22f, withAlpha(fg, 175), bold = false)
        canvas.drawText(ellipsize(subPaint, sub, w - 56f), x + 28f, y + 148f, subPaint)
    }

    private fun drawParagraph(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        width: Int,
        paint: TextPaint,
    ) {
        val layout =
            StaticLayout.Builder
                .obtain(text, 0, text.length, paint, width.coerceAtLeast(100))
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(6f, 1f)
                .build()
        canvas.save()
        canvas.translate(x, y)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun textPaint(
        size: Float,
        color: Int,
        bold: Boolean,
        mono: Boolean = false,
        serif: Boolean = false,
    ): TextPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            this.color = color
            typeface =
                when {
                    mono -> Typeface.create(Typeface.MONOSPACE, if (bold) Typeface.BOLD else Typeface.NORMAL)
                    serif -> Typeface.create(Typeface.SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
                    else -> Typeface.create(Typeface.SANS_SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
                }
        }

    private fun ellipsize(
        paint: TextPaint,
        text: String,
        maxWidth: Float,
    ): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + "…") > maxWidth) {
            end--
        }
        return text.substring(0, end) + "…"
    }

    private fun withAlpha(
        color: Int,
        alpha: Int,
    ): Int = Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun toHexColor(argb: Long): String = "#%06X".format(argb.toInt() and 0xFFFFFF)
}
