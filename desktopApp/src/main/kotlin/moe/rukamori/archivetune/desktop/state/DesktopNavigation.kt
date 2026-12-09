/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.desktop.state

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import moe.rukamori.archivetune.desktop.platform.DesktopBrowseRoute

enum class DesktopDestination(
    val key: String,
    val title: String,
    val description: String,
) {
    HOME("home", "Home", "Recommendations, quick picks and listening history"),
    EXPLORE("explore", "Explore", "New releases, charts, moods and genres"),
    SEARCH("search", "Search", "Search YouTube Music and your local library"),
    LIBRARY("library", "Library", "Songs, albums, artists and playlists"),
    FRIENDS("friends", "Friends", "Discord friends, listening presence and party invites"),
    DOWNLOADS("downloads", "Downloads", "Offline music stored on this computer"),
    STATISTICS("statistics", "Statistics", "Your listening habits and most played music"),
    SETTINGS("settings", "Settings", "Appearance, playback, accounts and integrations"),
    ;

    companion object {
        fun fromKey(key: String?): DesktopDestination = entries.firstOrNull { it.key == key } ?: HOME
    }
}

data class DesktopPage(
    val destination: DesktopDestination,
    val detailRoute: DesktopBrowseRoute? = null,
)

enum class DesktopNavigationDirection {
    FORWARD,
    BACK,
}

@Stable
class DesktopNavigator(
    initialDestination: DesktopDestination,
    private val maxHistoryEntries: Int = 64,
) {
    private val history = mutableStateListOf(DesktopPage(initialDestination))
    private var historyIndex by mutableIntStateOf(0)

    init {
        require(maxHistoryEntries > 0) { "Navigation history must keep at least one destination" }
    }

    var currentPage by mutableStateOf(DesktopPage(initialDestination))
        private set

    val current: DesktopDestination get() = currentPage.destination
    val currentDetailRoute: DesktopBrowseRoute? get() = currentPage.detailRoute

    var revision by mutableLongStateOf(0L)
        private set

    var lastDirection by mutableStateOf(DesktopNavigationDirection.FORWARD)
        private set

    val canNavigateBack: Boolean get() = historyIndex > 0
    val canNavigateForward: Boolean get() = historyIndex < history.lastIndex

    fun navigate(destination: DesktopDestination) {
        navigateTo(DesktopPage(destination, detailRoute = null))
    }

    fun openDetail(route: DesktopBrowseRoute) {
        navigateTo(DesktopPage(currentPage.destination, detailRoute = route))
    }

    fun navigateTo(page: DesktopPage) {
        if (page == currentPage) return

        // Match browser history: once the user goes back, a new page starts a new branch.
        while (history.lastIndex > historyIndex) history.removeAt(history.lastIndex)
        history += page
        historyIndex = history.lastIndex
        while (history.size > maxHistoryEntries) {
            history.removeAt(0)
            historyIndex--
        }
        currentPage = page
        lastDirection = DesktopNavigationDirection.FORWARD
        revision++
    }

    fun navigateBack(): Boolean {
        if (!canNavigateBack) return false
        historyIndex--
        currentPage = history[historyIndex]
        lastDirection = DesktopNavigationDirection.BACK
        revision++
        return true
    }

    fun navigateForward(): Boolean {
        if (!canNavigateForward) return false
        historyIndex++
        currentPage = history[historyIndex]
        lastDirection = DesktopNavigationDirection.FORWARD
        revision++
        return true
    }

    /**
     * Removes every occurrence of [route] (for example after deleting a playlist), collapsing any
     * adjacent duplicate entries while preserving the remaining chronological page order.
     */
    fun removeDetailRoute(route: DesktopBrowseRoute) {
        if (history.none { it.detailRoute == route }) return
        val wasCurrentRemoved = currentPage.detailRoute == route
        val collapsed = mutableListOf<DesktopPage>()
        var updatedIndex = -1
        for (index in history.indices) {
            val entry = history[index]
            if (entry.detailRoute == route) {
                if (index == historyIndex) {
                    updatedIndex = collapsed.lastIndex
                }
                continue
            }
            if (collapsed.lastOrNull() != entry) {
                collapsed += entry
            }
            if (index == historyIndex) {
                updatedIndex = collapsed.lastIndex
            }
        }
        if (collapsed.isEmpty()) {
            collapsed += DesktopPage(currentPage.destination, detailRoute = null)
            updatedIndex = 0
        } else if (wasCurrentRemoved && updatedIndex < 0) {
            val root = DesktopPage(currentPage.destination, detailRoute = null)
            if (collapsed.first() != root) {
                collapsed.add(0, root)
            }
            updatedIndex = 0
        }
        history.clear()
        history.addAll(collapsed)
        historyIndex = updatedIndex.coerceIn(0, history.lastIndex)
        currentPage = history[historyIndex]
        lastDirection = DesktopNavigationDirection.BACK
        revision++
    }

    /**
     * Drops detail pages across history (for example when switching accounts) and lands cleanly on
     * the current top-level destination root.
     */
    fun clearDetails() {
        val root = DesktopPage(currentPage.destination, detailRoute = null)
        if (history.size == 1 && history.first() == root) return
        history.clear()
        history += root
        historyIndex = 0
        currentPage = root
        lastDirection = DesktopNavigationDirection.BACK
        revision++
    }
}