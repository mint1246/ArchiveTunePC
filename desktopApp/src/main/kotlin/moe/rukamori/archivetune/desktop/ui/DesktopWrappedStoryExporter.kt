/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.desktop.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.statistics.wrapped.WrappedEngine
import moe.rukamori.archivetune.statistics.wrapped.WrappedReport
import moe.rukamori.archivetune.statistics.wrapped.WrappedSlideKind
import moe.rukamori.archivetune.statistics.wrapped.WrappedStoryTheme
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Desktop
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics2D
import java.awt.Image
import java.awt.RadialGradientPaint
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.Point2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import javax.imageio.ImageIO
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * High-resolution 1080x1920 (9:16) Wrapped Story card renderer & desktop exporter.
 *
 * Uses pure Java2D (`BufferedImage` + `Graphics2D`) so it is fast, deterministic,
 * and 100% GraalVM Native Image compatible.
 */
internal object DesktopWrappedStoryExporter {
    const val STORY_WIDTH = 1080
    const val STORY_HEIGHT = 1920

    suspend fun renderStoryCard(
        report: WrappedReport,
        slide: WrappedSlideKind,
        theme: WrappedStoryTheme,
        selectedArtistIndex: Int = 0,
    ): BufferedImage = withContext(Dispatchers.IO) {
        val heroArtworkUrl = when (slide) {
            WrappedSlideKind.INTRO_TRACK -> report.introTrack?.track?.artworkUrl ?: report.topSong?.artworkUrl
            WrappedSlideKind.TOP_SONG_SPOTLIGHT, WrappedSlideKind.TOP_SONG_QUIZ, WrappedSlideKind.TOP_SONGS_LIST ->
                report.topSong?.artworkUrl
            WrappedSlideKind.ARTIST_TRADING_CARDS ->
                report.artistCards.getOrNull(selectedArtistIndex)?.artist?.artworkUrl ?: report.topArtist?.artworkUrl
            WrappedSlideKind.YEAR_AS_BOOK_AND_ALBUMS ->
                report.topAlbum?.artworkUrl ?: report.topArtist?.artworkUrl
            else -> report.topArtist?.artworkUrl ?: report.topSong?.artworkUrl
        }
        val artwork = heroArtworkUrl?.let { loadArtworkSafely(it) }
        drawStoryBitmap(report, slide, theme, artwork, selectedArtistIndex)
    }

    fun copyStoryImageToClipboard(image: BufferedImage): Result<Unit> = runCatching {
        val transferable = object : Transferable {
            override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(DataFlavor.imageFlavor)
            override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = DataFlavor.imageFlavor.equals(flavor)
            override fun getTransferData(flavor: DataFlavor): Any {
                if (!isDataFlavorSupported(flavor)) throw UnsupportedFlavorException(flavor)
                return image as Image
            }
        }
        Toolkit.getDefaultToolkit().systemClipboard.setContents(transferable, null)
    }

    fun copyRecapTextToClipboard(report: WrappedReport): Result<Unit> = runCatching {
        val text = WrappedEngine.buildTextShareRecap(report)
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    }

    suspend fun saveStoryImageWithDialog(
        image: BufferedImage,
        report: WrappedReport,
        slide: WrappedSlideKind,
    ): Result<File?> = withContext(Dispatchers.IO) {
        runCatching {
            val defaultDir = defaultWrappedPicturesDir().apply { mkdirs() }
            val safeName = "ArchiveTune_Wrapped_${report.period.shortBadge.replace(" ", "_")}_${slide.name.lowercase()}.png"
            var chosen: File? = null
            SwingUtilities.invokeAndWait {
                val chooser = JFileChooser(defaultDir).apply {
                    dialogTitle = "Save Wrapped Story Card (9:16 PNG)"
                    fileFilter = FileNameExtensionFilter("PNG Image (*.png)", "png")
                    selectedFile = File(defaultDir, safeName)
                }
                if (chooser.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) {
                    var target = chooser.selectedFile
                    if (!target.name.endsWith(".png", ignoreCase = true)) {
                        target = File(target.parentFile, "${target.name}.png")
                    }
                    chosen = target
                }
            }
            val output = chosen ?: return@runCatching null
            output.parentFile?.mkdirs()
            ImageIO.write(image, "png", output)
            output
        }
    }

    suspend fun quickSaveStoryImage(
        image: BufferedImage,
        report: WrappedReport,
        slide: WrappedSlideKind,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = defaultWrappedPicturesDir().apply { mkdirs() }
            val stamp = System.currentTimeMillis() / 1000L
            val fileName = "ArchiveTune_Wrapped_${report.period.shortBadge.replace(" ", "_")}_${slide.name.lowercase()}_$stamp.png"
            val output = File(dir, fileName)
            ImageIO.write(image, "png", output)
            output
        }
    }

    fun openFolder(file: File) {
        runCatching {
            val target = if (file.isDirectory) file else file.parentFile ?: file
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(target)
            }
        }
    }

    private fun defaultWrappedPicturesDir(): File {
        val home = System.getProperty("user.home").orEmpty()
        val pictures = File(home, "Pictures")
        return if (pictures.isDirectory) File(pictures, "ArchiveTune Wrapped") else File(home, "ArchiveTune Wrapped")
    }

    private fun loadArtworkSafely(url: String): BufferedImage? = runCatching {
        if (url.startsWith("file:", ignoreCase = true)) {
            ImageIO.read(File(URI(url)))
        } else if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
            val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                connectTimeout = 4_000
                readTimeout = 5_000
                setRequestProperty("User-Agent", "ArchiveTune/15")
            }
            conn.inputStream.use { ImageIO.read(it) }
        } else {
            val f = File(url)
            if (f.isFile) ImageIO.read(f) else null
        }
    }.getOrNull()

    private fun drawStoryBitmap(
        report: WrappedReport,
        slide: WrappedSlideKind,
        theme: WrappedStoryTheme,
        artwork: BufferedImage?,
        selectedArtistIndex: Int,
    ): BufferedImage {
        val img = BufferedImage(STORY_WIDTH, STORY_HEIGHT, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)

            val bgStart = Color(theme.backgroundStartHex.toInt(), true)
            val bgEnd = Color(theme.backgroundEndHex.toInt(), true)
            val accent = Color(theme.accentHex.toInt(), true)
            val accent2 = Color(theme.secondaryAccentHex.toInt(), true)
            val fg = Color(theme.onBackgroundHex.toInt(), true)
            val contour = Color(theme.contourHex.toInt(), true)

            // 1. Deep fluid background gradient
            g.paint = GradientPaint(0f, 0f, bgStart, STORY_WIDTH.toFloat(), STORY_HEIGHT.toFloat(), bgEnd)
            g.fillRect(0, 0, STORY_WIDTH, STORY_HEIGHT)

            // 2. Ambient radial glows
            g.paint = RadialGradientPaint(
                Point2D.Float(STORY_WIDTH * 0.85f, STORY_HEIGHT * 0.16f),
                620f,
                floatArrayOf(0f, 1f),
                arrayOf(withAlpha(accent, 95), withAlpha(accent, 0)),
            )
            g.fillRect(0, 0, STORY_WIDTH, STORY_HEIGHT)

            g.paint = RadialGradientPaint(
                Point2D.Float(STORY_WIDTH * 0.14f, STORY_HEIGHT * 0.82f),
                680f,
                floatArrayOf(0f, 1f),
                arrayOf(withAlpha(accent2, 85), withAlpha(accent2, 0)),
            )
            g.fillRect(0, 0, STORY_WIDTH, STORY_HEIGHT)

            // 3. Signature 2026 Topographic Contour Rings
            drawTopographicContours(g, contour, accent)

            // 4. Header pill
            drawPill(
                g = g,
                x = 76,
                y = 92,
                text = "ARCHIVETUNE · ${report.period.shortBadge} WRAPPED",
                fill = withAlpha(fg, 22),
                stroke = withAlpha(fg, 55),
                textColor = fg,
            )

            // 5. Slide-specific editorial content
            when (slide) {
                WrappedSlideKind.MINUTES_AND_STREAK -> drawMinutesSlide(g, report, fg, accent, accent2)
                WrappedSlideKind.SOUND_STATUS -> drawSoundStatusSlide(g, report, fg, accent, accent2)
                WrappedSlideKind.TOP_SONG_SPOTLIGHT, WrappedSlideKind.TOP_SONG_QUIZ ->
                    drawTopSongSlide(g, report, artwork, fg, accent, accent2)
                WrappedSlideKind.ARTIST_TRADING_CARDS ->
                    drawArtistTradingCardSlide(g, report, selectedArtistIndex, artwork, fg, accent, accent2)
                WrappedSlideKind.LISTENING_PLACE ->
                    drawListeningPlaceSlide(g, report, fg, accent, accent2)
                WrappedSlideKind.YEAR_AS_BOOK_AND_ALBUMS ->
                    drawYearBookSlide(g, report, artwork, fg, accent, accent2)
                else -> drawSummaryPoster(g, report, artwork, fg, accent, accent2)
            }

            // 6. Footer branding
            g.color = withAlpha(fg, 40)
            g.fillRect(76, STORY_HEIGHT - 168, STORY_WIDTH - 152, 2)
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 30)
            g.color = fg
            g.drawString("ArchiveTune", 76, STORY_HEIGHT - 104)
            g.font = Font(Font.SANS_SERIF, Font.PLAIN, 26)
            g.color = withAlpha(fg, 175)
            val rightLabel = "${report.period.displayLabel} · #ArchiveTuneWrapped"
            val rw = g.fontMetrics.stringWidth(rightLabel)
            g.drawString(rightLabel, STORY_WIDTH - 76 - rw, STORY_HEIGHT - 104)
        } finally {
            g.dispose()
        }
        return img
    }

    private fun drawTopographicContours(g: Graphics2D, contour: Color, accent: Color) {
        g.stroke = BasicStroke(2.2f)
        for (ring in 1..9) {
            val radius = 140.0 + ring * 78.0
            val path = Path2D.Double()
            val cx = STORY_WIDTH * 0.78
            val cy = STORY_HEIGHT * 0.22
            for (step in 0..90) {
                val theta = (step / 90.0) * 2.0 * PI
                val wobble = sin(theta * 3.0 + ring * 0.5) * 28.0 + cos(theta * 5.0 - ring * 0.3) * 16.0
                val x = cx + cos(theta) * (radius + wobble)
                val y = cy + sin(theta) * (radius * 0.82 + wobble)
                if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.closePath()
            g.color = withAlpha(if (ring % 2 == 0) contour else accent, (46 - ring * 3).coerceAtLeast(14))
            g.draw(path)
        }

        for (ring in 1..7) {
            val radius = 130.0 + ring * 82.0
            val path = Path2D.Double()
            val cx = STORY_WIDTH * 0.18
            val cy = STORY_HEIGHT * 0.84
            for (step in 0..80) {
                val theta = (step / 80.0) * 2.0 * PI
                val wobble = cos(theta * 4.0 + ring * 0.6) * 24.0
                val x = cx + cos(theta) * (radius * 1.05 + wobble)
                val y = cy + sin(theta) * (radius * 0.78 + wobble)
                if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.closePath()
            g.color = withAlpha(contour, (38 - ring * 3).coerceAtLeast(12))
            g.draw(path)
        }
    }

    private fun drawSummaryPoster(
        g: Graphics2D,
        report: WrappedReport,
        artwork: BufferedImage?,
        fg: Color,
        accent: Color,
        accent2: Color,
    ) {
        // Artwork hero frame
        val artSize = 420
        val artX = (STORY_WIDTH - artSize) / 2
        val artY = 200
        drawRoundedArtwork(g, artwork, artX, artY, artSize, 42, accent, report.topArtist?.title ?: "AT")

        // Giant headline
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 56)
        g.color = accent
        val minsText = "${WrappedEngine.formatNumber(report.totalMinutes)} MINUTES"
        val mw = g.fontMetrics.stringWidth(minsText)
        g.drawString(minsText, (STORY_WIDTH - mw) / 2, 706)

        g.font = Font(Font.SANS_SERIF, Font.BOLD, 32)
        g.color = withAlpha(fg, 220)
        val personalityLine = "${report.personality.title}  ·  [${report.personality.code}]"
        val pw = g.fontMetrics.stringWidth(personalityLine)
        g.drawString(personalityLine, (STORY_WIDTH - pw) / 2, 756)

        // Two-column Top Artists & Top Songs card
        val cardX = 72
        val cardY = 820
        val cardW = STORY_WIDTH - 144
        val cardH = 660
        g.color = Color(14, 16, 22, 196)
        g.fill(RoundRectangle2D.Double(cardX.toDouble(), cardY.toDouble(), cardW.toDouble(), cardH.toDouble(), 44.0, 44.0))
        g.color = withAlpha(fg, 44)
        g.stroke = BasicStroke(2f)
        g.draw(RoundRectangle2D.Double(cardX.toDouble(), cardY.toDouble(), cardW.toDouble(), cardH.toDouble(), 44.0, 44.0))

        val colW = (cardW - 108) / 2
        val leftX = cardX + 44
        val rightX = leftX + colW + 24

        g.font = Font(Font.SANS_SERIF, Font.BOLD, 24)
        g.color = accent
        g.drawString("TOP ARTISTS", leftX, cardY + 66)
        g.color = accent2
        g.drawString("TOP SONGS", rightX, cardY + 66)

        report.topArtists.take(5).forEachIndexed { idx, item ->
            val y = cardY + 132 + idx * 96
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 34)
            g.color = accent
            g.drawString("${idx + 1}", leftX, y)
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 30)
            g.color = fg
            g.drawString(ellipsize(g, item.title, colW - 44), leftX + 42, y)
            g.font = Font(Font.SANS_SERIF, Font.PLAIN, 22)
            g.color = withAlpha(fg, 155)
            g.drawString("${WrappedEngine.formatDurationCompact(item.listeningMs)} · ${item.playCount} plays", leftX + 42, y + 32)
        }

        report.topSongs.take(5).forEachIndexed { idx, item ->
            val y = cardY + 132 + idx * 96
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 34)
            g.color = accent2
            g.drawString("${idx + 1}", rightX, y)
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 30)
            g.color = fg
            g.drawString(ellipsize(g, item.title, colW - 44), rightX + 42, y)
            g.font = Font(Font.SANS_SERIF, Font.PLAIN, 22)
            g.color = withAlpha(fg, 155)
            g.drawString(ellipsize(g, item.subtitle.ifBlank { "${item.playCount} plays" }, colW - 44), rightX + 42, y + 32)
        }

        // Bottom 2026 highlight badges (Sound Status + Listening Place)
        val badgeY = 1528
        val badgeW = (STORY_WIDTH - 168) / 2
        drawStatBox(g, 72, badgeY, badgeW, 178, "SOUND STATUS", report.soundStatus.statusTitle, report.soundStatus.tagline, accent, fg)
        drawStatBox(g, 72 + badgeW + 24, badgeY, badgeW, 178, "LISTENING PLACE", report.listeningPlace.name, report.listeningPlace.peakTimeWindow, accent2, fg)
    }

    private fun drawMinutesSlide(g: Graphics2D, report: WrappedReport, fg: Color, accent: Color, accent2: Color) {
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 34)
        g.color = accent
        g.drawString("TOTAL AUDIBLE TIME", 76, 300)

        g.font = Font(Font.SANS_SERIF, Font.BOLD, 168)
        g.color = fg
        g.drawString(WrappedEngine.formatNumber(report.totalMinutes), 72, 480)

        g.font = Font(Font.SANS_SERIF, Font.BOLD, 64)
        g.color = accent2
        g.drawString("MINUTES LISTENED", 76, 560)

        drawWrappedParagraph(g, report.comparison.headline, 76, 680, STORY_WIDTH - 152, Font(Font.SANS_SERIF, Font.BOLD, 44), fg, 56)
        drawWrappedParagraph(g, report.comparison.detail, 76, 760, STORY_WIDTH - 152, Font(Font.SANS_SERIF, Font.PLAIN, 34), withAlpha(fg, 200), 48)

        val boxW = (STORY_WIDTH - 176) / 2
        drawStatBox(g, 76, 980, boxW, 240, "LONGEST STREAK", "${report.longestStreakDays} days", "across ${report.activeDays} active days", accent, fg)
        drawStatBox(
            g,
            76 + boxW + 24,
            980,
            boxW,
            240,
            "PEAK LISTENING DAY",
            report.peakDay?.dateLabel ?: "—",
            report.peakDay?.let { "${it.minutes} min · ${it.playCount} plays" } ?: "Keep listening",
            accent2,
            fg,
        )
        drawStatBox(g, 76, 1260, STORY_WIDTH - 152, 220, "TOTAL EXPLORED", "${report.uniqueSongs} songs · ${report.uniqueArtists} artists", "${report.totalPlays} counted plays across ${report.uniqueAlbums} albums", accent, fg)
    }

    private fun drawSoundStatusSlide(g: Graphics2D, report: WrappedReport, fg: Color, accent: Color, accent2: Color) {
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 34)
        g.color = accent2
        g.drawString("YOUR 2026 SOUND STATUS", 76, 320)

        drawPill(g, 76, 380, report.soundStatus.badgeLabel, withAlpha(accent, 65), accent, fg)

        drawWrappedParagraph(g, report.soundStatus.statusTitle, 76, 540, STORY_WIDTH - 152, Font(Font.SANS_SERIF, Font.BOLD, 96), fg, 108)
        drawWrappedParagraph(g, report.soundStatus.tagline, 76, 760, STORY_WIDTH - 152, Font(Font.SANS_SERIF, Font.BOLD, 42), accent, 54)
        drawWrappedParagraph(g, report.soundStatus.description, 76, 860, STORY_WIDTH - 152, Font(Font.SANS_SERIF, Font.PLAIN, 36), withAlpha(fg, 215), 52)

        val boxW = (STORY_WIDTH - 176) / 2
        drawStatBox(g, 76, 1180, boxW, 240, "TOP ARTIST LOYALTY", "${report.soundStatus.loyaltyPercent}%", "of your total time", accent, fg)
        drawStatBox(g, 76 + boxW + 24, 1180, boxW, 240, "REPLAY FACTOR", "${"%.1f".format(report.soundStatus.replayRate)}x", "avg plays per song", accent2, fg)
    }

    private fun drawTopSongSlide(g: Graphics2D, report: WrappedReport, artwork: BufferedImage?, fg: Color, accent: Color, accent2: Color) {
        val song = report.topSong
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 34)
        g.color = accent
        g.drawString("YOUR #1 SONG OF ${report.period.shortBadge}", 76, 290)

        // Vinyl disc peeking out behind album sleeve
        val sleeveSize = 520
        val sleeveX = 160
        val sleeveY = 360
        val discCenterX = sleeveX + sleeveSize - 40
        val discCenterY = sleeveY + sleeveSize / 2
        g.color = Color(18, 18, 22)
        g.fill(Ellipse2D.Double((discCenterX - 220).toDouble(), (discCenterY - 220).toDouble(), 440.0, 440.0))
        g.color = withAlpha(fg, 45)
        g.stroke = BasicStroke(3f)
        for (r in listOf(190, 155, 120)) {
            g.draw(Ellipse2D.Double((discCenterX - r).toDouble(), (discCenterY - r).toDouble(), (r * 2).toDouble(), (r * 2).toDouble()))
        }
        g.color = accent
        g.fill(Ellipse2D.Double((discCenterX - 64).toDouble(), (discCenterY - 64).toDouble(), 128.0, 128.0))

        drawRoundedArtwork(g, artwork, sleeveX, sleeveY, sleeveSize, 42, accent, song?.title ?: "01")

        drawWrappedParagraph(g, song?.title ?: "No track yet", 76, 980, STORY_WIDTH - 152, Font(Font.SANS_SERIF, Font.BOLD, 72), fg, 84)
        drawWrappedParagraph(g, song?.subtitle.orEmpty(), 76, 1150, STORY_WIDTH - 152, Font(Font.SANS_SERIF, Font.BOLD, 40), accent2, 52)

        val boxW = (STORY_WIDTH - 176) / 2
        drawStatBox(g, 76, 1280, boxW, 230, "PLAY COUNT", "${song?.playCount ?: 0}x", "on heavy repeat", accent, fg)
        drawStatBox(g, 76 + boxW + 24, 1280, boxW, 230, "TIME TOGETHER", WrappedEngine.formatDurationCompact(song?.listeningMs ?: 0L), "pure audible playback", accent2, fg)
    }

    private fun drawArtistTradingCardSlide(
        g: Graphics2D,
        report: WrappedReport,
        selectedArtistIndex: Int,
        artwork: BufferedImage?,
        fg: Color,
        accent: Color,
        accent2: Color,
    ) {
        val card = report.artistCards.getOrNull(selectedArtistIndex) ?: report.artistCards.firstOrNull()
        val rarityColor = card?.let { Color(it.rarity.accentHex.toInt(), true) } ?: accent

        g.font = Font(Font.SANS_SERIF, Font.BOLD, 32)
        g.color = rarityColor
        g.drawString("TOP ARTIST TRADING CARD", 76, 270)

        // Collectible foil card frame
        val fx = 100
        val fy = 330
        val fw = STORY_WIDTH - 200
        val fh = 1260
        g.paint = GradientPaint(fx.toFloat(), fy.toFloat(), Color(22, 24, 34, 235), (fx + fw).toFloat(), (fy + fh).toFloat(), Color(12, 12, 18, 245))
        g.fill(RoundRectangle2D.Double(fx.toDouble(), fy.toDouble(), fw.toDouble(), fh.toDouble(), 52.0, 52.0))
        g.paint = GradientPaint(fx.toFloat(), fy.toFloat(), rarityColor, (fx + fw).toFloat(), (fy + fh).toFloat(), accent2)
        g.stroke = BasicStroke(8f)
        g.draw(RoundRectangle2D.Double(fx.toDouble(), fy.toDouble(), fw.toDouble(), fh.toDouble(), 52.0, 52.0))

        drawPill(g, fx + 44, fy + 48, "#${card?.rank ?: 1} · ${card?.rarity?.label ?: "MYTHIC"}", withAlpha(rarityColor, 70), rarityColor, fg)

        g.font = Font(Font.MONOSPACED, Font.BOLD, 26)
        g.color = withAlpha(fg, 170)
        val serial = card?.serialCode ?: "AT26-01"
        val sw = g.fontMetrics.stringWidth(serial)
        g.drawString(serial, fx + fw - 44 - sw, fy + 90)

        drawRoundedArtwork(g, artwork, fx + 150, fy + 160, fw - 300, 48, rarityColor, card?.artist?.title ?: "A")

        val titleY = fy + 160 + (fw - 300) + 92
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 58)
        g.color = fg
        val artistName = ellipsize(g, card?.artist?.title ?: "Top Artist", fw - 96)
        val nw = g.fontMetrics.stringWidth(artistName)
        g.drawString(artistName, fx + (fw - nw) / 2, titleY)

        g.font = Font(Font.SANS_SERIF, Font.BOLD, 30)
        g.color = rarityColor
        val badge = card?.devotionBadge ?: ""
        val bw = g.fontMetrics.stringWidth(badge)
        g.drawString(badge, fx + (fw - bw) / 2, titleY + 52)

        val statY = titleY + 110
        val swBox = (fw - 112) / 3
        drawStatBox(g, fx + 36, statY, swBox, 180, "SHARE", "${card?.sharePercent ?: 0}%", "of year", rarityColor, fg)
        drawStatBox(g, fx + 56 + swBox, statY, swBox, 180, "TIME", WrappedEngine.formatDurationCompact(card?.artist?.listeningMs ?: 0L), "listened", accent2, fg)
        drawStatBox(g, fx + 76 + swBox * 2, statY, swBox, 180, "PLAYS", "${card?.artist?.playCount ?: 0}", "${card?.artist?.uniqueSongs ?: 0} songs", accent, fg)
    }

    private fun drawListeningPlaceSlide(g: Graphics2D, report: WrappedReport, fg: Color, accent: Color, accent2: Color) {
        val place = report.listeningPlace
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 32)
        g.color = accent2
        g.drawString("YOUR 2026 LISTENING PLACE", 76, 300)
        drawPill(g, 76, 354, place.regionTag, withAlpha(accent, 60), accent, fg)
        drawWrappedParagraph(g, place.name, 76, 510, STORY_WIDTH - 152, Font(Font.SANS_SERIF, Font.BOLD, 84), fg, 96)
        drawWrappedParagraph(g, place.description, 76, 760, STORY_WIDTH - 152, Font(Font.SANS_SERIF, Font.PLAIN, 36), withAlpha(fg, 215), 52)

        // 24-hour audio clock bars
        val chartX = 76
        val chartY = 1090
        val chartW = STORY_WIDTH - 152
        val chartH = 260
        val maxVal = report.hourlyBuckets.maxOfOrNull { it.listeningMs }?.coerceAtLeast(1L) ?: 1L
        val barW = chartW / 24
        report.hourlyBuckets.forEachIndexed { idx, bucket ->
            val ratio = (bucket.listeningMs.toFloat() / maxVal.toFloat()).coerceIn(0.06f, 1f)
            val bh = (chartH * ratio).toInt()
            val bx = chartX + idx * barW + 4
            val by = chartY + chartH - bh
            g.color = if (ratio > 0.72f) accent else withAlpha(accent2, 195)
            g.fill(RoundRectangle2D.Double(bx.toDouble(), by.toDouble(), (barW - 8).toDouble(), bh.toDouble(), 12.0, 12.0))
        }

        val boxW = (STORY_WIDTH - 176) / 2
        drawStatBox(g, 76, 1420, boxW, 210, "PEAK HOUR", place.peakHourLabel, place.peakTimeWindow, accent, fg)
        drawStatBox(g, 76 + boxW + 24, 1420, boxW, 210, "PEAK DAY", place.peakDayLabel, report.peakMonthLabel?.let { "Peak month: $it" } ?: "Weekly surge", accent2, fg)
    }

    private fun drawYearBookSlide(g: Graphics2D, report: WrappedReport, artwork: BufferedImage?, fg: Color, accent: Color, accent2: Color) {
        val book = report.yearBook
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 32)
        g.color = accent
        g.drawString("YOUR YEAR AS A BOOK", 76, 280)

        // Stylized hardcover book
        val bx = 170
        val by = 350
        val bw = STORY_WIDTH - 340
        val bh = 920
        g.paint = GradientPaint(bx.toFloat(), by.toFloat(), Color(book.coverPrimaryHex.toInt(), true), (bx + bw).toFloat(), (by + bh).toFloat(), Color(20, 16, 28))
        g.fill(RoundRectangle2D.Double(bx.toDouble(), by.toDouble(), bw.toDouble(), bh.toDouble(), 34.0, 34.0))
        g.color = Color(0, 0, 0, 85)
        g.fillRect(bx, by, 52, bh)
        g.color = withAlpha(fg, 90)
        g.stroke = BasicStroke(3f)
        g.draw(RoundRectangle2D.Double((bx + 24).toDouble(), (by + 24).toDouble(), (bw - 48).toDouble(), (bh - 48).toDouble(), 24.0, 24.0))

        g.font = Font(Font.MONOSPACED, Font.BOLD, 24)
        g.color = withAlpha(fg, 220)
        g.drawString(book.editionLabel, bx + 84, by + 94)

        drawWrappedParagraph(g, book.title, bx + 84, by + 210, bw - 140, Font(Font.SERIF, Font.BOLD, 74), fg, 86)
        drawWrappedParagraph(g, book.subtitle, bx + 84, by + 510, bw - 140, Font(Font.SANS_SERIF, Font.PLAIN, 30), withAlpha(fg, 215), 42)

        g.font = Font(Font.SANS_SERIF, Font.BOLD, 26)
        g.color = accent2
        g.drawString(ellipsize(g, book.chapterOne, bw - 140), bx + 84, by + 690)
        g.drawString(ellipsize(g, book.chapterTwo, bw - 140), bx + 84, by + 742)
        g.drawString(ellipsize(g, book.chapterThree, bw - 140), bx + 84, by + 794)

        report.topAlbum?.let { album ->
            drawStatBox(g, 76, 1340, STORY_WIDTH - 152, 230, "TOP ALBUM", album.title, "${album.subtitle} · ${WrappedEngine.formatDurationCompact(album.listeningMs)}", accent, fg)
        }
    }

    private fun drawRoundedArtwork(
        g: Graphics2D,
        artwork: BufferedImage?,
        x: Int,
        y: Int,
        size: Int,
        radius: Int,
        accent: Color,
        fallbackLabel: String,
    ) {
        val shape = RoundRectangle2D.Double(x.toDouble(), y.toDouble(), size.toDouble(), size.toDouble(), radius.toDouble(), radius.toDouble())
        val prevClip = g.clip
        g.clip = shape
        if (artwork != null) {
            val scale = maxOf(size.toDouble() / artwork.width, size.toDouble() / artwork.height)
            val dw = (artwork.width * scale).toInt()
            val dh = (artwork.height * scale).toInt()
            g.drawImage(artwork, x + (size - dw) / 2, y + (size - dh) / 2, dw, dh, null)
        } else {
            g.paint = GradientPaint(x.toFloat(), y.toFloat(), accent, (x + size).toFloat(), (y + size).toFloat(), Color(24, 24, 34))
            g.fill(shape)
            g.font = Font(Font.SANS_SERIF, Font.BOLD, size / 3)
            g.color = Color.WHITE
            val initials = fallbackLabel.trim().take(2).uppercase().ifBlank { "AT" }
            val iw = g.fontMetrics.stringWidth(initials)
            g.drawString(initials, x + (size - iw) / 2, y + (size + g.fontMetrics.ascent) / 2 - 12)
        }
        g.clip = prevClip
        g.color = Color(255, 255, 255, 70)
        g.stroke = BasicStroke(4f)
        g.draw(shape)
    }

    private fun drawPill(
        g: Graphics2D,
        x: Int,
        y: Int,
        text: String,
        fill: Color,
        stroke: Color,
        textColor: Color,
    ) {
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 24)
        val tw = g.fontMetrics.stringWidth(text)
        val w = tw + 52
        val h = 58
        val rect = RoundRectangle2D.Double(x.toDouble(), y.toDouble(), w.toDouble(), h.toDouble(), h.toDouble(), h.toDouble())
        g.color = fill
        g.fill(rect)
        g.color = stroke
        g.stroke = BasicStroke(2f)
        g.draw(rect)
        g.color = textColor
        g.drawString(text, x + 26, y + 38)
    }

    private fun drawStatBox(
        g: Graphics2D,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        label: String,
        value: String,
        sub: String,
        accent: Color,
        fg: Color,
    ) {
        val rect = RoundRectangle2D.Double(x.toDouble(), y.toDouble(), w.toDouble(), h.toDouble(), 32.0, 32.0)
        g.color = Color(14, 16, 22, 196)
        g.fill(rect)
        g.color = withAlpha(accent, 110)
        g.stroke = BasicStroke(2f)
        g.draw(rect)

        g.font = Font(Font.SANS_SERIF, Font.BOLD, 21)
        g.color = accent
        g.drawString(label, x + 28, y + 48)

        g.font = Font(Font.SANS_SERIF, Font.BOLD, 38)
        g.color = fg
        g.drawString(ellipsize(g, value, w - 56), x + 28, y + 108)

        g.font = Font(Font.SANS_SERIF, Font.PLAIN, 23)
        g.color = withAlpha(fg, 175)
        g.drawString(ellipsize(g, sub, w - 56), x + 28, y + 150)
    }

    private fun drawWrappedParagraph(
        g: Graphics2D,
        text: String,
        x: Int,
        startY: Int,
        maxWidth: Int,
        font: Font,
        color: Color,
        lineHeight: Int,
    ) {
        g.font = font
        g.color = color
        val fm = g.fontMetrics
        val words = text.split(" ")
        var line = StringBuilder()
        var y = startY
        for (word in words) {
            val candidate = if (line.isEmpty()) word else "$line $word"
            if (fm.stringWidth(candidate) > maxWidth && line.isNotEmpty()) {
                g.drawString(line.toString(), x, y)
                y += lineHeight
                line = StringBuilder(word)
            } else {
                line = StringBuilder(candidate)
            }
        }
        if (line.isNotEmpty()) {
            g.drawString(line.toString(), x, y)
        }
    }

    private fun ellipsize(g: Graphics2D, text: String, maxWidth: Int): String {
        val fm = g.fontMetrics
        if (fm.stringWidth(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && fm.stringWidth(text.substring(0, end) + "…") > maxWidth) {
            end--
        }
        return text.substring(0, end) + "…"
    }

    private fun withAlpha(color: Color, alpha: Int): Color =
        Color(color.red, color.green, color.blue, alpha.coerceIn(0, 255))
}
