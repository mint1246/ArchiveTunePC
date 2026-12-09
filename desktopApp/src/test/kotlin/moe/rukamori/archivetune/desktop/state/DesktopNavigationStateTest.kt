package moe.rukamori.archivetune.desktop.state

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import moe.rukamori.archivetune.desktop.platform.DesktopBrowseRoute

class DesktopNavigationStateTest {
    @Test
    fun `back and forward follow exact chronological page history across tabs and details`() {
        val navigator = DesktopNavigator(DesktopDestination.HOME)
        val album = DesktopBrowseRoute.Album("album-1")
        val playlist = DesktopBrowseRoute.Playlist("playlist-1")

        navigator.openDetail(album)
        navigator.navigate(DesktopDestination.LIBRARY)
        navigator.openDetail(playlist)
        navigator.navigate(DesktopDestination.HOME)

        assertEquals(DesktopPage(DesktopDestination.HOME, null), navigator.currentPage)
        assertNull(navigator.currentDetailRoute)

        assertTrue(navigator.navigateBack())
        assertEquals(DesktopPage(DesktopDestination.LIBRARY, playlist), navigator.currentPage)
        assertEquals(DesktopNavigationDirection.BACK, navigator.lastDirection)

        assertTrue(navigator.navigateBack())
        assertEquals(DesktopPage(DesktopDestination.LIBRARY, null), navigator.currentPage)

        assertTrue(navigator.navigateBack())
        assertEquals(DesktopPage(DesktopDestination.HOME, album), navigator.currentPage)

        assertTrue(navigator.navigateBack())
        assertEquals(DesktopPage(DesktopDestination.HOME, null), navigator.currentPage)
        assertFalse(navigator.canNavigateBack)

        assertTrue(navigator.navigateForward())
        assertEquals(DesktopPage(DesktopDestination.HOME, album), navigator.currentPage)
        assertEquals(DesktopNavigationDirection.FORWARD, navigator.lastDirection)

        assertTrue(navigator.navigateForward())
        assertEquals(DesktopPage(DesktopDestination.LIBRARY, null), navigator.currentPage)

        assertTrue(navigator.navigateForward())
        assertEquals(DesktopPage(DesktopDestination.LIBRARY, playlist), navigator.currentPage)

        assertTrue(navigator.navigateForward())
        assertEquals(DesktopPage(DesktopDestination.HOME, null), navigator.currentPage)
        assertFalse(navigator.canNavigateForward)
    }

    @Test
    fun `clicking current tab from a detail page returns to tab root and remains in back history`() {
        val navigator = DesktopNavigator(DesktopDestination.HOME)
        val album = DesktopBrowseRoute.Album("album-home")

        navigator.openDetail(album)
        assertEquals(DesktopPage(DesktopDestination.HOME, album), navigator.currentPage)

        // Clicking Home in the sidebar from an Album opened on Home returns to Home root.
        navigator.navigate(DesktopDestination.HOME)
        assertEquals(DesktopPage(DesktopDestination.HOME, null), navigator.currentPage)

        // Clicking Home again while already on Home root is a no-op.
        val revisionBeforeNoOp = navigator.revision
        navigator.navigate(DesktopDestination.HOME)
        assertEquals(revisionBeforeNoOp, navigator.revision)

        assertTrue(navigator.navigateBack())
        assertEquals(DesktopPage(DesktopDestination.HOME, album), navigator.currentPage)
        assertTrue(navigator.navigateBack())
        assertEquals(DesktopPage(DesktopDestination.HOME, null), navigator.currentPage)
        assertFalse(navigator.navigateBack())
    }

    @Test
    fun `opening detail from another tab such as settings returns directly to that tab on back`() {
        val navigator = DesktopNavigator(DesktopDestination.HOME)
        val artist = DesktopBrowseRoute.Artist("artist-42")

        navigator.navigate(DesktopDestination.SETTINGS)
        navigator.openDetail(artist)

        assertEquals(DesktopPage(DesktopDestination.SETTINGS, artist), navigator.currentPage)

        assertTrue(navigator.navigateBack())
        assertEquals(DesktopPage(DesktopDestination.SETTINGS, null), navigator.currentPage)

        assertTrue(navigator.navigateBack())
        assertEquals(DesktopPage(DesktopDestination.HOME, null), navigator.currentPage)
    }

    @Test
    fun `unified navigator history is bounded across mixed tabs and details`() {
        val navigator = DesktopNavigator(DesktopDestination.HOME, maxHistoryEntries = 3)
        val album = DesktopBrowseRoute.Album("album-1")
        val artist = DesktopBrowseRoute.Artist("artist-1")

        navigator.openDetail(album)
        navigator.navigate(DesktopDestination.LIBRARY)
        navigator.openDetail(artist)

        assertEquals(DesktopPage(DesktopDestination.LIBRARY, artist), navigator.currentPage)
        assertTrue(navigator.navigateBack())
        assertEquals(DesktopPage(DesktopDestination.LIBRARY, null), navigator.currentPage)
        assertTrue(navigator.navigateBack())
        assertEquals(DesktopPage(DesktopDestination.HOME, album), navigator.currentPage)
        assertFalse(navigator.navigateBack())
    }

    @Test
    fun `top level navigator back history is bounded`() {
        val navigator = DesktopNavigator(DesktopDestination.HOME, maxHistoryEntries = 3)
        navigator.navigate(DesktopDestination.SEARCH)
        navigator.navigate(DesktopDestination.LIBRARY)
        navigator.navigate(DesktopDestination.EXPLORE)

        assertTrue(navigator.navigateBack())
        assertEquals(DesktopDestination.LIBRARY, navigator.current)
        assertTrue(navigator.navigateBack())
        assertEquals(DesktopDestination.SEARCH, navigator.current)
        assertFalse(navigator.navigateBack())
    }

    @Test
    fun `top level navigator can move backward and forward`() {
        val navigator = DesktopNavigator(DesktopDestination.HOME)
        navigator.navigate(DesktopDestination.SEARCH)
        navigator.navigate(DesktopDestination.LIBRARY)

        assertTrue(navigator.navigateBack())
        assertEquals(DesktopDestination.SEARCH, navigator.current)
        assertTrue(navigator.canNavigateForward)
        assertTrue(navigator.navigateForward())
        assertEquals(DesktopDestination.LIBRARY, navigator.current)
        assertFalse(navigator.canNavigateForward)
    }

    @Test
    fun `new navigation after back discards forward branch`() {
        val navigator = DesktopNavigator(DesktopDestination.HOME)
        val album = DesktopBrowseRoute.Album("album-branch")

        navigator.navigate(DesktopDestination.SEARCH)
        navigator.openDetail(album)
        navigator.navigate(DesktopDestination.DOWNLOADS)

        assertTrue(navigator.navigateBack())
        assertEquals(DesktopPage(DesktopDestination.SEARCH, album), navigator.currentPage)
        assertTrue(navigator.canNavigateForward)

        navigator.navigate(DesktopDestination.SETTINGS)

        assertEquals(DesktopPage(DesktopDestination.SETTINGS, null), navigator.currentPage)
        assertFalse(navigator.canNavigateForward)
        assertFalse(navigator.navigateForward())
        assertTrue(navigator.navigateBack())
        assertEquals(DesktopPage(DesktopDestination.SEARCH, album), navigator.currentPage)
    }

    @Test
    fun `removing a deleted detail route lands on previous page and scrubs stale entries`() {
        val navigator = DesktopNavigator(DesktopDestination.HOME)
        val deleted = DesktopBrowseRoute.Playlist("playlist-deleted")
        val album = DesktopBrowseRoute.Album("album-keep")

        navigator.navigate(DesktopDestination.LIBRARY)
        navigator.openDetail(deleted)
        navigator.openDetail(album)
        navigator.openDetail(deleted)

        navigator.removeDetailRoute(deleted)

        assertEquals(DesktopPage(DesktopDestination.LIBRARY, album), navigator.currentPage)
        assertFalse(navigator.canNavigateForward)
        assertTrue(navigator.navigateBack())
        assertEquals(DesktopPage(DesktopDestination.LIBRARY, null), navigator.currentPage)
        assertTrue(navigator.navigateBack())
        assertEquals(DesktopPage(DesktopDestination.HOME, null), navigator.currentPage)
        assertFalse(navigator.navigateBack())
    }

    @Test
    fun `clearing details lands cleanly on current destination root`() {
        val navigator = DesktopNavigator(DesktopDestination.HOME)
        navigator.navigate(DesktopDestination.LIBRARY)
        navigator.openDetail(DesktopBrowseRoute.Playlist("playlist-1"))

        navigator.clearDetails()

        assertEquals(DesktopPage(DesktopDestination.LIBRARY, null), navigator.currentPage)
        assertFalse(navigator.canNavigateBack)
        assertFalse(navigator.canNavigateForward)
    }
}