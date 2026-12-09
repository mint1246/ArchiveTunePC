package moe.rukamori.archivetune.desktop.platform

internal object DesktopBuildInfo {
    const val VERSION = "16.1.0"
    val COMMIT_SHA: String get() = DesktopBuildMetadata.COMMIT_SHA
    const val UPDATE_BASE_URL = "https://pub-90881360725b42cab24caebe4e55fa2d.r2.dev"
    const val GITHUB_RELEASES_REPOSITORY = "mint1246/ArchiveTunePC"
    const val MODEL_MANIFEST_URL =
        "$UPDATE_BASE_URL/models/manifest.json"
    const val STEM_MODEL_MANIFEST_URL = MODEL_MANIFEST_URL
}
