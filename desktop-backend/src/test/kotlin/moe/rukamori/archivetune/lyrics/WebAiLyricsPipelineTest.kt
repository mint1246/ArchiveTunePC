/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.lyrics

import kotlinx.coroutines.runBlocking
import moe.rukamori.archivetune.curlimpersonate.CurlImpersonateClient
import moe.rukamori.archivetune.desktop.platform.DesktopModelBundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

class WebAiLyricsPipelineTest {
    @Test
    fun qualityScorerFlagsWrongSongDurationAndTitleMismatch() {
        val request = LyricsRequest(
            title = "Can U Be",
            artist = "Kanye West",
            durationSeconds = 210, // 3:30
        )
        val wrongSongDuration = LyricsDocument(
            providerId = "lrclib",
            providerName = "LRCLIB",
            text = """
                [00:15.00] It'll be a long time before you ever see me again
                [01:20.00] Never see me again, never see me again
                [04:30.00] Don't worry about me, don't worry about me
                [08:50.00] Before you ever see me again
            """.trimIndent(),
            format = LyricsFormat.LRC,
        )
        val durationAssessment = LyricsResultQualityScorer.assess(request, wrongSongDuration)
        assertEquals(LyricsMatchQuality.LOW, durationAssessment.quality)

        val wrongSongTag = LyricsDocument(
            providerId = "lrclib",
            providerName = "LRCLIB",
            text = """
                [ti:Never See Me Again]
                [ar:Kanye West]
                [00:10.00] Line one of a totally different song here
                [00:20.00] Line two of a totally different song here
                [00:30.00] Line three of a totally different song here
                [00:40.00] Line four of a totally different song here
            """.trimIndent(),
            format = LyricsFormat.LRC,
        )
        assertEquals(LyricsMatchQuality.LOW, LyricsResultQualityScorer.assess(request, wrongSongTag).quality)
    }

    @Test
    fun qualityScorerFlagsHebrewTitleWithUnrelatedEnglishLyrics() {
        val request = LyricsRequest(
            title = "אני כנראה לא אשנה את העולם",
            artist = "קורדרוי",
            durationSeconds = 200,
        )
        val wrongEnglish = LyricsDocument(
            providerId = "lrclib",
            providerName = "LRCLIB",
            text = """
                [00:10.00] Walking down the highway in the pouring rain
                [00:25.00] Trying to forget about the summer pain
                [00:45.00] Every single mile feels the exact same
                [01:10.00] Calling out into the night your name
            """.trimIndent(),
            format = LyricsFormat.LRC,
        )
        assertEquals(LyricsMatchQuality.LOW, LyricsResultQualityScorer.assess(request, wrongEnglish).quality)
    }

    @Test
    fun qualityScorerRatesWordSyncedTtmlRapTrackAsHigh() {
        val request = LyricsRequest(title = "Famous", artist = "Kanye West", durationSeconds = 196)
        val body = (0 until 65).joinToString("\n") { lineIdx ->
            val start = lineIdx * 2.8
            val words = (0 until 9).joinToString(" ") { w ->
                val ws = start + w * 0.28
                """<span begin="${"%.2f".format(java.util.Locale.US, ws)}s" end="${"%.2f".format(java.util.Locale.US, ws + 0.25)}s">word$w</span>"""
            }
            """<p begin="${"%.2f".format(java.util.Locale.US, start)}s" end="${"%.2f".format(java.util.Locale.US, start + 2.6)}s">$words</p>"""
        }
        val ttml = "<tt xmlns=\"http://www.w3.org/ns/ttml\"><body><div>$body</div></body></tt>"
        val doc = LyricsDocument(providerId = "unison", providerName = "Unison", text = ttml, format = LyricsFormat.TTML)
        val assessment = LyricsResultQualityScorer.assess(request, doc)
        assertEquals(LyricsMatchQuality.HIGH, assessment.quality)
    }

    @Test
    fun qualityGateSkipsAiWhenStandardProviderReturnsGoodMatch() = runBlocking {
        val aiCalls = AtomicInteger(0)
        val client = JvmLyricsClient(
            providers = listOf(
                NamedLyricsProvider(
                    id = "lrclib",
                    name = "LRCLIB",
                    provider = JvmLyricsProvider {
                        """
                        [00:10.00] First line of the right song right here
                        [00:40.00] Second line of the right song right here
                        [01:20.00] Third line of the right song right here
                        [02:30.00] Fourth line of the right song right here
                        """.trimIndent()
                    },
                ),
                NamedLyricsProvider(
                    id = BuiltInLyricsProviders.WEB_AI,
                    name = "Web Search + AI",
                    aiFallbackOnly = true,
                    provider = JvmLyricsProvider {
                        aiCalls.incrementAndGet()
                        "AI extracted lyrics line 1\nline 2\nline 3\nline 4"
                    },
                ),
            ),
        )

        val results = client.searchLyricsWithQualityGate(
            LyricsRequest(title = "Right Song", artist = "Right Artist", durationSeconds = 180),
        )
        assertEquals(0, aiCalls.get())
        assertEquals(LyricsProviderSearchStatus.FOUND, results[0].status)
        assertEquals(LyricsMatchQuality.HIGH, results[0].quality)
        assertEquals(LyricsProviderSearchStatus.ON_DEMAND, results[1].status)

        // Still selectable / runnable on demand whenever requested explicitly!
        val manual = client.searchLyrics(
            LyricsRequest(title = "Right Song", artist = "Right Artist", durationSeconds = 180),
            providerIds = listOf(BuiltInLyricsProviders.WEB_AI),
        )
        assertEquals(1, aiCalls.get())
        assertEquals(LyricsProviderSearchStatus.FOUND, manual.single().status)
    }

    @Test
    fun qualityGateRunsAiWhenStandardProviderReturnsLowQualityMismatch() = runBlocking {
        val aiCalls = AtomicInteger(0)
        val client = JvmLyricsClient(
            providers = listOf(
                NamedLyricsProvider(
                    id = "lrclib",
                    name = "LRCLIB",
                    provider = JvmLyricsProvider {
                        """
                        [ti:Never See Me Again]
                        [ar:Kanye West]
                        [00:10.00] Never see me again line one of wrong song
                        [02:00.00] Never see me again line two of wrong song
                        [05:00.00] Never see me again line three of wrong song
                        [08:40.00] Never see me again line four of wrong song
                        """.trimIndent()
                    },
                ),
                NamedLyricsProvider(
                    id = BuiltInLyricsProviders.WEB_AI,
                    name = "Web Search + AI",
                    aiFallbackOnly = true,
                    provider = JvmLyricsProvider {
                        aiCalls.incrementAndGet()
                        "Real Can U Be verse one\nCaught a wave in Kenya\nReal Can U Be chorus line\nReal Can U Be outro line"
                    },
                ),
            ),
        )

        val results = client.searchLyricsWithQualityGate(
            LyricsRequest(title = "Can U Be", artist = "Kanye West", durationSeconds = 210),
        )
        assertEquals(1, aiCalls.get())
        assertEquals(LyricsMatchQuality.LOW, results[0].quality)
        assertEquals(LyricsProviderSearchStatus.FOUND, results[1].status)
        assertTrue(results[1].document!!.text.contains("Real Can U Be"))
    }

    @Test
    fun localizedDdgQueryAndHtmlBlocksWorkForHebrewAndJapanese() {
        assertEquals("קורדרוי נמשים מילים לשיר", DuckDuckGoLyricsSearchClient.buildLocalizedQuery("קורדרוי", "נמשים"))
        assertEquals("ヨルシカ ただ君に晴れ 歌詞", DuckDuckGoLyricsSearchClient.buildLocalizedQuery("ヨルシカ", "ただ君に晴れ"))
        assertEquals("Kanye West Can U Be lyrics", DuckDuckGoLyricsSearchClient.buildLocalizedQuery("Kanye West", "Can U Be"))

        val ddgHtml = """
            <html><body>
              <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3D123">Video</a>
              <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fgenius.com%2FKanye-west-can-u-be-lyrics">Kanye West - Can U Be Lyrics | Genius</a>
            </body></html>
        """.trimIndent()
        val hits = DuckDuckGoLyricsSearchClient.parseDdgHtmlResults(ddgHtml)
        assertEquals(1, hits.size)
        assertEquals("https://genius.com/Kanye-west-can-u-be-lyrics", hits.first().url)

        val samplePage = """
            <html dir="rtl"><head><title>קורדרוי - נמשים | מילים לשיר</title></head>
            <body>
              <nav><a href="/">דף הבית</a></nav>
              <main>
                <h1>נמשים</h1>
                <!-- comment should be ignored -->
                <h2>מילים לשיר</h2>
                <div class="lyrics">שורה ראשונה בשיר העברי<br>שורה שנייה בשיר העברי<br>שורה ראשונה בשיר העברי<br>שורה רביעית לסיום הבית</div>
              </main>
            </body></html>
        """.trimIndent()
        val extracted = HtmlLyricsBlocks.extract(samplePage, "https://example.co.il/song/1")
        assertEquals("example.co.il", extracted.urlHost)
        assertTrue(extracted.blocks.any { it.text.contains("שורה ראשונה בשיר העברי") && it.lineCount == 4 })
        assertFalse(extracted.blocks.any { it.text.contains("comment should be ignored") })
    }

    @Test
    fun lineLevelModelPredictionsExcludeEmbeddedCreditsWithoutRegexes() = runBlocking {
        val tmpCache = Files.createTempDirectory("at-webai-line-test")
        try {
            val html = """
                <html dir="rtl"><head><title>קורדרוי - אתה כבר לא המלך יותר | מילים לשיר</title></head>
                <body><main><div class="lyrics">
                מילים: קורדרוי<br>
                לחן: קורדרוי<br>
                אתה כבר לא המלך יותר<br>
                יושב לבד על הכיסא שלך<br>
                כל העיר כבר שכחה ממך<br>
                ואין לך למי לספר<br>
                כל הזכויות שמורות לאקו"ם
                </div></main></body></html>
            """.trimIndent()

            val fakeSearch = object : DuckDuckGoLyricsSearchClient(clientProvider = { error("not used") }) {
                override suspend fun search(request: LyricsRequest, maxResults: Int): List<WebSearchHit> =
                    listOf(WebSearchHit(title = "קורדרוי - אתה כבר לא המלך יותר", url = "https://example.co.il/song/king", host = "example.co.il"))

                override suspend fun fetchHtml(url: String): Pair<String, String> = url to html
            }

            // Simulate v3 line-level token classifier output: credit & copyright lines = 0, real lyrics = 1
            val lineClassifier = LyricsBlockClassifier { inputs ->
                inputs.map { input ->
                    val body = input.substringAfter("Block:\n")
                    val lines = body.lineSequence().map(String::trim).filter(String::isNotEmpty).map { ln ->
                        val isNonLyric = ln.startsWith("מילים:") || ln.startsWith("לחן:") || ln.contains("זכויות")
                        if (isNonLyric) {
                            LineClassificationScore(ln, notLyrics = 0.99, originalLyrics = 0.01, altLyrics = 0.0, label = 0)
                        } else {
                            LineClassificationScore(ln, notLyrics = 0.01, originalLyrics = 0.98, altLyrics = 0.01, label = 1)
                        }
                    }.toList()
                    BlockClassificationScore(0.05, 0.94, 0.01, 1, lines = lines)
                }
            }

            val extractor = WebAiLyricsExtractor(
                searchClient = fakeSearch,
                cacheDirectory = tmpCache,
                classifier = lineClassifier,
            )
            val result = extractor.fetchLyrics(LyricsRequest(title = "אתה כבר לא המלך יותר", artist = "קורדרוי"))
            assertTrue(result.contains("אתה כבר לא המלך יותר"))
            assertTrue(result.contains("ואין לך למי לספר"))
            assertFalse(result.contains("מילים:"))
            assertFalse(result.contains("לחן:"))
            assertFalse(result.contains("זכויות"))
        } finally {
            tmpCache.toFile().deleteRecursively()
        }
    }

    @Test
    fun miniJevTwoHopNavigationFollowsBandcampArtistToAlbumToTrack() = runBlocking {
        val tmpCache = Files.createTempDirectory("at-webai-minijev-test")
        try {
            val pages = mapOf(
                "https://corduroyband1111.bandcamp.com/" to """
                    <html><head><title>Music | קורדרוי</title></head><body>
                      <a href="/merch">Merch</a>
                      <a href="/album/--2">קורדרוי</a>
                    </body></html>
                """.trimIndent(),
                "https://corduroyband1111.bandcamp.com/album/--2" to """
                    <html><head><title>קורדרוי | קורדרוי</title></head><body>
                      <a href="/track/--1">פאנק</a>
                      <a href="/track/--4">אתה כבר לא המלך יותר</a>
                    </body></html>
                """.trimIndent(),
                "https://corduroyband1111.bandcamp.com/track/--4" to """
                    <html><head><title>אתה כבר לא המלך יותר | קורדרוי</title></head><body>
                      <div class="tralbumData lyricsText">
                        אתה כבר לא המלך יותר<br>
                        יושב לבד על הכיסא שלך<br>
                        כל העיר כבר שכחה ממך<br>
                        ואין לך למי לספר יותר
                      </div>
                    </body></html>
                """.trimIndent(),
            )
            val fetchedUrls = mutableListOf<String>()
            val fakeSearch = object : DuckDuckGoLyricsSearchClient(clientProvider = { error("not used") }) {
                override suspend fun search(request: LyricsRequest, maxResults: Int): List<WebSearchHit> =
                    listOf(
                        WebSearchHit(
                            title = "Music | קורדרוי",
                            url = "https://corduroyband1111.bandcamp.com/",
                            host = "corduroyband1111.bandcamp.com",
                            isHubPage = true,
                        ),
                    )

                override suspend fun fetchHtml(url: String): Pair<String, String> {
                    fetchedUrls += url
                    return url to (pages[url] ?: "<html><body>empty</body></html>")
                }
            }

            val fakeLinkScorer = LyricsLinkScorer { _, _, _, _, links ->
                links.map { lk ->
                    when {
                        lk.href.endsWith("/track/--4") -> LinkDecisionScore(0.01, 0.01, 0.98, 2)
                        lk.href.endsWith("/album/--2") -> LinkDecisionScore(0.02, 0.97, 0.01, 1)
                        else -> LinkDecisionScore(0.98, 0.01, 0.01, 0)
                    }
                }
            }

            val lineClassifier = LyricsBlockClassifier { inputs ->
                inputs.map { input ->
                    val body = input.substringAfter("Block:\n")
                    val lines = body.lineSequence().map(String::trim).filter(String::isNotEmpty).map { ln ->
                        if (ln.contains("אתה") || ln.contains("יושב") || ln.contains("העיר") || ln.contains("לספר")) {
                            LineClassificationScore(ln, 0.01, 0.98, 0.01, 1)
                        } else {
                            LineClassificationScore(ln, 0.98, 0.01, 0.01, 0)
                        }
                    }.toList()
                    val isLyrics = lines.count { it.label == 1 } >= 3
                    BlockClassificationScore(if (isLyrics) 0.02 else 0.98, if (isLyrics) 0.97 else 0.01, 0.01, if (isLyrics) 1 else 0, lines = lines)
                }
            }

            val extractor = WebAiLyricsExtractor(
                searchClient = fakeSearch,
                cacheDirectory = tmpCache,
                classifier = lineClassifier,
                linkScorer = fakeLinkScorer,
            )
            val lyrics = extractor.fetchLyrics(LyricsRequest(title = "אתה כבר לא המלך יותר", artist = "קורדרוי"))
            assertTrue("Expected 2-hop Bandcamp lyrics, got: $lyrics", lyrics.contains("ואין לך למי לספר יותר"))
            assertEquals(
                listOf(
                    "https://corduroyband1111.bandcamp.com/",
                    "https://corduroyband1111.bandcamp.com/album/--2",
                    "https://corduroyband1111.bandcamp.com/track/--4",
                ),
                fetchedUrls,
            )
        } finally {
            tmpCache.toFile().deleteRecursively()
        }
    }

    @Test
    fun liveEndToEndDdgCurlImpersonateAndMmbertRunner() = runBlocking {
        if (!java.lang.Boolean.getBoolean("archivetune.webAi.liveTest")) return@runBlocking
        val modelPath = Path.of(requireNotNull(System.getenv("ARCHIVETUNE_LYRICS_MODEL")) { "ARCHIVETUNE_LYRICS_MODEL not set" })
        val tokenizerPath = Path.of(requireNotNull(System.getenv("ARCHIVETUNE_LYRICS_TOKENIZER")) { "ARCHIVETUNE_LYRICS_TOKENIZER not set" })
        val linkModelPath = System.getenv("ARCHIVETUNE_LINK_SCORER_MODEL")?.takeIf { it.isNotBlank() }?.let(Path::of)
        val tmpCache = Files.createTempDirectory("at-webai-live")
        try {
            CurlImpersonateClient(maxPoolSize = 3).use { curl ->
                val searchClient = DuckDuckGoLyricsSearchClient(clientProvider = { curl })
                val linkScorer = linkModelPath?.let { path ->
                    WebAiLyricsExtractor.createRunnerLinkScorer(
                        modelDirectory = tmpCache,
                        cacheDirectory = tmpCache,
                        manifestUrl = "https://unused.invalid/manifest.json",
                        bundleProvider = { DesktopModelBundle(model = path) },
                    )
                }
                val extractor = WebAiLyricsExtractor(
                    searchClient = searchClient,
                    cacheDirectory = tmpCache,
                    classifier = WebAiLyricsExtractor.createRunnerClassifier(
                        modelDirectory = tmpCache,
                        cacheDirectory = tmpCache,
                        manifestUrl = "https://unused.invalid/manifest.json",
                        bundleProvider = { DesktopModelBundle(model = modelPath, assets = mapOf("tokenizer" to tokenizerPath)) },
                    ),
                    linkScorer = linkScorer,
                )

                val kanyeReq = LyricsRequest(title = "Can U Be", artist = "Kanye West", durationSeconds = 210)
                val t0 = System.currentTimeMillis()
                val kanyeHits = searchClient.search(kanyeReq, maxResults = 8)
                println("=== LIVE HITS (Can U Be, ${System.currentTimeMillis() - t0}ms) ===\n" + kanyeHits.joinToString("\n") { "  ${it.host} (hub=${it.isHubPage}) | ${it.title} | ${it.url}" })
                val kanye = extractor.fetchLyrics(kanyeReq)
                println("=== LIVE EXTRACTED (Can U Be, total ${System.currentTimeMillis() - t0}ms) ===\n${kanye.take(300)}\n")

                val shaharReq = LyricsRequest(title = "שחר הלל ושירו - לבד במדבר", artist = "שחר הלל גור", durationSeconds = 193)
                val t1 = System.currentTimeMillis()
                val shaharHits = searchClient.search(shaharReq, maxResults = 8)
                println("=== LIVE HITS (לבד במדבר, ${System.currentTimeMillis() - t1}ms) ===\n" + shaharHits.joinToString("\n") { "  ${it.host} (hub=${it.isHubPage}) | ${it.title} | ${it.url}" })
                val shahar = extractor.fetchLyrics(shaharReq)
                println("=== LIVE EXTRACTED (לבד במדבר, total ${System.currentTimeMillis() - t1}ms) ===\n${shahar.take(400)}\n")

                val kingReq = LyricsRequest(title = "אתה כבר לא המלך", artist = "קורדרוי", durationSeconds = 144)
                val t2 = System.currentTimeMillis()
                val kingHits = searchClient.search(kingReq, maxResults = 8)
                println("=== LIVE HITS (אתה כבר לא המלך, ${System.currentTimeMillis() - t2}ms) ===\n" + kingHits.joinToString("\n") { "  ${it.host} (hub=${it.isHubPage}) | ${it.title} | ${it.url}" })
                val king = extractor.fetchLyrics(kingReq)
                println("=== LIVE EXTRACTED (אתה כבר לא המלך, total ${System.currentTimeMillis() - t2}ms) ===\n${king.take(400)}\n")

                val worldReq = LyricsRequest(title = "אני כנראה לא אשנה את העולם", artist = "Corduroy", durationSeconds = 167)
                val t3 = System.currentTimeMillis()
                val worldHits = searchClient.search(worldReq, maxResults = 8)
                println("=== LIVE HITS (אני כנראה לא אשנה את העולם, ${System.currentTimeMillis() - t3}ms) ===\n" + worldHits.joinToString("\n") { "  ${it.host} (hub=${it.isHubPage}) | ${it.title} | ${it.url}" })
                val world = extractor.fetchLyrics(worldReq)
                println("=== LIVE EXTRACTED (אני כנראה לא אשנה את העולם, total ${System.currentTimeMillis() - t3}ms) ===\n${world.take(400)}\n")

                val minivanReq = LyricsRequest(title = "מיניוואן", artist = "Yuvi", durationSeconds = 175)
                val t4 = System.currentTimeMillis()
                val minivan = extractor.fetchLyrics(minivanReq)
                val minivanLines = minivan.lineSequence().filter { it.isNotBlank() }.count()
                println("=== LIVE EXTRACTED (Yuvi - מיניוואן, lines=$minivanLines, total ${System.currentTimeMillis() - t4}ms) ===\n${minivan.take(400)}\n")

                assertTrue("Expected non-empty extracted lyrics for Kanye West - Can U Be", kanye.length >= 60)
                assertTrue("Expected real lyrics for שחר הלל ושירו - לבד במדבר, got: $shahar", shahar.length >= 60 && !shahar.contains("חד גדיא"))
                assertTrue("Expected real lyrics for קורדרוי - אתה כבר לא המלך, got: $king", king.contains("שיקרת") || king.contains("המלך"))
                assertTrue("Expected real lyrics for Corduroy - אני כנראה לא אשנה את העולם, got: $world", world.contains("אני כנראה לא אשנה את העולם"))
                assertFalse("Should not leak neighboring album track lyrics", world.contains("פגי התאבדה הלילה"))
                assertTrue("Expected full Yuvi - מיניוואן lyrics (>=55 lines), got $minivanLines lines", minivanLines >= 55)
            }
        } finally {
            tmpCache.toFile().deleteRecursively()
        }
    }

    @Test
    fun formatLineWindows_enforcesLineAndCharBudgetsForMmbertV4() {
        val longLines = (1..24).map { i -> "Line $i with a typical rap verse length of about fifty characters" }
        val block = HtmlTextBlock(
            index = 0,
            text = longLines.joinToString("\n"),
            prevHeading = "-",
            tag = "div",
            lineCount = longLines.size,
            avgLineWidth = 58.0,
            linkRatio = 0.0,
            dupLineRatio = 0.0,
            charCount = longLines.sumOf { it.length + 1 },
        )
        val windows = HtmlLyricsBlocks.formatLineWindows(
            artist = "Yuvi",
            title = "מיניוואן",
            pageTitle = "Yuvi – Minivan Lyrics",
            urlHost = "genius.com",
            block = block,
        )
        assertTrue("Expected multiple char-bounded windows, got ${windows.size}", windows.size >= 4)
        val reconstructed = mutableListOf<String>()
        for (w in windows) {
            val body = w.substringAfter("Block:\n")
            val wLines = body.lines()
            assertTrue("Window exceeded 8 lines: ${wLines.size}", wLines.size <= 8)
            assertTrue("Window exceeded 360 chars: ${body.length}", body.length <= 360)
            reconstructed += wLines
        }
        assertEquals(longLines, reconstructed)
    }
}
