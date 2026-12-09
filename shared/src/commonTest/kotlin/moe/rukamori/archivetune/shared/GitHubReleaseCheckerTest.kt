/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */
package moe.rukamori.archivetune.shared

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GitHubReleaseCheckerTest {
    private val samplePayload =
        """
        [
          {
            "tag_name": "v16.1.0-beta.44.063b4f6",
            "name": "ArchiveTune 16.1.0 Beta/Nightly (063b4f6)",
            "draft": false,
            "prerelease": true,
            "target_commitish": "063b4f61d4f9d69c4684fbe9407feecb6fb5422c",
            "published_at": "2026-12-08T12:00:00Z",
            "html_url": "https://github.com/mint1246/ArchiveTunePC/releases/tag/v16.1.0-beta.44.063b4f6",
            "body": "Nightly notes",
            "assets": [
              {
                "name": "ArchiveTune-16.1.0.ipa",
                "browser_download_url": "https://github.com/mint1246/ArchiveTunePC/releases/download/v16.1.0-beta.44.063b4f6/ArchiveTune-16.1.0.ipa"
              }
            ]
          },
          {
            "tag_name": "v16.1.0",
            "name": "ArchiveTune 16.1.0",
            "draft": false,
            "prerelease": false,
            "published_at": "2026-12-01T12:00:00Z",
            "html_url": "https://github.com/mint1246/ArchiveTunePC/releases/tag/v16.1.0",
            "assets": []
          }
        ]
        """.trimIndent()

    @Test
    fun parsesPrereleasesAndHonorsCommitShaWithoutVersionBump() {
        val withPre = SharedGitHubReleaseChecker.parseReleasesJson(samplePayload, includePrereleases = true)
        assertEquals(2, withPre.size)
        val latest = withPre.first()
        assertEquals("v16.1.0-beta.44.063b4f6", latest.tagName)
        assertTrue(latest.prerelease)
        assertTrue(latest.downloadUrl!!.endsWith(".ipa"))

        assertTrue(SharedGitHubReleaseChecker.isReleaseUpdateAvailable(latest, "16.1.0", "67fb803"))
        assertFalse(SharedGitHubReleaseChecker.isReleaseUpdateAvailable(latest, "16.1.0", "063b4f6"))
        assertFalse(SharedGitHubReleaseChecker.isReleaseUpdateAvailable(latest, "16.2.0", "67fb803"))

        val stableOnly = SharedGitHubReleaseChecker.parseReleasesJson(samplePayload, includePrereleases = false)
        assertEquals(1, stableOnly.size)
        assertEquals("v16.1.0", stableOnly.first().tagName)
        assertFalse(SharedGitHubReleaseChecker.isReleaseUpdateAvailable(stableOnly.first(), "16.1.0", "67fb803"))
    }

    @Test
    fun queriesMint1246ArchiveTunePCRepository() = runTest {
        var requestedUrl = ""
        val engine = MockEngine { request ->
            requestedUrl = request.url.toString()
            respond(
                content = samplePayload,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        val result =
            SharedGitHubReleaseChecker.checkLatestRelease(
                includePrereleases = true,
                currentVersion = "16.1.0",
                currentCommitSha = "67fb803",
                httpClient = HttpClient(engine),
                timeoutMs = null,
            ).getOrThrow()

        assertTrue(requestedUrl.startsWith("https://api.github.com/repos/mint1246/ArchiveTunePC/releases"))
        assertEquals("v16.1.0-beta.44.063b4f6", result.release.tagName)
        assertTrue(result.updateAvailable)
    }
}
