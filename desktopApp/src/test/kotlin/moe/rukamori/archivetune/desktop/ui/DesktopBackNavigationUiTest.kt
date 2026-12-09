package moe.rukamori.archivetune.desktop.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import java.nio.file.Files
import java.util.logging.Logger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import moe.rukamori.archivetune.desktop.platform.AppPaths
import moe.rukamori.archivetune.desktop.platform.DesktopBrowseRepository
import moe.rukamori.archivetune.desktop.platform.DesktopBrowseRoute
import moe.rukamori.archivetune.desktop.platform.DesktopPodcastBackend
import moe.rukamori.archivetune.desktop.platform.DesktopPodcastRepository
import moe.rukamori.archivetune.desktop.platform.DesktopRemotePodcastLibrary
import moe.rukamori.archivetune.desktop.state.DesktopDestination
import moe.rukamori.archivetune.desktop.state.DesktopNavigator
import moe.rukamori.archivetune.desktop.state.DesktopPage
import moe.rukamori.archivetune.desktop.state.DesktopThemePreference
import moe.rukamori.archivetune.innertube.ArchiveTuneJvmClient
import moe.rukamori.archivetune.innertube.cache.DesktopResourceCoordinator
import moe.rukamori.archivetune.innertube.models.PodcastItem
import moe.rukamori.archivetune.innertube.models.YTItem
import moe.rukamori.archivetune.innertube.pages.PodcastPage

@OptIn(ExperimentalComposeUiApi::class)
class DesktopBackNavigationUiTest {
    @Test
    fun `clicking top bar back and forward arrows in desktop app always returns to exact last page`() {
        val tempRoot = Files.createTempDirectory("archivetune-nav-ui-test")
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val coordinator = DesktopResourceCoordinator(cacheDirectory = tempRoot.resolve("resource-cache"))
        val podcastLoads = mutableListOf<String>()
        val podcastBackend = FakePodcastBackend(podcastLoads)
        val browseRepository = DesktopBrowseRepository(
            backend = ArchiveTuneJvmClient(cacheDirectory = tempRoot.resolve("yt-cache").toFile()),
            coordinator = coordinator,
            accountScopeProvider = { "test-account" },
            maxPages = 2,
        )
        val podcastRepository = DesktopPodcastRepository(
            backend = podcastBackend,
            coordinator = coordinator,
            scope = testScope,
            accountScopeProvider = { "test-account" },
        )
        val navigator = DesktopNavigator(DesktopDestination.HOME)
        val browse = DesktopBrowseController(
            repository = browseRepository,
            podcasts = podcastRepository,
            navigator = navigator,
        )
        val paths = AppPaths(
            config = tempRoot.resolve("config"),
            data = tempRoot.resolve("data"),
            database = tempRoot.resolve("database"),
            cache = tempRoot.resolve("cache"),
            logs = tempRoot.resolve("logs"),
            downloads = tempRoot.resolve("downloads"),
        )
        var showLyrics by mutableStateOf(false)
        var currentVisibleLabel = ""

        val scene = ImageComposeScene(width = 1280, height = 800) {
            ArchiveTuneDesktopApp(
                paths = paths,
                logger = Logger.getLogger("DesktopBackNavigationUiTest"),
                initialDestination = DesktopDestination.HOME,
                initialThemePreference = DesktopThemePreference.DARK,
                onShellStateChanged = { _, _, _ -> },
                navigator = navigator,
                immersiveContent = if (showLyrics) {
                    { modifier, _ ->
                        currentVisibleLabel = "IMMERSIVE:LYRICS"
                        Text("Immersive Lyrics", modifier = modifier)
                    }
                } else {
                    null
                },
                onDismissImmersive = { showLyrics = false },
                content = { contentState, modifier ->
                    val scope = rememberCoroutineScope()
                    LaunchedEffect(browse.navigator.revision) {
                        browse.syncToCurrentPage(scope)
                    }
                    val activeRoute = browse.navigator.currentDetailRoute
                    val detail = browse.detailFor(activeRoute)
                    currentVisibleLabel = when {
                        detail is Detail.Podcast -> "DETAIL:${detail.page.podcast.title}"
                        activeRoute != null -> "RELOADING:${activeRoute.cacheId}"
                        else -> "TAB:${contentState.destination.name}"
                    }
                    Column(modifier.fillMaxSize()) {
                        Text(currentVisibleLabel)
                        Button(onClick = { browse.openPodcast("pod-1", scope) }) { Text("Open Podcast 1") }
                        Button(onClick = { browse.openPodcast("pod-2", scope) }) { Text("Open Podcast 2") }
                        Button(onClick = { browse.openPodcast("pod-3", scope) }) { Text("Open Podcast 3") }
                        Button(onClick = { contentState.setSearchQuery("lofi") }) { Text("Type Search Query") }
                    }
                },
                playerContent = {
                    val scope = rememberCoroutineScope()
                    Button(onClick = { browse.openPodcast("pod-mini", scope) }) { Text("Open From Mini Player") }
                },
            )
        }

        try {
            scene.pump()
            assertEquals("TAB:HOME", currentVisibleLabel)
            assertNull(scene.findNodeByContentDescription("Back"))

            // 1. Home -> Podcast 1 -> Library -> Podcast 2 -> Home (must show Home root, NOT stale Podcast 1!)
            scene.clickText("Open Podcast 1")
            assertEquals("DETAIL:Podcast pod-1", currentVisibleLabel)
            assertNotNull(scene.findNodeByContentDescription("Back"))

            scene.clickText("Library")
            assertEquals("TAB:LIBRARY", currentVisibleLabel)

            scene.clickText("Open Podcast 2")
            assertEquals("DETAIL:Podcast pod-2", currentVisibleLabel)

            scene.clickText("Home")
            assertEquals("TAB:HOME", currentVisibleLabel)
            assertEquals(DesktopPage(DesktopDestination.HOME, null), navigator.currentPage)

            // 2. Press top-bar Back arrow repeatedly: must step through exact chronological pages.
            scene.clickContentDescription("Back")
            assertEquals("DETAIL:Podcast pod-2", currentVisibleLabel)
            assertEquals(DesktopPage(DesktopDestination.LIBRARY, DesktopBrowseRoute.Podcast("pod-2")), navigator.currentPage)

            scene.clickContentDescription("Back")
            assertEquals("TAB:LIBRARY", currentVisibleLabel)

            scene.clickContentDescription("Back")
            assertEquals("DETAIL:Podcast pod-1", currentVisibleLabel)
            assertEquals(DesktopPage(DesktopDestination.HOME, DesktopBrowseRoute.Podcast("pod-1")), navigator.currentPage)

            scene.clickContentDescription("Back")
            assertEquals("TAB:HOME", currentVisibleLabel)
            assertNull(scene.findNodeByContentDescription("Back"))
            assertNotNull(scene.findNodeByContentDescription("Forward"))

            // 3. Press top-bar Forward arrow repeatedly: restores detail pages and tabs in order.
            scene.clickContentDescription("Forward")
            assertEquals("DETAIL:Podcast pod-1", currentVisibleLabel)

            scene.clickContentDescription("Forward")
            assertEquals("TAB:LIBRARY", currentVisibleLabel)

            scene.clickContentDescription("Forward")
            assertEquals("DETAIL:Podcast pod-2", currentVisibleLabel)

            scene.clickContentDescription("Forward")
            assertEquals("TAB:HOME", currentVisibleLabel)
            assertNull(scene.findNodeByContentDescription("Forward"))

            // 4. Clicking the active sidebar tab ("Home") from a detail page returns to Home root.
            scene.clickText("Open Podcast 1")
            assertEquals("DETAIL:Podcast pod-1", currentVisibleLabel)
            scene.clickText("Home")
            assertEquals("TAB:HOME", currentVisibleLabel)
            scene.clickContentDescription("Back")
            assertEquals("DETAIL:Podcast pod-1", currentVisibleLabel)

            // 5. Typing a search query while on a detail page shows Search results, and Back returns to that detail.
            scene.clickText("Type Search Query")
            assertEquals("TAB:SEARCH", currentVisibleLabel)
            scene.clickContentDescription("Back")
            assertEquals("DETAIL:Podcast pod-1", currentVisibleLabel)

            // 6. Opening a detail from Mini Player while on Settings returns to Settings on Back.
            scene.clickText("Settings")
            assertEquals("TAB:SETTINGS", currentVisibleLabel)
            scene.clickText("Open From Mini Player")
            assertEquals("DETAIL:Podcast pod-mini", currentVisibleLabel)
            scene.clickContentDescription("Back")
            assertEquals("TAB:SETTINGS", currentVisibleLabel)

            // 7. Immersive Lyrics back button dismisses Lyrics first, then next Back goes to prior page.
            scene.clickText("Open Podcast 1")
            assertEquals("DETAIL:Podcast pod-1", currentVisibleLabel)
            showLyrics = true
            scene.pump()
            assertEquals("IMMERSIVE:LYRICS", currentVisibleLabel)
            scene.clickContentDescription("Close lyrics")
            assertEquals("DETAIL:Podcast pod-1", currentVisibleLabel)
            scene.clickContentDescription("Back")
            assertEquals("TAB:SETTINGS", currentVisibleLabel)

            // 8. LRU cache eviction (maxPages = 2): open pod-1 -> pod-2 -> pod-3 (evicts pod-1),
            // then press Back twice -> pod-1 MUST reload instead of being skipped!
            podcastLoads.clear()
            scene.clickText("Open Podcast 1")
            scene.clickText("Open Podcast 2")
            scene.clickText("Open Podcast 3")
            assertEquals("DETAIL:Podcast pod-3", currentVisibleLabel)

            scene.clickContentDescription("Back")
            assertEquals("DETAIL:Podcast pod-2", currentVisibleLabel)

            scene.clickContentDescription("Back")
            assertEquals("DETAIL:Podcast pod-1", currentVisibleLabel)
            assertTrue(
                podcastLoads.count { it == "pod-1" } >= 1,
                "Expected evicted pod-1 route to be reloaded on Back instead of skipped",
            )
        } finally {
            scene.close()
            testScope.cancel()
            tempRoot.toFile().deleteRecursively()
        }
    }

    private fun ImageComposeScene.pump(frames: Int = 6) {
        var nanoTime = System.nanoTime()
        repeat(frames) {
            render(nanoTime)
            nanoTime += 16_000_000L
        }
    }

    private fun ImageComposeScene.clickText(label: String) {
        val node = findNodeByText(label) ?: error("Could not find UI node with text '$label'")
        clickNode(node)
    }

    private fun ImageComposeScene.clickContentDescription(description: String) {
        val node = findNodeByContentDescription(description)
            ?: error("Could not find UI node with contentDescription '$description'")
        clickNode(node)
    }

    private fun ImageComposeScene.clickNode(node: SemanticsNode) {
        val center = Offset(
            x = (node.boundsInRoot.left + node.boundsInRoot.right) / 2f,
            y = (node.boundsInRoot.top + node.boundsInRoot.bottom) / 2f,
        )
        sendPointerEvent(PointerEventType.Press, center)
        pump(2)
        sendPointerEvent(PointerEventType.Release, center)
        pump(8)
    }

    private fun ImageComposeScene.findNodeByText(text: String): SemanticsNode? =
        allSemanticsNodes().firstOrNull { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true
        }

    private fun ImageComposeScene.findNodeByContentDescription(description: String): SemanticsNode? =
        allSemanticsNodes().firstOrNull { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it == description } == true
        }

    private fun ImageComposeScene.allSemanticsNodes(): List<SemanticsNode> {
        val result = mutableListOf<SemanticsNode>()
        fun visit(node: SemanticsNode) {
            result += node
            node.children.forEach(::visit)
        }
        semanticsOwners.forEach { owner -> visit(owner.unmergedRootSemanticsNode) }
        return result
    }

    private class FakePodcastBackend(
        private val loadLog: MutableList<String>,
    ) : DesktopPodcastBackend {
        override suspend fun podcast(browseId: String): Result<PodcastPage> {
            loadLog += browseId
            return Result.success(
                PodcastPage(
                    podcast = PodcastItem(
                        browseId = browseId,
                        playlistId = browseId,
                        title = "Podcast $browseId",
                        author = null,
                        thumbnail = null,
                    ),
                    description = null,
                    episodes = emptyList(),
                    continuation = null,
                    isSaved = false,
                ),
            )
        }

        override suspend fun continuation(token: String): Result<PodcastPage.Continuation> =
            Result.success(PodcastPage.Continuation(emptyList(), null))

        override suspend fun search(query: String): Result<List<YTItem>> =
            Result.success(emptyList())

        override suspend fun savedLibrary(): Result<DesktopRemotePodcastLibrary> =
            Result.success(DesktopRemotePodcastLibrary(emptyList(), emptyList()))

        override suspend fun setPodcastSaved(playlistId: String, saved: Boolean): Result<Unit> =
            Result.success(Unit)

        override suspend fun setEpisodeSaved(episodeId: String, saved: Boolean): Result<Unit> =
            Result.success(Unit)
    }
}
