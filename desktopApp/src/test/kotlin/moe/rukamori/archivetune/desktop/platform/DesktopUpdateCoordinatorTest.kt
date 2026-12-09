package moe.rukamori.archivetune.desktop.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import moe.rukamori.archivetune.sdk.update.parseGitHubDesktopRelease

class DesktopUpdateCoordinatorTest {
    @Test
    fun comparesNumericVersions() {
        assertTrue(compareVersions("14.2.0", "14.1.9") > 0)
        assertTrue(compareVersions("15.0", "14.99.99") > 0)
        assertTrue(compareVersions("v14.1.1", "14.1.0") > 0)
        assertEquals(0, compareVersions("14.1", "14.1.0"))
    }

    @Test
    fun `build hash overrides version comparison`() {
        val current = "1".repeat(64)
        val different = "2".repeat(64)

        assertTrue(shouldStageDesktopUpdate("14.15", "14.15", different, current))
        assertTrue(shouldStageDesktopUpdate("1.0", "99.0", different, current))
        assertFalse(shouldStageDesktopUpdate("99.0", "1.0", current, current))
    }

    @Test
    fun `legacy manifest without build hash still uses version`() {
        assertTrue(shouldStageDesktopUpdate("14.16", "14.15", null, null))
        assertFalse(shouldStageDesktopUpdate("14.15", "14.15", null, null))
        assertFalse(shouldStageDesktopUpdate("14.14", "14.15", null, null))
    }

    @Test
    fun `github prerelease staging handles same version without version bump`() {
        val msiSha = "b2c3d4e5".repeat(8)
        val json = """
            [
              {
                "tag_name": "v16.1.0-beta.44.063b4f6",
                "name": "ArchiveTune 16.1.0 Beta/Nightly (063b4f6)",
                "draft": false,
                "prerelease": true,
                "target_commitish": "063b4f61d4f9d69c4684fbe9407feecb6fb5422c",
                "published_at": "2026-12-08T12:00:00Z",
                "html_url": "https://github.com/mint1246/ArchiveTunePC/releases/tag/v16.1.0-beta.44.063b4f6",
                "body": "- `ArchiveTune-16.1.0.msi`: `$msiSha`",
                "assets": [
                  {
                    "name": "ArchiveTune-16.1.0.msi",
                    "browser_download_url": "https://github.com/mint1246/ArchiveTunePC/releases/download/v16.1.0-beta.44.063b4f6/ArchiveTune-16.1.0.msi",
                    "size": 95000000
                  }
                ]
              }
            ]
        """.trimIndent()

        val release = assertNotNull(parseGitHubDesktopRelease(json, includePrereleases = true))
        assertEquals(msiSha, release.sha256)
        assertTrue(shouldStageDesktopGitHubRelease(release, "16.1.0", currentCommitSha = "67fb803"))
        assertFalse(shouldStageDesktopGitHubRelease(release, "16.1.0", currentCommitSha = "063b4f6"))
        assertFalse(shouldStageDesktopGitHubRelease(release, "16.1.0", lastInstalledMsiSha256 = msiSha))
        assertFalse(shouldStageDesktopGitHubRelease(release, "16.2.0", currentCommitSha = "67fb803"))
    }

    @Test
    fun `detects running Linux AppImage path and builds safe atomic handoff script`() {
        val dir = java.nio.file.Files.createTempDirectory("archivetune-appimage-test-")
        val appImage = dir.resolve("ArchiveTune-16.1.0-graal-x86_64.AppImage")
        java.nio.file.Files.writeString(appImage, "fake-appimage")

        val resolved = assertNotNull(resolveRunningAppImage(appImage.toString()))
        assertEquals(appImage.toRealPath(), resolved.targetFile)
        assertTrue(resolved.isWritableTarget())
        assertEquals(null, resolveRunningAppImage(null))
        assertEquals(null, resolveRunningAppImage("   "))
        assertEquals(null, resolveRunningAppImage(dir.resolve("missing.AppImage").toString()))

        assertEquals(
            "'/home/mint/Mint'\\''s Apps/ArchiveTune.AppImage'",
            posixSingleQuoted("/home/mint/Mint's Apps/ArchiveTune.AppImage"),
        )
        val staged = dir.resolve("staged/ArchiveTune-16.2.0.AppImage")
        val targetWithQuote = dir.resolve("Mint's Apps/ArchiveTune.AppImage")
        val script = linuxAppImageHandoffScript(staged, targetWithQuote, targetWithQuote, pid = 4242L)
        assertTrue(script.contains("PID=4242"))
        assertTrue(script.contains("TARGET=${posixSingleQuoted(targetWithQuote.toAbsolutePath().toString())}"))
        assertTrue(script.contains("mv -f -- \"\$TMP_TARGET\" \"\$TARGET\""))
        assertTrue(script.contains("unset APPIMAGE APPDIR ARGV0 OWD"))
    }
}
