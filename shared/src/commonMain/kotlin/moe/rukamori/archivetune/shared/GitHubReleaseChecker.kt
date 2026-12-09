/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */
package moe.rukamori.archivetune.shared

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.headers
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

data class SharedGitHubRelease(
    val tagName: String,
    val name: String,
    val body: String?,
    val publishedAt: String,
    val htmlUrl: String,
    val prerelease: Boolean,
    val commitSha: String?,
    val downloadUrl: String?,
)

data class SharedUpdateCheckResult(
    val release: SharedGitHubRelease,
    val updateAvailable: Boolean,
)

internal object SharedGitHubReleaseChecker {
    private val json = Json { ignoreUnknownKeys = true }
    private val commitShaRegex = Regex("^[0-9a-f]{7,40}$")
    private val titleCommitShaRegex = Regex("""\(([0-9a-fA-F]{7,40})\)""")

    fun releasesApiUrl(
        repository: String = SharedBuildInfo.GITHUB_RELEASES_REPOSITORY,
        perPage: Int = 30,
    ): String = "https://api.github.com/repos/$repository/releases?per_page=${perPage.coerceIn(1, 100)}"

    fun releasesPageUrl(
        repository: String = SharedBuildInfo.GITHUB_RELEASES_REPOSITORY,
    ): String = "https://github.com/$repository/releases"

    suspend fun checkLatestRelease(
        includePrereleases: Boolean,
        currentVersion: String = SharedBuildInfo.VERSION,
        currentCommitSha: String = SharedBuildInfo.COMMIT_SHA,
        repository: String = SharedBuildInfo.GITHUB_RELEASES_REPOSITORY,
        httpClient: HttpClient? = null,
        timeoutMs: Long? = 15_000L,
    ): Result<SharedUpdateCheckResult> =
        try {
            val responseText =
                if (httpClient != null) {
                    fetchReleasesBody(httpClient, repository, timeoutMs)
                } else {
                    HttpClient().use { client -> fetchReleasesBody(client, repository, timeoutMs) }
                }
            val latest =
                parseReleasesJson(responseText, includePrereleases = includePrereleases).firstOrNull()
                    ?: return Result.failure(IllegalStateException("No matching GitHub release found on $repository"))
            val available =
                isReleaseUpdateAvailable(
                    release = latest,
                    currentVersion = currentVersion,
                    currentCommitSha = currentCommitSha,
                )
            Result.success(SharedUpdateCheckResult(release = latest, updateAvailable = available))
        } catch (error: TimeoutCancellationException) {
            Result.failure(IllegalStateException("Timed out checking GitHub releases on $repository", error))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Result.failure(error)
        }

    private suspend fun fetchReleasesBody(
        client: HttpClient,
        repository: String,
        timeoutMs: Long?,
    ): String {
        suspend fun execute(): String {
            val response =
                client.get(releasesApiUrl(repository)) {
                    headers {
                        append("Accept", "application/vnd.github+json")
                        append("X-GitHub-Api-Version", "2022-11-28")
                        append("User-Agent", "ArchiveTune")
                    }
                }
            if (response.status.value !in 200..299) {
                throw IllegalStateException("GitHub releases HTTP ${response.status.value}")
            }
            return response.bodyAsText()
        }
        return if (timeoutMs != null) withTimeout(timeoutMs) { execute() } else execute()
    }

    fun parseReleasesJson(
        payload: String,
        includePrereleases: Boolean,
    ): List<SharedGitHubRelease> {
        val array = json.parseToJsonElement(payload) as? JsonArray ?: return emptyList()
        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            if (obj.boolValue("draft") == true) return@mapNotNull null
            val prerelease = obj.boolValue("prerelease") == true
            if (!includePrereleases && prerelease) return@mapNotNull null
            val tagName = obj.stringValue("tag_name").orEmpty().trim()
            if (tagName.isBlank()) return@mapNotNull null
            val name = obj.stringValue("name").orEmpty().trim().ifBlank { tagName }
            val body = obj.stringValue("body")?.takeIf(String::isNotBlank)
            val publishedAt = obj.stringValue("published_at").orEmpty().ifBlank { obj.stringValue("created_at").orEmpty() }
            val htmlUrl = obj.stringValue("html_url").orEmpty().trim()
            val targetCommitish = obj.stringValue("target_commitish")?.trim()
            val commitSha = extractCommitSha(targetCommitish, tagName, name)
            val assets = (obj["assets"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            val iosAssetUrl =
                assets
                    .firstOrNull { asset ->
                        val assetName = asset.stringValue("name").orEmpty().lowercase()
                        val url = asset.stringValue("browser_download_url").orEmpty().trim()
                        url.startsWith("https://") &&
                            (assetName.endsWith(".ipa") || assetName.contains("ios") && assetName.endsWith(".zip"))
                    }
                    ?.stringValue("browser_download_url")
                    ?.trim()
            SharedGitHubRelease(
                tagName = tagName,
                name = name,
                body = body,
                publishedAt = publishedAt,
                htmlUrl = htmlUrl.ifBlank { iosAssetUrl ?: releasesPageUrl() },
                prerelease = prerelease,
                commitSha = commitSha,
                downloadUrl = iosAssetUrl,
            )
        }.sortedByDescending { it.publishedAt }
    }

    fun isReleaseUpdateAvailable(
        release: SharedGitHubRelease,
        currentVersion: String,
        currentCommitSha: String?,
    ): Boolean {
        if (isSameCommitSha(currentCommitSha, release.commitSha)) {
            return false
        }
        val baseCmp = compareBaseNumericVersions(release.tagName, currentVersion)
        if (baseCmp > 0) return true
        if (baseCmp < 0) return false
        return release.prerelease
    }

    private fun extractCommitSha(
        targetCommitish: String?,
        tagName: String,
        releaseName: String,
    ): String? {
        normalizeCommitSha(targetCommitish)?.let { return it }
        normalizeCommitSha(tagName.substringAfterLast('.', ""))?.let { return it }
        val titleMatch = titleCommitShaRegex.find(releaseName)?.groupValues?.getOrNull(1)
        return normalizeCommitSha(titleMatch)
    }

    private fun normalizeCommitSha(value: String?): String? =
        value?.trim()?.lowercase()?.takeIf { it.matches(commitShaRegex) }

    private fun isSameCommitSha(
        left: String?,
        right: String?,
    ): Boolean {
        val a = normalizeCommitSha(left) ?: return false
        val b = normalizeCommitSha(right) ?: return false
        return a.startsWith(b) || b.startsWith(a)
    }

    private fun compareBaseNumericVersions(
        left: String,
        right: String,
    ): Int {
        val leftParts = baseNumericParts(left)
        val rightParts = baseNumericParts(right)
        val size = maxOf(leftParts.size, rightParts.size)
        for (i in 0 until size) {
            val a = leftParts.getOrElse(i) { 0 }
            val b = rightParts.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }
        return 0
    }

    private fun baseNumericParts(version: String): List<Int> =
        version
            .trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
            .split('.')
            .map { token -> token.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }

    private fun JsonObject.stringValue(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.boolValue(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull
}
