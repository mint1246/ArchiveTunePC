/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.curlimpersonate

import com.sun.jna.Memory
import com.sun.jna.NativeLibrary
import com.sun.jna.Platform
import com.sun.jna.Pointer
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.absolutePathString
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile

/**
 * Low-level flat-ABI JNA loader for `archivetune_curl_impersonate` + `libcurl-impersonate`.
 *
 * Intentionally avoids JNA `Structure`/`Union` and `Callback` proxies so the binding stays
 * deterministic and zero-config under GraalVM Native Image.
 */
internal class CurlImpersonateNative private constructor(
    private val library: NativeLibrary,
    val nativeDirectory: Path,
) {
    private val abiVersionFn = library.getFunction("at_curl_abi_version")
    private val initFn = library.getFunction("at_curl_init")
    private val versionFn = library.getFunction("at_curl_version")
    private val sessionCreateFn = library.getFunction("at_curl_session_create")
    private val sessionDestroyFn = library.getFunction("at_curl_session_destroy")
    private val sessionPerformFn = library.getFunction("at_curl_session_perform")
    private val responseStatusFn = library.getFunction("at_curl_response_status")
    private val responseBodyLenFn = library.getFunction("at_curl_response_body_len")
    private val responseCopyBodyFn = library.getFunction("at_curl_response_copy_body")
    private val responseHeadersFn = library.getFunction("at_curl_response_headers")
    private val responseFinalUrlFn = library.getFunction("at_curl_response_final_url")
    private val sessionLastErrorFn = library.getFunction("at_curl_session_last_error")

    fun abiVersion(): Int = abiVersionFn.invokeInt(emptyArray())

    fun init(libcurlPath: Path) {
        val errBuf = Memory(512L)
        errBuf.clear()
        val rc = initFn.invokeInt(arrayOf(libcurlPath.absolutePathString(), errBuf, 512))
        if (rc != 0) {
            val detail = errBuf.getString(0, "UTF-8").trim()
            throw CurlImpersonateException(
                detail.ifBlank { "Failed to initialize libcurl-impersonate from $libcurlPath" },
                nativeStatus = rc,
            )
        }
    }

    fun curlVersion(): String = versionFn.invokeString(emptyArray(), false).orEmpty()

    fun sessionCreate(cookieFile: String?, caBundlePath: String?): Pointer? =
        sessionCreateFn.invokePointer(arrayOf(cookieFile.orEmpty(), caBundlePath.orEmpty()))

    fun sessionDestroy(session: Pointer) {
        sessionDestroyFn.invokeVoid(arrayOf(session))
    }

    fun sessionPerform(
        session: Pointer,
        method: String,
        url: String,
        impersonate: String,
        defaultHeaders: Boolean,
        headersBlob: String,
        reqBody: Memory?,
        reqBodyLen: Int,
        connectTimeoutMs: Int,
        timeoutMs: Int,
        followRedirects: Boolean,
        maxRedirects: Int,
        maxResponseBytes: Int,
        verifySsl: Boolean,
    ): Int =
        sessionPerformFn.invokeInt(
            arrayOf(
                session,
                method,
                url,
                impersonate,
                if (defaultHeaders) 1 else 0,
                headersBlob,
                reqBody,
                reqBodyLen,
                connectTimeoutMs,
                timeoutMs,
                if (followRedirects) 1 else 0,
                maxRedirects,
                maxResponseBytes,
                if (verifySsl) 1 else 0,
            ),
        )

    fun responseStatus(session: Pointer): Int = responseStatusFn.invokeInt(arrayOf(session))

    fun responseBodyLen(session: Pointer): Int = responseBodyLenFn.invokeInt(arrayOf(session))

    fun responseCopyBody(session: Pointer, dst: Memory, dstLen: Int): Int =
        responseCopyBodyFn.invokeInt(arrayOf(session, dst, dstLen))

    fun responseHeaders(session: Pointer): String =
        responseHeadersFn.invokeString(arrayOf(session), false).orEmpty()

    fun responseFinalUrl(session: Pointer): String =
        responseFinalUrlFn.invokeString(arrayOf(session), false).orEmpty()

    fun sessionLastError(session: Pointer): String =
        sessionLastErrorFn.invokeString(arrayOf(session), false).orEmpty()

    companion object {
        private const val EXPECTED_ABI_VERSION = 1
        private val loadedByDir = ConcurrentHashMap<Path, CurlImpersonateNative>()

        fun findNativeDirectory(explicitDir: Path? = null): Path? {
            val platformDir = currentPlatformDirName() ?: return null
            val bridgeName = bridgeLibraryFileName() ?: return null
            val libcurlName = libcurlLibraryFileName() ?: return null

            val candidates = buildList {
                explicitDir?.let { add(it.toAbsolutePath().normalize()) }
                System.getProperty("archivetune.curlImpersonate.dir")
                    ?.takeIf(String::isNotBlank)
                    ?.let { add(Path.of(it).toAbsolutePath().normalize()) }
                System.getenv("ARCHIVETUNE_CURL_IMPERSONATE_DIR")
                    ?.takeIf(String::isNotBlank)
                    ?.let { add(Path.of(it).toAbsolutePath().normalize()) }
                System.getProperty("archivetune.app.dir")
                    ?.takeIf(String::isNotBlank)
                    ?.let { appDir ->
                        val base = Path.of(appDir).toAbsolutePath().normalize()
                        add(base.resolve("native/$platformDir/curl-impersonate"))
                        add(base.resolve("curl-impersonate"))
                    }
                // Also probe beside the running native-image executable when available.
                ProcessHandle.current().info().command().orElse(null)
                    ?.takeIf(String::isNotBlank)
                    ?.let { cmd ->
                        val exeDir = Path.of(cmd).toAbsolutePath().normalize().parent
                        if (exeDir != null) {
                            add(exeDir.resolve("native/$platformDir/curl-impersonate"))
                            add(exeDir.parent?.resolve("native/$platformDir/curl-impersonate"))
                        }
                    }
                // Development workspace roots
                var cursor: Path? = Path.of("").toAbsolutePath().normalize()
                repeat(4) {
                    val current = cursor
                    if (current != null) {
                        add(current.resolve("curl-impersonate/build/native/$platformDir"))
                        cursor = current.parent
                    }
                }
            }.filterNotNull().distinct()

            return candidates.firstOrNull { dir ->
                dir.resolve(bridgeName).isRegularFile() && dir.resolve(libcurlName).isRegularFile()
            }
        }

        fun load(explicitDir: Path? = null): CurlImpersonateNative {
            val dir = findNativeDirectory(explicitDir)
                ?: throw CurlImpersonateException(
                    "Could not locate curl-impersonate native libraries (${bridgeLibraryFileName()} + ${libcurlLibraryFileName()}). " +
                        "Set -Darchivetune.curlImpersonate.dir or build :curl-impersonate native assets.",
                )
            return loadedByDir.computeIfAbsent(dir) { resolvedDir ->
                val bridgePath = resolvedDir.resolve(bridgeLibraryFileName()!!)
                val libcurlPath = resolvedDir.resolve(libcurlLibraryFileName()!!)
                if (!bridgePath.exists() || !libcurlPath.exists()) {
                    throw CurlImpersonateException("Missing curl-impersonate native binaries in $resolvedDir")
                }
                val nativeLib = NativeLibrary.getInstance(bridgePath.absolutePathString())
                val binding = CurlImpersonateNative(nativeLib, resolvedDir)
                val abi = binding.abiVersion()
                if (abi != EXPECTED_ABI_VERSION) {
                    throw CurlImpersonateException(
                        "Unsupported archivetune_curl_impersonate ABI version $abi (expected $EXPECTED_ABI_VERSION)",
                    )
                }
                binding.init(libcurlPath)
                binding
            }
        }

        internal fun currentPlatformDirName(): String? {
            val arch = System.getProperty("os.arch").orEmpty().lowercase()
            val normArch = when (arch) {
                "amd64", "x86_64" -> "x64"
                "aarch64", "arm64" -> "arm64"
                else -> return null
            }
            return when {
                Platform.isWindows() -> "windows-$normArch"
                Platform.isLinux() -> "linux-$normArch"
                Platform.isMac() -> "macos-$normArch"
                else -> null
            }
        }

        internal fun bridgeLibraryFileName(): String? = when {
            Platform.isWindows() -> "archivetune-curl-impersonate.dll"
            Platform.isLinux() -> "libarchivetune_curl_impersonate.so"
            Platform.isMac() -> "libarchivetune_curl_impersonate.dylib"
            else -> null
        }

        internal fun libcurlLibraryFileName(): String? = when {
            Platform.isWindows() -> "libcurl-impersonate.dll"
            Platform.isLinux() -> "libcurl-impersonate.so"
            Platform.isMac() -> "libcurl-impersonate.dylib"
            else -> null
        }
    }
}
