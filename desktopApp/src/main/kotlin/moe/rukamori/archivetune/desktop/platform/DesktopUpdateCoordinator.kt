package moe.rukamori.archivetune.desktop.platform

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration
import java.util.Properties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.playback.api.PlaybackController
import moe.rukamori.archivetune.sdk.update.UpdateReleaseRecord
import moe.rukamori.archivetune.sdk.update.compareNumericVersionParts
import moe.rukamori.archivetune.sdk.update.gitHubReleasesApiUrl
import moe.rukamori.archivetune.sdk.update.isValidSha256Hex
import moe.rukamori.archivetune.sdk.update.normalizeLinuxAppImageArch
import moe.rukamori.archivetune.sdk.update.parseDesktopUpdateManifest
import moe.rukamori.archivetune.sdk.update.parseGitHubDesktopRelease
import moe.rukamori.archivetune.sdk.update.parseGitHubLinuxAppImageRelease
import moe.rukamori.archivetune.sdk.update.parseLinuxUpdateManifest
import moe.rukamori.archivetune.sdk.update.releaseVersionName
import moe.rukamori.archivetune.sdk.update.shouldStageDesktopGitHubRelease as sdkShouldStageDesktopGitHubRelease
import moe.rukamori.archivetune.sdk.update.shouldStageDesktopUpdate as sdkShouldStageDesktopUpdate
import moe.rukamori.archivetune.sdk.update.shouldStageLinuxAppImageUpdate as sdkShouldStageLinuxAppImageUpdate
import moe.rukamori.archivetune.sdk.update.shouldStageLinuxGitHubAppImageRelease as sdkShouldStageLinuxGitHubAppImageRelease

sealed interface DesktopUpdateState {
    data object Disabled : DesktopUpdateState
    data object Checking : DesktopUpdateState
    data object UpToDate : DesktopUpdateState
    data class Available(val version: String, val releaseUrl: String, val prerelease: Boolean) : DesktopUpdateState
    data class Downloading(val version: String) : DesktopUpdateState
    data class Ready(val version: String, val msi: Path) : DesktopUpdateState
    data class Failed(val message: String) : DesktopUpdateState
}

private data class StagedDesktopUpdate(
    val ready: DesktopUpdateState.Ready,
    val gitHubTag: String? = null,
    val gitHubMsiSha256: String? = null,
)

private data class GitHubPrereleaseInstallState(
    val appliedTag: String? = null,
    val appliedMsiSha256: String? = null,
    val appliedExeSha256: String? = null,
    val pendingTag: String? = null,
    val pendingMsiSha256: String? = null,
    val preInstallExeSha256: String? = null,
)

/**
 * Downloads an MSI completely in the background, then waits for a playback-safe moment before
 * handing installation to a detached PowerShell process. The app itself never tries to overwrite
 * files that are still mapped by the running process.
 */
class DesktopUpdateCoordinator(
    private val runtime: DesktopRuntime,
    private val playback: PlaybackController,
) {
    private val http = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(15))
        .build()
    private val updateDirectory = runtime.paths.cache.resolve("updates")
    private val gitHubStateFile = updateDirectory.resolve("github-prerelease-state.properties")
    private val checkMutex = Mutex()
    private val _state = MutableStateFlow<DesktopUpdateState>(DesktopUpdateState.Disabled)
    val state = _state.asStateFlow()
    private val _restartRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val restartRequests = _restartRequests.asSharedFlow()

    @Volatile
    private var staged: StagedDesktopUpdate? = null
    private val runningExecutableSha256: String? by lazy {
        currentExecutable()?.takeIf { Files.isRegularFile(it) }?.let(::sha256)
    }
    private val runningAppImage: RunningAppImage? by lazy {
        if (isLinux()) resolveRunningAppImage() else null
    }
    private val runningAppImageSha256: String? by lazy {
        runningAppImage?.targetFile?.takeIf { Files.isRegularFile(it) }?.let(::sha256)
    }

    fun start() {
        val baseUrl = DesktopBuildInfo.UPDATE_BASE_URL.trim().trimEnd('/')
        if (!canSelfInstall(baseUrl)) {
            if (isWindows()) {
                val currentExecutable = currentExecutable()
                val installedExecutable = installedExecutable()
                if (currentExecutable != null && installedExecutable != null && currentExecutable != installedExecutable) {
                    runtime.logger.info("Automatic updates disabled for non-installed build: $currentExecutable")
                }
            } else if (isLinux()) {
                runtime.logger.info("Automatic updates disabled: not running from a writable Linux AppImage")
            }
            _state.value = DesktopUpdateState.Disabled
            return
        }

        runtime.applicationScope.launch(Dispatchers.IO) {
            while (true) {
                runCheckLocked(baseUrl = baseUrl, allowSelfInstall = true)
                delay(UPDATE_CHECK_INTERVAL_MS)
            }
        }
    }

    fun checkNow() {
        val baseUrl = DesktopBuildInfo.UPDATE_BASE_URL.trim().trimEnd('/')
        val allowSelfInstall = canSelfInstall(baseUrl)
        runtime.applicationScope.launch(Dispatchers.IO) {
            runCheckLocked(baseUrl = baseUrl, allowSelfInstall = allowSelfInstall)
        }
    }

    private suspend fun runCheckLocked(
        baseUrl: String,
        allowSelfInstall: Boolean,
    ) {
        checkMutex.withLock {
            runCatching {
                val usePrereleases = runtime.settings.snapshot().githubPrereleaseUpdatesEnabled
                when {
                    isLinux() && usePrereleases -> checkLinuxGitHubPrerelease(allowSelfInstall)
                    isLinux() -> {
                        check(baseUrl.isNotBlank()) { "Update base URL is not configured" }
                        checkAndStageLinuxR2(baseUrl, allowSelfInstall)
                    }
                    usePrereleases -> checkGitHubPrerelease(allowSelfInstall)
                    else -> {
                        check(baseUrl.isNotBlank()) { "Update base URL is not configured" }
                        checkAndStageR2(baseUrl, allowSelfInstall)
                    }
                }
            }.onFailure { failure ->
                runtime.logger.warning("Update check failed: ${failure.message}")
                _state.value = DesktopUpdateState.Failed(failure.message ?: "Update check failed")
            }
        }
    }

    suspend fun launchInstallerHandoff(): Boolean = withContext(Dispatchers.IO) {
        val stagedUpdate = staged ?: return@withContext false
        if (isLinux()) {
            return@withContext launchLinuxAppImageHandoff(stagedUpdate.ready)
        }
        val ready = stagedUpdate.ready
        val executable = installedExecutable() ?: return@withContext false
        Files.createDirectories(updateDirectory)
        if (!stagedUpdate.gitHubTag.isNullOrBlank()) {
            val currentState = loadAndReconcileGitHubState()
            saveGitHubState(
                currentState.copy(
                    pendingTag = stagedUpdate.gitHubTag,
                    pendingMsiSha256 = stagedUpdate.gitHubMsiSha256,
                    preInstallExeSha256 = runningExecutableSha256,
                ),
            )
        }
        val script = updateDirectory.resolve("apply-${sanitizeVersion(ready.version)}.ps1")
        Files.writeString(script, handoffScript(ready.msi, executable, ProcessHandle.current().pid()))

        runCatching {
            ProcessBuilder(
                "powershell.exe",
                "-NoProfile",
                "-NonInteractive",
                "-WindowStyle",
                "Hidden",
                "-ExecutionPolicy",
                "Bypass",
                "-File",
                script.toAbsolutePath().toString(),
            )
                .redirectInput(ProcessBuilder.Redirect.PIPE)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
            true
        }.getOrElse { failure ->
            runtime.logger.warning("Could not launch updater handoff: ${failure.message}")
            false
        }
    }

    private fun launchLinuxAppImageHandoff(ready: DesktopUpdateState.Ready): Boolean {
        val appImage = runningAppImage ?: return false
        if (!appImage.isWritableTarget()) {
            runtime.logger.warning("Cannot update AppImage at read-only path: ${appImage.targetFile}")
            return false
        }
        Files.createDirectories(updateDirectory)
        val script = updateDirectory.resolve("apply-${sanitizeVersion(ready.version)}.sh")
        Files.writeString(
            script,
            linuxAppImageHandoffScript(
                stagedAppImage = ready.msi,
                targetAppImage = appImage.targetFile,
                launchAppImage = appImage.launchFile,
                pid = ProcessHandle.current().pid(),
            ),
        )
        script.toFile().setExecutable(true, true)

        return runCatching {
            val setsid = listOf("/usr/bin/setsid", "/bin/setsid").firstOrNull { Files.isExecutable(Path.of(it)) }
            val command =
                if (setsid != null) {
                    listOf(setsid, "/bin/sh", script.toAbsolutePath().toString())
                } else {
                    listOf("/bin/sh", script.toAbsolutePath().toString())
                }
            ProcessBuilder(command)
                .redirectInput(ProcessBuilder.Redirect.from(Path.of("/dev/null").toFile()))
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
            true
        }.getOrElse { failure ->
            runtime.logger.warning("Could not launch Linux AppImage updater handoff: ${failure.message}")
            false
        }
    }

    private suspend fun checkAndStageLinuxR2(
        baseUrl: String,
        allowSelfInstall: Boolean,
    ) {
        _state.value = DesktopUpdateState.Checking
        val manifestUri = URI.create("$baseUrl/latest.json")
        val arch = currentLinuxArch()
        val manifest = parseLinuxUpdateManifest(fetchJsonText(manifestUri, gitHubHeaders = false), arch = arch)
        if (manifest == null) {
            _state.value = DesktopUpdateState.UpToDate
            return
        }
        val currentSha256 = if (allowSelfInstall) runningAppImageSha256 else null
        if (
            !shouldStageLinuxAppImageUpdate(
                manifestVersion = manifest.version,
                currentVersion = DesktopBuildInfo.VERSION,
                expectedAppImageSha256 = manifest.appImageSha256,
                currentAppImageSha256 = currentSha256,
            )
        ) {
            _state.value = DesktopUpdateState.UpToDate
            return
        }

        val downloadUri = manifestUri.resolve(manifest.downloadPathOrUrl)
        if (!allowSelfInstall) {
            _state.value =
                DesktopUpdateState.Available(
                    version = manifest.version,
                    releaseUrl = downloadUri.toString(),
                    prerelease = false,
                )
            return
        }

        stageLinuxAppImage(
            displayVersion = manifest.version,
            fileStem = "${manifest.version}-${manifest.arch}",
            downloadUri = downloadUri,
            expectedSha256 = manifest.appImageSha256,
        )
    }

    private suspend fun checkLinuxGitHubPrerelease(allowSelfInstall: Boolean) {
        _state.value = DesktopUpdateState.Checking
        val apiUri = URI.create(gitHubReleasesApiUrl(DesktopBuildInfo.GITHUB_RELEASES_REPOSITORY, perPage = 30))
        val releasesJson = fetchJsonText(apiUri, gitHubHeaders = true)
        val arch = currentLinuxArch()
        val release =
            parseGitHubLinuxAppImageRelease(releasesJson, arch = arch, includePrereleases = true)
                ?: error("No Linux AppImage ($arch) release found on ${DesktopBuildInfo.GITHUB_RELEASES_REPOSITORY}")
        val shouldUpdate =
            shouldStageLinuxGitHubAppImageRelease(
                release = release,
                currentVersion = DesktopBuildInfo.VERSION,
                currentAppImageSha256 = runningAppImageSha256,
                currentCommitSha = DesktopBuildInfo.COMMIT_SHA,
            )
        if (!shouldUpdate) {
            _state.value = DesktopUpdateState.UpToDate
            return
        }

        val displayVersion = releaseVersionName(release)
        if (!allowSelfInstall) {
            _state.value =
                DesktopUpdateState.Available(
                    version = displayVersion,
                    releaseUrl = release.htmlUrl,
                    prerelease = release.prerelease,
                )
            return
        }

        val downloadUrl = release.downloadUrl?.takeIf(String::isNotBlank)
            ?: error("GitHub release ${release.tagName} has no Linux AppImage asset")
        val expectedSha256 = release.sha256?.trim()?.lowercase()?.takeIf(::isValidSha256Hex)
            ?: error("GitHub release ${release.tagName} is missing a valid AppImage SHA-256 checksum")

        stageLinuxAppImage(
            displayVersion = displayVersion,
            fileStem = release.tagName,
            downloadUri = URI.create(downloadUrl),
            expectedSha256 = expectedSha256,
        )
    }

    private suspend fun stageLinuxAppImage(
        displayVersion: String,
        fileStem: String,
        downloadUri: URI,
        expectedSha256: String,
    ) {
        Files.createDirectories(updateDirectory)
        val destination = updateDirectory.resolve("ArchiveTune-${sanitizeVersion(fileStem)}.AppImage")
        if (!Files.isRegularFile(destination) || sha256(destination) != expectedSha256) {
            _state.value = DesktopUpdateState.Downloading(displayVersion)
            download(downloadUri, destination)
            val actualSha256 = sha256(destination)
            check(actualSha256 == expectedSha256) {
                "Downloaded AppImage update failed SHA-256 verification"
            }
        }
        destination.toFile().setExecutable(true, false)

        val ready = DesktopUpdateState.Ready(displayVersion, destination)
        staged = StagedDesktopUpdate(ready = ready)
        _state.value = ready
        waitForSafeRestart()
    }

    private suspend fun checkGitHubPrerelease(allowSelfInstall: Boolean) {
        _state.value = DesktopUpdateState.Checking
        val apiUri = URI.create(gitHubReleasesApiUrl(DesktopBuildInfo.GITHUB_RELEASES_REPOSITORY, perPage = 30))
        val releasesJson = fetchJsonText(apiUri, gitHubHeaders = true)
        val release =
            parseGitHubDesktopRelease(releasesJson, includePrereleases = true)
                ?: error("No Windows installer release found on ${DesktopBuildInfo.GITHUB_RELEASES_REPOSITORY}")
        val installState = loadAndReconcileGitHubState()
        val shouldUpdate =
            shouldStageDesktopGitHubRelease(
                release = release,
                currentVersion = DesktopBuildInfo.VERSION,
                currentCommitSha = DesktopBuildInfo.COMMIT_SHA,
                lastInstalledTag = installState.appliedTag,
                lastInstalledMsiSha256 = installState.appliedMsiSha256,
            )
        if (!shouldUpdate) {
            _state.value = DesktopUpdateState.UpToDate
            return
        }

        val displayVersion = releaseVersionName(release)
        if (!allowSelfInstall) {
            _state.value =
                DesktopUpdateState.Available(
                    version = displayVersion,
                    releaseUrl = release.htmlUrl,
                    prerelease = release.prerelease,
                )
            return
        }

        val downloadUrl = release.downloadUrl?.takeIf(String::isNotBlank)
            ?: error("GitHub release ${release.tagName} has no Windows MSI asset")
        val expectedSha256 = release.sha256?.trim()?.lowercase()?.takeIf(::isValidSha256Hex)
            ?: error("GitHub release ${release.tagName} is missing a valid MSI SHA-256 checksum")

        Files.createDirectories(updateDirectory)
        val destination = updateDirectory.resolve("ArchiveTune-${sanitizeVersion(release.tagName)}.msi")
        if (!Files.isRegularFile(destination) || sha256(destination) != expectedSha256) {
            _state.value = DesktopUpdateState.Downloading(displayVersion)
            download(URI.create(downloadUrl), destination)
            val actualSha256 = sha256(destination)
            check(actualSha256 == expectedSha256) {
                "Downloaded GitHub release failed SHA-256 verification"
            }
        }

        val ready = DesktopUpdateState.Ready(displayVersion, destination)
        staged =
            StagedDesktopUpdate(
                ready = ready,
                gitHubTag = release.tagName,
                gitHubMsiSha256 = expectedSha256,
            )
        _state.value = ready
        waitForSafeRestart()
    }

    private suspend fun checkAndStageR2(
        baseUrl: String,
        allowSelfInstall: Boolean,
    ) {
        _state.value = DesktopUpdateState.Checking
        val manifestUri = URI.create("$baseUrl/latest.json")
        val manifest = parseDesktopUpdateManifest(fetchJsonText(manifestUri, gitHubHeaders = false))
        val version = manifest.version
        val expectedExecutableSha256 = if (allowSelfInstall) manifest.exeSha256 else null
        val currentExecutableSha256 = expectedExecutableSha256?.let {
            runningExecutableSha256 ?: error("Could not hash the running ArchiveTune executable")
        }
        if (!shouldStageDesktopUpdate(
                manifestVersion = version,
                currentVersion = DesktopBuildInfo.VERSION,
                expectedExecutableSha256 = expectedExecutableSha256,
                currentExecutableSha256 = currentExecutableSha256,
            )
        ) {
            _state.value = DesktopUpdateState.UpToDate
            return
        }

        val downloadUri = manifestUri.resolve(manifest.downloadPathOrUrl)
        if (!allowSelfInstall) {
            _state.value =
                DesktopUpdateState.Available(
                    version = version,
                    releaseUrl = downloadUri.toString(),
                    prerelease = false,
                )
            return
        }

        val expectedSha256 = manifest.msiSha256

        Files.createDirectories(updateDirectory)
        val destination = updateDirectory.resolve("ArchiveTune-${sanitizeVersion(version)}.msi")
        if (!Files.isRegularFile(destination) || sha256(destination) != expectedSha256) {
            _state.value = DesktopUpdateState.Downloading(version)
            download(downloadUri, destination)
            val actualSha256 = sha256(destination)
            check(actualSha256 == expectedSha256) {
                "Downloaded update failed SHA-256 verification"
            }
        }

        val ready = DesktopUpdateState.Ready(version, destination)
        staged = StagedDesktopUpdate(ready = ready)
        _state.value = ready
        waitForSafeRestart()
    }

    private fun canSelfInstall(baseUrl: String): Boolean {
        if (isLinux()) {
            val appImage = runningAppImage ?: return false
            val needsBaseUrl = !runtime.settings.snapshot().githubPrereleaseUpdatesEnabled
            return (!needsBaseUrl || baseUrl.isNotBlank()) && appImage.isWritableTarget()
        }
        val installedExecutable = installedExecutable()
        val currentExecutable = currentExecutable()
        return isWindows() &&
            baseUrl.isNotBlank() &&
            installedExecutable != null &&
            currentExecutable != null &&
            currentExecutable == installedExecutable
    }

    private fun loadAndReconcileGitHubState(): GitHubPrereleaseInstallState {
        if (!Files.isRegularFile(gitHubStateFile)) return GitHubPrereleaseInstallState()
        val loaded = runCatching {
            val props = Properties().apply { Files.newInputStream(gitHubStateFile).use(::load) }
            GitHubPrereleaseInstallState(
                appliedTag = props.getProperty("appliedTag")?.takeIf(String::isNotBlank),
                appliedMsiSha256 = props.getProperty("appliedMsiSha256")?.takeIf(String::isNotBlank),
                appliedExeSha256 = props.getProperty("appliedExeSha256")?.takeIf(String::isNotBlank),
                pendingTag = props.getProperty("pendingTag")?.takeIf(String::isNotBlank),
                pendingMsiSha256 = props.getProperty("pendingMsiSha256")?.takeIf(String::isNotBlank),
                preInstallExeSha256 = props.getProperty("preInstallExeSha256")?.takeIf(String::isNotBlank),
            )
        }.getOrDefault(GitHubPrereleaseInstallState())

        val currentExe = runningExecutableSha256
        if (
            !loaded.pendingTag.isNullOrBlank() &&
            !currentExe.isNullOrBlank() &&
            !loaded.preInstallExeSha256.isNullOrBlank() &&
            currentExe != loaded.preInstallExeSha256
        ) {
            val promoted =
                GitHubPrereleaseInstallState(
                    appliedTag = loaded.pendingTag,
                    appliedMsiSha256 = loaded.pendingMsiSha256,
                    appliedExeSha256 = currentExe,
                )
            saveGitHubState(promoted)
            return promoted
        }
        return loaded
    }

    private fun saveGitHubState(state: GitHubPrereleaseInstallState) {
        runCatching {
            Files.createDirectories(updateDirectory)
            val props = Properties().apply {
                state.appliedTag?.let { setProperty("appliedTag", it) }
                state.appliedMsiSha256?.let { setProperty("appliedMsiSha256", it) }
                state.appliedExeSha256?.let { setProperty("appliedExeSha256", it) }
                state.pendingTag?.let { setProperty("pendingTag", it) }
                state.pendingMsiSha256?.let { setProperty("pendingMsiSha256", it) }
                state.preInstallExeSha256?.let { setProperty("preInstallExeSha256", it) }
            }
            Files.newOutputStream(gitHubStateFile).use { output ->
                props.store(output, "ArchiveTune GitHub prerelease updater state")
            }
        }
    }

    private suspend fun waitForSafeRestart() {
        val baseline = playback.state.value
        if (!baseline.isPlaying || baseline.currentItem == null) {
            _restartRequests.emit(Unit)
            return
        }

        val baselineIndex = baseline.currentIndex
        val baselineId = baseline.currentItem?.metadata?.id
        playback.state.first { snapshot ->
            val trackChanged =
                snapshot.currentIndex != baselineIndex || snapshot.currentItem?.metadata?.id != baselineId
            val playbackStopped = !snapshot.isPlaying && snapshot.currentItem == null
            trackChanged || playbackStopped
        }
        _restartRequests.emit(Unit)
    }

    private fun fetchJsonText(
        uri: URI,
        gitHubHeaders: Boolean,
    ): String {
        val builder = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(20))
            .header("Accept", if (gitHubHeaders) "application/vnd.github+json" else "application/json")
            .header("User-Agent", "ArchiveTune")
            .GET()
        if (gitHubHeaders) {
            builder.header("X-GitHub-Api-Version", "2022-11-28")
        }
        val response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() in 200..299) { "Update manifest HTTP ${response.statusCode()}" }
        return response.body()
    }

    private fun download(uri: URI, destination: Path) {
        val temporary = destination.resolveSibling("${destination.fileName}.part")
        Files.deleteIfExists(temporary)
        val request = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofMinutes(10))
            .header("User-Agent", "ArchiveTune")
            .GET()
            .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofFile(temporary))
        check(response.statusCode() in 200..299) { "Update download HTTP ${response.statusCode()}" }
        Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun handoffScript(msi: Path, executable: Path, pid: Long): String {
        val msiPath = powershellSingleQuoted(msi.toAbsolutePath().toString())
        val executablePath = powershellSingleQuoted(executable.toAbsolutePath().toString())
        return """
            ${'$'}ErrorActionPreference = 'SilentlyContinue'
            Wait-Process -Id $pid
            ${'$'}installer = Start-Process -FilePath "${'$'}env:SystemRoot\System32\msiexec.exe" -ArgumentList @('/i', '$msiPath', '/qn', '/norestart') -Wait -PassThru
            Start-Process -FilePath '$executablePath'
            Remove-Item -LiteralPath ${'$'}MyInvocation.MyCommand.Path -Force
        """.trimIndent() + "\n"
    }

    private fun currentExecutable(): Path? =
        ProcessHandle.current().info().command().orElse(null)
            ?.let(Path::of)
            ?.toAbsolutePath()
            ?.normalize()

    private fun installedExecutable(): Path? =
        System.getenv("LOCALAPPDATA")
            ?.takeIf(String::isNotBlank)
            ?.let(Path::of)
            ?.resolve("ArchiveTune App")
            ?.resolve("ArchiveTune.exe")
            ?.toAbsolutePath()
            ?.normalize()

    private fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count > 0) digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sanitizeVersion(version: String): String = version.replace(Regex("[^A-Za-z0-9._-]"), "_")

    private fun powershellSingleQuoted(value: String): String = value.replace("'", "''")

    private fun isWindows(): Boolean = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)

    private fun isLinux(): Boolean = System.getProperty("os.name").startsWith("Linux", ignoreCase = true)

    private fun currentLinuxArch(): String = normalizeLinuxAppImageArch(System.getProperty("os.arch").orEmpty())

    private companion object {
        const val UPDATE_CHECK_INTERVAL_MS = 30L * 60L * 1000L
    }
}

internal data class RunningAppImage(
    val launchFile: Path,
    val targetFile: Path,
) {
    fun isWritableTarget(): Boolean =
        Files.isRegularFile(targetFile) && targetFile.parent?.let(Files::isWritable) == true
}

internal fun resolveRunningAppImage(
    appImageEnv: String? = System.getenv("APPIMAGE"),
): RunningAppImage? {
    val raw = appImageEnv?.trim()?.takeIf(String::isNotBlank) ?: return null
    val launchFile = runCatching { Path.of(raw).toAbsolutePath().normalize() }.getOrNull() ?: return null
    if (!Files.isRegularFile(launchFile)) return null
    val targetFile = runCatching { launchFile.toRealPath() }.getOrElse { launchFile }
    if (!Files.isRegularFile(targetFile)) return null
    return RunningAppImage(launchFile = launchFile, targetFile = targetFile)
}

internal fun posixSingleQuoted(value: String): String = "'" + value.replace("'", "'\\''") + "'"

internal fun linuxAppImageHandoffScript(
    stagedAppImage: Path,
    targetAppImage: Path,
    launchAppImage: Path,
    pid: Long,
): String {
    val staged = posixSingleQuoted(stagedAppImage.toAbsolutePath().toString())
    val target = posixSingleQuoted(targetAppImage.toAbsolutePath().toString())
    val launch = posixSingleQuoted(launchAppImage.toAbsolutePath().toString())
    return """
        #!/bin/sh
        set -eu
        PID=$pid
        STAGED=$staged
        TARGET=$target
        LAUNCH=$launch
        TARGET_DIR=${'$'}(dirname -- "${'$'}TARGET")
        TARGET_BASE=${'$'}(basename -- "${'$'}TARGET")
        TMP_TARGET="${'$'}TARGET_DIR/.${'$'}{TARGET_BASE}.update.${'$'}${'$'}"

        i=0
        while kill -0 "${'$'}PID" 2>/dev/null && [ "${'$'}i" -lt 150 ]; do
          sleep 0.2
          i=${'$'}((i + 1))
        done

        cp -f -- "${'$'}STAGED" "${'$'}TMP_TARGET"
        chmod 0755 -- "${'$'}TMP_TARGET"
        mv -f -- "${'$'}TMP_TARGET" "${'$'}TARGET"
        rm -f -- "${'$'}STAGED"

        unset APPIMAGE APPDIR ARGV0 OWD
        if command -v setsid >/dev/null 2>&1; then
          setsid "${'$'}LAUNCH" >/dev/null 2>&1 </dev/null &
        else
          nohup "${'$'}LAUNCH" >/dev/null 2>&1 </dev/null &
        fi
        rm -f -- "${'$'}0"
    """.trimIndent() + "\n"
}

internal fun shouldStageLinuxAppImageUpdate(
    manifestVersion: String,
    currentVersion: String,
    expectedAppImageSha256: String,
    currentAppImageSha256: String?,
): Boolean =
    sdkShouldStageLinuxAppImageUpdate(
        manifestVersion = manifestVersion,
        currentVersion = currentVersion,
        expectedAppImageSha256 = expectedAppImageSha256,
        currentAppImageSha256 = currentAppImageSha256,
    )

internal fun shouldStageLinuxGitHubAppImageRelease(
    release: UpdateReleaseRecord,
    currentVersion: String,
    currentAppImageSha256: String? = null,
    currentCommitSha: String? = null,
    lastInstalledTag: String? = null,
): Boolean =
    sdkShouldStageLinuxGitHubAppImageRelease(
        release = release,
        currentVersion = currentVersion,
        currentAppImageSha256 = currentAppImageSha256,
        currentCommitSha = currentCommitSha,
        lastInstalledTag = lastInstalledTag,
    )

internal fun compareVersions(left: String, right: String): Int =
    compareNumericVersionParts(left, right)

internal fun shouldStageDesktopUpdate(
    manifestVersion: String,
    currentVersion: String,
    expectedExecutableSha256: String?,
    currentExecutableSha256: String?,
): Boolean =
    sdkShouldStageDesktopUpdate(
        manifestVersion = manifestVersion,
        currentVersion = currentVersion,
        expectedExecutableSha256 = expectedExecutableSha256,
        currentExecutableSha256 = currentExecutableSha256,
    )

internal fun shouldStageDesktopGitHubRelease(
    release: UpdateReleaseRecord,
    currentVersion: String,
    currentCommitSha: String? = null,
    lastInstalledTag: String? = null,
    lastInstalledMsiSha256: String? = null,
): Boolean =
    sdkShouldStageDesktopGitHubRelease(
        release = release,
        currentVersion = currentVersion,
        currentCommitSha = currentCommitSha,
        lastInstalledTag = lastInstalledTag,
        lastInstalledMsiSha256 = lastInstalledMsiSha256,
    )
