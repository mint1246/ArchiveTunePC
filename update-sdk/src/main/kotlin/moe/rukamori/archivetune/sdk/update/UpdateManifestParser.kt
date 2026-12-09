/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.sdk.update

import org.json.JSONArray
import org.json.JSONObject

const val GITHUB_RELEASES_REPOSITORY = "mint1246/ArchiveTunePC"

fun gitHubReleasesApiUrl(
    repository: String = GITHUB_RELEASES_REPOSITORY,
    perPage: Int = 30,
): String = "https://api.github.com/repos/$repository/releases?per_page=${perPage.coerceIn(1, 100)}"

fun gitHubReleasesPageUrl(
    repository: String = GITHUB_RELEASES_REPOSITORY,
): String = "https://github.com/$repository/releases"

enum class ReleaseChannelKey(
    val manifestKey: String,
) {
    STABLE("stable"),
    CANARY("canary"),
}

data class UpdateReleaseRecord(
    val tagName: String,
    val name: String,
    val body: String?,
    val publishedAt: String,
    val htmlUrl: String,
    val versionCode: Long? = null,
    val downloadUrl: String? = null,
    val sha256: String? = null,
    val sizeBytes: Long? = null,
    val prerelease: Boolean = false,
    val commitSha: String? = null,
)

data class GitHubReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long? = null,
    val sha256: String? = null,
)

data class GitHubReleaseEntry(
    val tagName: String,
    val name: String,
    val body: String?,
    val publishedAt: String,
    val htmlUrl: String,
    val prerelease: Boolean,
    val draft: Boolean,
    val targetCommitish: String? = null,
    val commitSha: String? = null,
    val versionCode: Long? = null,
    val assets: List<GitHubReleaseAsset> = emptyList(),
)

data class DesktopUpdateManifest(
    val version: String,
    val downloadPathOrUrl: String,
    val msiSha256: String,
    val exeSha256: String?,
)

data class LinuxUpdateManifest(
    val version: String,
    val downloadPathOrUrl: String,
    val appImageSha256: String,
    val arch: String = "x86_64",
    val sizeBytes: Long? = null,
)

data class GitCommitRecord(
    val sha: String,
    val message: String,
    val author: String,
    val date: String,
    val url: String,
    val authorAvatarUrl: String? = null,
)

private val Sha256Regex = Regex("^[0-9a-f]{64}$")
private val VersionCodeMarkerRegex = Regex("""archivetune:versionCode=(\d+)""")
private val VersionCodeFallbackRegex = Regex("""versionCode\s*=\s*(\d+)""")
private val TitleCommitShaRegex = Regex("""\(([0-9a-fA-F]{7,40})\)""")

fun universalArtifactFallbackKey(artifactKey: String): String? {
    if (artifactKey.endsWith("-universal")) return null
    val architectureSeparator = artifactKey.lastIndexOf('-')
    if (architectureSeparator <= 0) return null
    return artifactKey.substring(0, architectureSeparator + 1) + "universal"
}

fun isValidSha256Hex(value: String): Boolean = value.matches(Sha256Regex)

fun extractVersionCodeFromReleaseBody(body: String?): Long? {
    if (body.isNullOrBlank()) return null
    val marker = VersionCodeMarkerRegex.find(body) ?: VersionCodeFallbackRegex.find(body)
    return marker?.groupValues?.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0L }
}

fun extractAssetSha256FromReleaseBody(
    body: String?,
    assetName: String,
): String? {
    if (body.isNullOrBlank() || assetName.isBlank()) return null
    val escapedName = Regex.escape(assetName.trim())
    val regex = Regex("""`?$escapedName`?\s*:\s*`?([0-9a-fA-F]{64})`?""")
    val match = regex.find(body) ?: return null
    return match.groupValues.getOrNull(1)?.lowercase()?.takeIf(::isValidSha256Hex)
}

fun extractGitHubReleaseCommitSha(
    targetCommitish: String?,
    tagName: String,
    releaseName: String,
): String? {
    normalizeCommitShaOrNull(targetCommitish)?.let { return it }
    val tagSuffix = tagName.trim().substringAfterLast('.', "")
    normalizeCommitShaOrNull(tagSuffix)?.let { return it }
    val titleMatch = TitleCommitShaRegex.find(releaseName)?.groupValues?.getOrNull(1)
    return normalizeCommitShaOrNull(titleMatch)
}

private fun parseAssetDigestSha256(digest: String?): String? {
    val raw = digest?.trim()?.takeIf(String::isNotBlank) ?: return null
    val hex =
        when {
            raw.startsWith("sha256:", ignoreCase = true) -> raw.substringAfter(':')
            else -> raw
        }.trim().lowercase()
    return hex.takeIf(::isValidSha256Hex)
}

fun parseGitHubReleasesJson(json: String): List<GitHubReleaseEntry> {
    val array = JSONArray(json)
    return buildList {
        for (index in 0 until array.length()) {
            val obj = array.optJSONObject(index) ?: continue
            val draft = obj.optBoolean("draft", false)
            if (draft) continue
            val tagName = obj.optString("tag_name").trim()
            if (tagName.isBlank()) continue
            val name = obj.optString("name").trim().ifBlank { tagName }
            val body = obj.optString("body").takeIf(String::isNotBlank)
            val publishedAt = obj.optString("published_at").ifBlank { obj.optString("created_at") }
            val htmlUrl = obj.optString("html_url").trim()
            val prerelease = obj.optBoolean("prerelease", false)
            val targetCommitish = obj.optString("target_commitish").trim().takeIf(String::isNotBlank)
            val commitSha = extractGitHubReleaseCommitSha(targetCommitish, tagName, name)
            val versionCode = extractVersionCodeFromReleaseBody(body)
            val assetsArray = obj.optJSONArray("assets")
            val assets =
                buildList {
                    if (assetsArray != null) {
                        for (assetIndex in 0 until assetsArray.length()) {
                            val assetObj = assetsArray.optJSONObject(assetIndex) ?: continue
                            val assetName = assetObj.optString("name").trim()
                            val downloadUrl = assetObj.optString("browser_download_url").trim()
                            if (assetName.isBlank() || !downloadUrl.startsWith("https://")) continue
                            val sizeBytes = assetObj.optLong("size", -1L).takeIf { it > 0L }
                            val sha256 =
                                parseAssetDigestSha256(assetObj.optString("digest"))
                                    ?: extractAssetSha256FromReleaseBody(body, assetName)
                            add(
                                GitHubReleaseAsset(
                                    name = assetName,
                                    downloadUrl = downloadUrl,
                                    sizeBytes = sizeBytes,
                                    sha256 = sha256,
                                ),
                            )
                        }
                    }
                }
            add(
                GitHubReleaseEntry(
                    tagName = tagName,
                    name = name,
                    body = body,
                    publishedAt = publishedAt,
                    htmlUrl = htmlUrl,
                    prerelease = prerelease,
                    draft = false,
                    targetCommitish = targetCommitish,
                    commitSha = commitSha,
                    versionCode = versionCode,
                    assets = assets,
                ),
            )
        }
    }
}

private fun selectAndroidApkAsset(
    assets: List<GitHubReleaseAsset>,
    artifactKey: String,
): GitHubReleaseAsset? {
    val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
    if (apks.isEmpty()) return null
    val signedApks = apks.filterNot { it.name.contains("-unsigned.apk", ignoreCase = true) }
    val pool = signedApks.ifEmpty { apks }

    val exactNeedle = "-${artifactKey.lowercase()}.apk"
    pool.firstOrNull { it.name.lowercase().endsWith(exactNeedle) }?.let { return it }

    val universalKey = universalArtifactFallbackKey(artifactKey)?.lowercase()
    if (universalKey != null) {
        pool.firstOrNull { it.name.lowercase().endsWith("-$universalKey.apk") }?.let { return it }
    }

    val parts = artifactKey.lowercase().split('-')
    val distribution = parts.getOrNull(0)
    val architecture = parts.lastOrNull()
    if (!distribution.isNullOrBlank()) {
        val sameDist = pool.filter { it.name.lowercase().contains("-$distribution-") }
        if (sameDist.isNotEmpty()) {
            if (!architecture.isNullOrBlank()) {
                sameDist.firstOrNull { it.name.lowercase().contains("-$architecture") }?.let { return it }
            }
            sameDist.firstOrNull { it.name.lowercase().contains("-universal") }?.let { return it }
            return sameDist.first()
        }
    }

    return pool.firstOrNull()
}

fun parseGitHubAndroidReleases(
    json: String,
    artifactKey: String,
    includePrereleases: Boolean = true,
): List<UpdateReleaseRecord> =
    parseGitHubReleasesJson(json)
        .filter { includePrereleases || !it.prerelease }
        .sortedByDescending { it.publishedAt }
        .mapNotNull { entry ->
            val asset = selectAndroidApkAsset(entry.assets, artifactKey) ?: return@mapNotNull null
            UpdateReleaseRecord(
                tagName = entry.tagName,
                name = entry.name,
                body = entry.body,
                publishedAt = entry.publishedAt,
                htmlUrl = entry.htmlUrl.ifBlank { asset.downloadUrl },
                versionCode = entry.versionCode,
                downloadUrl = asset.downloadUrl,
                sha256 = asset.sha256,
                sizeBytes = asset.sizeBytes,
                prerelease = entry.prerelease,
                commitSha = entry.commitSha,
            )
        }

fun selectGitHubAndroidRelease(
    releases: List<GitHubReleaseEntry>,
    artifactKey: String,
    includePrereleases: Boolean = true,
): UpdateReleaseRecord? =
    releases
        .asSequence()
        .filter { !it.draft && (includePrereleases || !it.prerelease) }
        .sortedByDescending { it.publishedAt }
        .mapNotNull { entry ->
            val asset = selectAndroidApkAsset(entry.assets, artifactKey) ?: return@mapNotNull null
            UpdateReleaseRecord(
                tagName = entry.tagName,
                name = entry.name,
                body = entry.body,
                publishedAt = entry.publishedAt,
                htmlUrl = entry.htmlUrl.ifBlank { asset.downloadUrl },
                versionCode = entry.versionCode,
                downloadUrl = asset.downloadUrl,
                sha256 = asset.sha256,
                sizeBytes = asset.sizeBytes,
                prerelease = entry.prerelease,
                commitSha = entry.commitSha,
            )
        }
        .firstOrNull()

fun selectGitHubDesktopRelease(
    releases: List<GitHubReleaseEntry>,
    includePrereleases: Boolean = true,
): UpdateReleaseRecord? =
    releases
        .asSequence()
        .filter { !it.draft && (includePrereleases || !it.prerelease) }
        .sortedByDescending { it.publishedAt }
        .mapNotNull { entry ->
            val asset =
                entry.assets.firstOrNull { it.name.endsWith(".msi", ignoreCase = true) }
                    ?: return@mapNotNull null
            UpdateReleaseRecord(
                tagName = entry.tagName,
                name = entry.name,
                body = entry.body,
                publishedAt = entry.publishedAt,
                htmlUrl = entry.htmlUrl.ifBlank { asset.downloadUrl },
                versionCode = entry.versionCode,
                downloadUrl = asset.downloadUrl,
                sha256 = asset.sha256,
                sizeBytes = asset.sizeBytes,
                prerelease = entry.prerelease,
                commitSha = entry.commitSha,
            )
        }
        .firstOrNull()

fun parseGitHubDesktopRelease(
    json: String,
    includePrereleases: Boolean = true,
): UpdateReleaseRecord? = selectGitHubDesktopRelease(parseGitHubReleasesJson(json), includePrereleases)

fun normalizeLinuxAppImageArch(arch: String): String =
    when (arch.trim().lowercase()) {
        "amd64", "x86_64", "x64" -> "x86_64"
        "arm64", "aarch64" -> "aarch64"
        else -> arch.trim().lowercase()
    }

private fun selectLinuxAppImageAsset(
    assets: List<GitHubReleaseAsset>,
    arch: String,
): GitHubReleaseAsset? {
    val normalizedArch = normalizeLinuxAppImageArch(arch)
    val appImages = assets.filter { it.name.endsWith(".AppImage", ignoreCase = true) }
    if (appImages.isEmpty()) return null
    val matchingArch =
        appImages.filter { asset ->
            val lower = asset.name.lowercase()
            when (normalizedArch) {
                "x86_64" ->
                    lower.contains("x86_64") ||
                        lower.contains("amd64") ||
                        (!lower.contains("aarch64") && !lower.contains("arm64"))
                "aarch64" -> lower.contains("aarch64") || lower.contains("arm64")
                else -> lower.contains(normalizedArch)
            }
        }
    if (matchingArch.isEmpty()) return null
    return matchingArch.firstOrNull { it.name.contains("-graal-", ignoreCase = true) }
        ?: matchingArch.first()
}

fun selectGitHubLinuxAppImageRelease(
    releases: List<GitHubReleaseEntry>,
    arch: String = "x86_64",
    includePrereleases: Boolean = true,
): UpdateReleaseRecord? =
    releases
        .asSequence()
        .filter { !it.draft && (includePrereleases || !it.prerelease) }
        .sortedByDescending { it.publishedAt }
        .mapNotNull { entry ->
            val asset = selectLinuxAppImageAsset(entry.assets, arch) ?: return@mapNotNull null
            UpdateReleaseRecord(
                tagName = entry.tagName,
                name = entry.name,
                body = entry.body,
                publishedAt = entry.publishedAt,
                htmlUrl = entry.htmlUrl.ifBlank { asset.downloadUrl },
                versionCode = entry.versionCode,
                downloadUrl = asset.downloadUrl,
                sha256 = asset.sha256,
                sizeBytes = asset.sizeBytes,
                prerelease = entry.prerelease,
                commitSha = entry.commitSha,
            )
        }
        .firstOrNull()

fun parseGitHubLinuxAppImageRelease(
    json: String,
    arch: String = "x86_64",
    includePrereleases: Boolean = true,
): UpdateReleaseRecord? =
    selectGitHubLinuxAppImageRelease(parseGitHubReleasesJson(json), arch = arch, includePrereleases = includePrereleases)

fun parseLinuxUpdateManifest(
    json: String,
    arch: String = "x86_64",
): LinuxUpdateManifest? {
    val root = JSONObject(json)
    val linux = root.optJSONObject("linux") ?: return null
    require(linux.optInt("schema", 1) == 1) { "Unsupported Linux update manifest schema" }
    val normalizedArch = normalizeLinuxAppImageArch(arch)
    val version = linux.optString("version").trim()
    require(version.isNotBlank()) { "Linux update manifest has an empty version" }

    val artifacts = linux.optJSONObject("artifacts")
    val artifactObj =
        artifacts?.optJSONObject(normalizedArch)
            ?: if (normalizedArch == "x86_64") artifacts?.optJSONObject("amd64") else artifacts?.optJSONObject("arm64")

    val downloadPathOrUrl: String
    val sha256: String
    val sizeBytes: Long?
    if (artifactObj != null) {
        downloadPathOrUrl =
            artifactObj.optString("url").trim().takeIf(String::isNotBlank)
                ?: artifactObj.optString("appImage").trim().takeIf(String::isNotBlank)
                ?: error("Linux update artifact is missing url")
        sha256 = artifactObj.optString("sha256").trim().lowercase()
        sizeBytes = artifactObj.optLong("size", -1L).takeIf { it > 0L }
    } else {
        val fallbackArch = linux.optString("arch").trim().takeIf(String::isNotBlank)?.let(::normalizeLinuxAppImageArch)
        if (fallbackArch != null && fallbackArch != normalizedArch) return null
        downloadPathOrUrl =
            linux.optString("url").trim().takeIf(String::isNotBlank)
                ?: linux.optString("appImage").trim().takeIf(String::isNotBlank)
                ?: return null
        sha256 = linux.optString("sha256").trim().lowercase()
        sizeBytes = linux.optLong("size", -1L).takeIf { it > 0L }
    }

    require(isValidSha256Hex(sha256)) { "Linux update manifest has an invalid SHA-256" }
    return LinuxUpdateManifest(
        version = version,
        downloadPathOrUrl = downloadPathOrUrl,
        appImageSha256 = sha256,
        arch = normalizedArch,
        sizeBytes = sizeBytes,
    )
}

fun parseAndroidUpdateManifest(
    json: String,
    channel: ReleaseChannelKey,
    artifactKey: String,
): UpdateReleaseRecord? {
    val root = JSONObject(json)
    val android = root.optJSONObject("android") ?: return null
    require(android.optInt("schema", 1) == 1) { "Unsupported Android update manifest schema" }
    val channelObject = android.optJSONObject(channel.manifestKey) ?: return null
    val version = channelObject.getString("version").trim()
    require(version.isNotBlank()) { "Android update manifest has an empty version" }
    val versionCode = channelObject.optLong("versionCode", -1L)
    require(versionCode > 0L) { "Android update manifest has an invalid versionCode" }

    val artifacts = channelObject.getJSONObject("artifacts")
    val artifact =
        artifacts.optJSONObject(artifactKey)
            ?: universalArtifactFallbackKey(artifactKey)?.let(artifacts::optJSONObject)
            ?: return null
    val downloadUrl = artifact.getString("url").trim()
    require(downloadUrl.startsWith("https://")) { "Android update URL must use HTTPS" }
    val sha256 = artifact.getString("sha256").trim().lowercase()
    require(isValidSha256Hex(sha256)) { "Android update manifest has an invalid SHA-256" }

    return UpdateReleaseRecord(
        tagName = channelObject.optString("tag", version).ifBlank { version },
        name = channelObject.optString("name", "ArchiveTune $version").ifBlank { "ArchiveTune $version" },
        body = channelObject.optString("notes").takeIf(String::isNotBlank),
        publishedAt = channelObject.optString("publishedAt"),
        htmlUrl = channelObject.optString("pageUrl").takeIf(String::isNotBlank) ?: downloadUrl,
        versionCode = versionCode,
        downloadUrl = downloadUrl,
        sha256 = sha256,
        sizeBytes = artifact.optLong("size", -1L).takeIf { it > 0L },
    )
}

private fun parseReleaseSemVerOrNull(release: UpdateReleaseRecord): SemVer? =
    parseSemVerOrNull(release.tagName) ?: parseSemVerOrNull(release.name)

fun findLatestStableOrNewestRelease(releases: List<UpdateReleaseRecord>): UpdateReleaseRecord? {
    if (releases.isEmpty()) return null
    val parsed =
        releases.mapNotNull { release ->
            parseReleaseSemVerOrNull(release)?.let { version -> version to release }
        }

    if (parsed.isEmpty()) return releases.firstOrNull()

    val stable = parsed.filter { it.first.preRelease.isEmpty() }
    val candidates = stable.ifEmpty { parsed }
    return candidates.maxWithOrNull(compareBy({ it.first }, { it.second.publishedAt }))?.second
}

fun findLatestCanaryRelease(releases: List<UpdateReleaseRecord>): UpdateReleaseRecord? =
    releases.maxWithOrNull(compareBy<UpdateReleaseRecord>({ it.versionCode ?: Long.MIN_VALUE }, { it.publishedAt }))

fun releaseVersionName(release: UpdateReleaseRecord): String =
    parseReleaseSemVerOrNull(release)?.normalizedName() ?: release.name.ifBlank { release.tagName }

fun parseDesktopUpdateManifest(json: String): DesktopUpdateManifest {
    val manifest = JSONObject(json)
    val version = manifest.getString("version").trim()
    val downloadPathOrUrl =
        manifest.optString("url").takeIf(String::isNotBlank)
            ?: manifest.optString("msi").takeIf(String::isNotBlank)
            ?: error("latest.json is missing url/msi")
    val msiSha256 = manifest.getString("sha256").trim().lowercase()
    val exeSha256 =
        manifest.optString("exeSha256")
            .trim()
            .lowercase()
            .takeIf(String::isNotBlank)
    return DesktopUpdateManifest(
        version = version,
        downloadPathOrUrl = downloadPathOrUrl,
        msiSha256 = msiSha256,
        exeSha256 = exeSha256,
    )
}

fun parseGitHubCommitsJson(json: String): List<GitCommitRecord> {
    val jsonArray = JSONArray(json)
    return buildList {
        for (i in 0 until jsonArray.length()) {
            val commitObj = jsonArray.getJSONObject(i)
            val commit = commitObj.getJSONObject("commit")
            val authorObj = commit.optJSONObject("author")
            val githubAuthorObj = commitObj.optJSONObject("author")
            add(
                GitCommitRecord(
                    sha = commitObj.optString("sha", "").take(7),
                    message = commit.optString("message", "").lines().firstOrNull() ?: "",
                    author = authorObj?.optString("name", "Unknown") ?: "Unknown",
                    date = authorObj?.optString("date", "") ?: "",
                    url = commitObj.optString("html_url", ""),
                    authorAvatarUrl = githubAuthorObj?.optString("avatar_url")?.takeIf { it.isNotBlank() },
                ),
            )
        }
    }
}

fun shouldRefreshManifestCache(
    forceRefresh: Boolean,
    hasCachedJson: Boolean,
    nowMs: Long,
    lastCheckedAtMs: Long,
    intervalMs: Long,
): Boolean = forceRefresh || !hasCachedJson || (nowMs - lastCheckedAtMs) >= intervalMs
