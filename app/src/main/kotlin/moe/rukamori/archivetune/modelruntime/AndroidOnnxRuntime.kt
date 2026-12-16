/*
 * ArchiveTune (2026)
 * Ac Rukamori – github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.modelruntime

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtEpDevice
import ai.onnxruntime.OrtHardwareDevice
import ai.onnxruntime.OnnxTensorLike
import ai.onnxruntime.OrtProvider
import ai.onnxruntime.OrtSession
import ai.onnxruntime.providers.NNAPIFlags
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.util.EnumSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import timber.log.Timber

enum class AndroidOnnxProvider {
    QNN_HTP,
    WEBGPU,
    QNN_GPU,
    NNAPI,
    XNNPACK,
}

data class AndroidOnnxProviderAttempt(
    val provider: AndroidOnnxProvider,
    val available: Boolean,
    val selected: Boolean,
    val message: String,
    val durationMs: Long = 0L,
)

data class AndroidOnnxDiagnostics(
    val ortVersion: String?,
    val abi: String,
    val availableProviders: Set<String>,
    val attempts: List<AndroidOnnxProviderAttempt>,
    val selectedProvider: AndroidOnnxProvider?,
    val sessionCreateMs: Long? = null,
    val lastRunMs: Long? = null,
    val runCount: Long = 0L,
    val totalRunMs: Long = 0L,
) {
    fun summary(): String = buildString {
        append("ORT=").append(ortVersion ?: "unavailable")
        append(" ABI=").append(abi)
        append(" selected=").append(selectedProvider ?: "none")
        attempts.forEach { attempt ->
            append("; ").append(attempt.provider).append('=').append(attempt.message)
        }
    }
}

/** Optional graph contract check kept outside provider selection so this runtime is reusable. */
data class AndroidOnnxModelContract(
    val expectedInputs: Set<String> = emptySet(),
    val expectedOutputs: Set<String> = emptySet(),
)

class AndroidOnnxNoAcceleratorException(
    val diagnostics: AndroidOnnxDiagnostics,
) : IllegalStateException("No permitted Android ONNX execution provider could load the model. ${diagnostics.summary()}")

class AndroidOnnxSession internal constructor(
    val session: OrtSession,
    val diagnostics: AndroidOnnxDiagnostics,
) : AutoCloseable {
    fun run(inputs: Map<String, out OnnxTensorLike>): OrtSession.Result {
        val started = System.nanoTime()
        return try {
            session.run(inputs)
        } finally {
            AndroidOnnxRuntime.recordRun(diagnostics.selectedProvider, elapsedMs(started))
        }
    }

    override fun close() = session.close()
}

/**
 * Accelerator-first ORT session factory. Each accelerator is paired with XNNPACK in the same
 * session so unsupported graph fragments can use optimized CPU kernels without forcing the whole
 * model off the GPU/NPU. We first try with the default CPU EP disabled; only if every accelerated
 * + XNNPACK combination still has uncovered nodes do we allow the default CPU EP as a last resort.
 */
class AndroidOnnxRuntime(
    context: Context? = null,
) {
    private val appContext = context?.applicationContext

    fun createAcceleratedSession(
        model: File,
        contract: AndroidOnnxModelContract? = null,
        enableArenaAndThreads: Boolean = true,
    ): AndroidOnnxSession {
        require(model.isFile) { "ONNX model does not exist: ${model.absolutePath}" }
        val abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
        val hasVulkan11 = appContext?.let(::hasVulkan11Support) ?: true
        val environment = OrtEnvironment.getEnvironment()
        ensureWebGpuPluginRegistered(environment, appContext)
        val available = OrtEnvironment.getAvailableProviders()
        val webGpuEpDevices = discoverWebGpuEpDevices(environment)
        val availableProviderNames =
            buildSet {
                available.forEach { add(it.name) }
                if (webGpuEpDevices.isNotEmpty()) add(OrtProvider.WEBGPU.name)
            }
        val attempts = mutableListOf<AndroidOnnxProviderAttempt>()
        val totalStarted = System.nanoTime()
        val cacheKey = "${model.absolutePath}:${model.length()}"
        val cachedChoice = selectedProviderCache[cacheKey]
        val candidatePairs =
            buildList {
                if (cachedChoice != null) add(cachedChoice)
                for (allowCpu in listOf(false, true)) {
                    for (prov in providerOrder()) {
                        val pair = prov to allowCpu
                        if (pair != cachedChoice) add(pair)
                    }
                }
            }
        for ((provider, allowDefaultCpuFallback) in candidatePairs) {
                val ortProvider = provider.ortProvider()
                val platformReason = provider.platformRejectionReason(abi, Build.VERSION.SDK_INT, hasVulkan11)
                val providerPackaged =
                    ortProvider in available ||
                        (provider == AndroidOnnxProvider.WEBGPU && webGpuEpDevices.isNotEmpty())
                val providerAvailable = providerPackaged && platformReason == null
                if (!providerAvailable) {
                    if (!allowDefaultCpuFallback) {
                        attempts +=
                            AndroidOnnxProviderAttempt(
                                provider = provider,
                                available = false,
                                selected = false,
                                message = if (!providerPackaged) "not present in packaged ORT" else checkNotNull(platformReason),
                            )
                        publishDiagnostics(environment.version, abi, availableProviderNames, attempts, null, totalStarted)
                    }
                    continue
                }

                val addXnnpackFallback =
                    provider != AndroidOnnxProvider.XNNPACK &&
                        OrtProvider.XNNPACK in available &&
                        AndroidOnnxProvider.XNNPACK.platformRejectionReason(abi, Build.VERSION.SDK_INT, hasVulkan11) == null
                val options = OrtSession.SessionOptions()
                val attemptStarted = System.nanoTime()
                try {
                    configureCommonOptions(options, allowDefaultCpuFallback, enableArenaAndThreads)
                    configureProvider(options, provider, webGpuEpDevices)
                    if (addXnnpackFallback) configureProvider(options, AndroidOnnxProvider.XNNPACK, webGpuEpDevices)
                    val session = environment.createSession(model.absolutePath, options)
                    val missingInputs = contract?.expectedInputs.orEmpty() - session.inputNames
                    val missingOutputs = contract?.expectedOutputs.orEmpty() - session.outputNames
                    if (missingInputs.isNotEmpty() || missingOutputs.isNotEmpty()) {
                        session.close()
                        error("Unexpected ONNX graph contract; missing inputs=$missingInputs outputs=$missingOutputs")
                    }
                    val durationMs = elapsedMs(attemptStarted)
                    val chainMessage = buildString {
                        append("loaded")
                        if (addXnnpackFallback) append(" + XNNPACK fallback")
                        if (allowDefaultCpuFallback) append(" + CPU last-resort") else append("; CPU fallback disabled")
                    }
                    attempts += AndroidOnnxProviderAttempt(provider, true, true, chainMessage, durationMs)
                    val diagnostics =
                        AndroidOnnxDiagnostics(
                            ortVersion = environment.version,
                            abi = abi.ifBlank { "unknown" },
                            availableProviders = availableProviderNames,
                            attempts = attempts.toList(),
                            selectedProvider = provider,
                            sessionCreateMs = elapsedMs(totalStarted),
                        )
                    _diagnostics.value = diagnostics
                    Timber.tag(LOG_TAG).i("provider selected in %d ms: %s", diagnostics.sessionCreateMs, diagnostics.summary())
                    selectedProviderCache[cacheKey] = provider to allowDefaultCpuFallback
                    return AndroidOnnxSession(session, diagnostics)
                } catch (error: Throwable) {
                    val fallbackSuffix =
                        buildString {
                            if (addXnnpackFallback) append(" [XNNPACK fallback enabled]")
                            append(if (allowDefaultCpuFallback) " [CPU last-resort enabled]" else " [CPU fallback disabled]")
                        }
                    attempts +=
                        AndroidOnnxProviderAttempt(
                            provider = provider,
                            available = true,
                            selected = false,
                            message = error.rootMessage() + fallbackSuffix,
                            durationMs = elapsedMs(attemptStarted),
                        )
                    publishDiagnostics(environment.version, abi, availableProviderNames, attempts, null, totalStarted)
                    Timber.tag(LOG_TAG).w(error, "provider %s rejected model after %d ms", provider, attempts.last().durationMs)
                } finally {
                    options.close()
                }
        }
        val diagnostics = publishDiagnostics(environment.version, abi, availableProviderNames, attempts, null, totalStarted)
        throw AndroidOnnxNoAcceleratorException(diagnostics)
    }

    /**
     * Fast ARM64 XNNPACK/MLAS CPU session for quantized (`MatMulNBits`) dynamic-shape models
     * (mmBERT line extractor and ZIPA dual-vocal aligner). On mobile GPUs (e.g. Adreno 740),
     * Dawn WebGPU is 2.6x-3.6x slower on quantized dynamic-shape transformers and blocks the
     * shared Vulkan queue used by SurfaceFlinger/HWUI, causing multi-second system-wide jank.
     * Capping threads at [maxThreads] leaves half the cores free for 120 Hz UI/audio.
     */
    fun createQuantizedCpuSession(
        model: File,
        contract: AndroidOnnxModelContract? = null,
        maxThreads: Int = 6,
    ): AndroidOnnxSession {
        require(model.isFile) { "ONNX model does not exist: ${model.absolutePath}" }
        val abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
        val environment = OrtEnvironment.getEnvironment()
        val available = OrtEnvironment.getAvailableProviders()
        val availableNames = available.map(OrtProvider::name).toSet()
        val threads = optimalComputeThreads(maxCap = maxThreads.coerceAtLeast(2))
        val started = System.nanoTime()
        val hasXnnpack = OrtProvider.XNNPACK in available
        val session = createCpuSessionWithOptCache(environment, model, threads, hasXnnpack)
        try {
            val missingInputs = contract?.expectedInputs.orEmpty() - session.inputNames
            val missingOutputs = contract?.expectedOutputs.orEmpty() - session.outputNames
            if (missingInputs.isNotEmpty() || missingOutputs.isNotEmpty()) {
                session.close()
                error("Unexpected ONNX graph contract; missing inputs=$missingInputs outputs=$missingOutputs")
            }
            val durationMs = elapsedMs(started)
            val selected = AndroidOnnxProvider.XNNPACK
            val attempt =
                AndroidOnnxProviderAttempt(
                    provider = selected,
                    available = hasXnnpack,
                    selected = true,
                    message = "loaded quantized CPU (${if (hasXnnpack) "XNNPACK+MLAS" else "MLAS"}, threads=$threads, ALL_OPT)",
                    durationMs = durationMs,
                )
            val diagnostics =
                AndroidOnnxDiagnostics(
                    ortVersion = environment.version,
                    abi = abi.ifBlank { "unknown" },
                    availableProviders = availableNames,
                    attempts = listOf(attempt),
                    selectedProvider = selected,
                    sessionCreateMs = durationMs,
                )
            _diagnostics.value = diagnostics
            Timber.tag(LOG_TAG).i("quantized CPU session ready in %d ms: %s", durationMs, diagnostics.summary())
            return AndroidOnnxSession(session, diagnostics)
        } catch (t: Throwable) {
            runCatching { session.close() }
            throw t
        }
    }

    fun createFastCpuSession(
        model: File,
        contract: AndroidOnnxModelContract? = null,
    ): OrtSession {
        require(model.isFile) { "ONNX model does not exist: ${model.absolutePath}" }
        val environment = OrtEnvironment.getEnvironment()
        val available = OrtEnvironment.getAvailableProviders()
        val threads = optimalComputeThreads(maxCap = 6)
        val session = createCpuSessionWithOptCache(environment, model, threads, OrtProvider.XNNPACK in available)
        val missingInputs = contract?.expectedInputs.orEmpty() - session.inputNames
        val missingOutputs = contract?.expectedOutputs.orEmpty() - session.outputNames
        if (missingInputs.isNotEmpty() || missingOutputs.isNotEmpty()) {
            session.close()
            error("Unexpected ONNX graph contract; missing inputs=$missingInputs outputs=$missingOutputs")
        }
        return session
    }

    private fun createCpuSessionWithOptCache(
        environment: OrtEnvironment,
        model: File,
        threads: Int,
        hasXnnpack: Boolean,
    ): OrtSession {
        val cacheDir = appContext?.cacheDir?.let { File(it, "ort-opt") }
        val optFile =
            cacheDir?.let { dir ->
                val ver = (environment.version ?: "ort").replace(Regex("[^A-Za-z0-9._-]"), "_")
                File(dir, "${model.name}_${model.length()}_${model.lastModified()}_$ver.opt.onnx")
            }
        if (optFile != null && optFile.isFile && optFile.length() > 0L) {
            val cachedSession =
                runCatching {
                    OrtSession.SessionOptions().use { opts ->
                        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
                        opts.setMemoryPatternOptimization(true)
                        opts.setCPUArenaAllocator(true)
                        opts.setInterOpNumThreads(1)
                        opts.setIntraOpNumThreads(threads)
                        opts.addConfigEntry(INTRA_OP_SPINNING_KEY, "1")
                        if (hasXnnpack) {
                            runCatching { opts.addXnnpack(mapOf("intra_op_num_threads" to threads.toString())) }
                        }
                        environment.createSession(optFile.absolutePath, opts)
                    }
                }.onFailure {
                    runCatching { optFile.delete() }
                }.getOrNull()
            if (cachedSession != null) return cachedSession
        }

        val tmpFile =
            if (optFile != null && cacheDir != null) {
                runCatching { cacheDir.mkdirs() }
                File(cacheDir, "${optFile.name}.${System.nanoTime()}.tmp")
            } else {
                null
            }
        return OrtSession.SessionOptions().use { opts ->
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            opts.setMemoryPatternOptimization(true)
            opts.setCPUArenaAllocator(true)
            opts.setInterOpNumThreads(1)
            opts.setIntraOpNumThreads(threads)
            opts.addConfigEntry(INTRA_OP_SPINNING_KEY, "1")
            if (tmpFile != null) {
                runCatching { opts.setOptimizedModelFilePath(tmpFile.absolutePath) }
            }
            if (hasXnnpack) {
                runCatching { opts.addXnnpack(mapOf("intra_op_num_threads" to threads.toString())) }
            }
            environment.createSession(model.absolutePath, opts).also {
                if (tmpFile != null && optFile != null && tmpFile.isFile && tmpFile.length() > 0L) {
                    if (!tmpFile.renameTo(optFile)) runCatching { tmpFile.delete() }
                } else {
                    runCatching { tmpFile?.delete() }
                }
            }
        }
    }

    private fun publishDiagnostics(
        version: String?,
        abi: String,
        available: Set<String>,
        attempts: List<AndroidOnnxProviderAttempt>,
        selected: AndroidOnnxProvider?,
        startedNanos: Long,
    ): AndroidOnnxDiagnostics =
        AndroidOnnxDiagnostics(
            ortVersion = version,
            abi = abi.ifBlank { "unknown" },
            availableProviders = available,
            attempts = attempts.toList(),
            selectedProvider = selected,
            sessionCreateMs = elapsedMs(startedNanos),
        ).also { _diagnostics.value = it }

    private fun configureCommonOptions(
        options: OrtSession.SessionOptions,
        allowDefaultCpuFallback: Boolean,
        enableArenaAndThreads: Boolean,
    ) {
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        options.setMemoryPatternOptimization(enableArenaAndThreads)
        options.setCPUArenaAllocator(enableArenaAndThreads)
        options.setInterOpNumThreads(1)
        val intraThreads = if (enableArenaAndThreads) optimalComputeThreads(maxCap = 6) else 1
        options.setIntraOpNumThreads(intraThreads)
        if (!allowDefaultCpuFallback) options.addConfigEntry(DISABLE_CPU_FALLBACK_KEY, "1")
        options.addConfigEntry(INTRA_OP_SPINNING_KEY, if (enableArenaAndThreads) "1" else "0")
    }

    private fun configureProvider(
        options: OrtSession.SessionOptions,
        provider: AndroidOnnxProvider,
        webGpuEpDevices: List<OrtEpDevice>,
    ) {
        when (provider) {
            AndroidOnnxProvider.QNN_HTP ->
                options.addQnn(
                    linkedMapOf(
                        "backend_path" to "libQnnHtp.so",
                        "htp_performance_mode" to "burst",
                        "enable_htp_fp16_precision" to "1",
                        // Keep graph I/O quantization away from CPU EP as well.
                        "offload_graph_io_quantization" to "0",
                    ),
                )

            AndroidOnnxProvider.WEBGPU -> {
                if (webGpuEpDevices.isNotEmpty()) {
                    val hardwareGpu =
                        webGpuEpDevices.firstOrNull { epDevice ->
                            val hw = epDevice.device
                            hw.type == OrtHardwareDevice.OrtHardwareDeviceType.GPU &&
                                !isSoftwareWebGpuAdapter(hw.vendor, hw.metadata.values)
                        }
                    if (hardwareGpu == null) {
                        error("WebGPU only discovered software adapter(s)")
                    }
                    options.addExecutionProvider(listOf(hardwareGpu), emptyMap())
                } else {
                    options.addWebGPU(emptyMap())
                }
            }

            AndroidOnnxProvider.QNN_GPU ->
                options.addQnn(
                    linkedMapOf(
                        "backend_path" to "libQnnGpu.so",
                    ),
                )

            AndroidOnnxProvider.NNAPI -> options.addNnapi(EnumSet.of(NNAPIFlags.CPU_DISABLED))
            AndroidOnnxProvider.XNNPACK ->
                options.addXnnpack(
                    mapOf(
                        "intra_op_num_threads" to optimalComputeThreads(maxCap = 6).toString(),
                    ),
                )
        }
    }

    companion object {
        private const val LOG_TAG = "OnnxRuntime"
        private const val WEBGPU_EP_NAME = "WebGpuExecutionProvider"
        private const val WEBGPU_PLUGIN_LIBRARY = "libonnxruntime_providers_webgpu.so"
        private const val VULKAN_VERSION_1_1 = 0x401000
        const val DISABLE_CPU_FALLBACK_KEY = "session.disable_cpu_ep_fallback"
        const val INTRA_OP_SPINNING_KEY = "session.intra_op.allow_spinning"

        private val webGpuPluginAttempted = AtomicBoolean(false)
        private val selectedProviderCache = ConcurrentHashMap<String, Pair<AndroidOnnxProvider, Boolean>>()
        private val detectedPerformanceCores: Int by lazy { detectPerformanceCoreCount() }

        fun optimalComputeThreads(maxCap: Int = 6): Int =
            detectedPerformanceCores.coerceIn(2, maxCap.coerceAtLeast(2))

        private fun detectPerformanceCoreCount(): Int {
            val total = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
            val freqs =
                runCatching {
                    (0 until total).mapNotNull { cpu ->
                        File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq")
                            .takeIf(File::isFile)
                            ?.readText()
                            ?.trim()
                            ?.toLongOrNull()
                    }
                }.getOrDefault(emptyList())
            if (freqs.size == total) {
                val peak = freqs.maxOrNull() ?: 0L
                val min = freqs.minOrNull() ?: 0L
                if (peak > min && peak > 0L) {
                    val threshold = (peak * 0.80).toLong()
                    val bigCores = freqs.count { it >= threshold }
                    if (bigCores in 2..total) return bigCores
                }
            }
            return (total - 2).coerceIn(2, 6)
        }

        private val _diagnostics =
            MutableStateFlow(
                AndroidOnnxDiagnostics(
                    ortVersion = null,
                    abi = "uninitialized",
                    availableProviders = emptySet(),
                    attempts = emptyList(),
                    selectedProvider = null,
                ),
            )
        val diagnostics: StateFlow<AndroidOnnxDiagnostics> = _diagnostics.asStateFlow()

        private fun hasVulkan11Support(context: Context): Boolean =
            context.packageManager.hasSystemFeature(
                PackageManager.FEATURE_VULKAN_HARDWARE_VERSION,
                VULKAN_VERSION_1_1,
            )

        private fun ensureWebGpuPluginRegistered(
            environment: OrtEnvironment,
            context: Context?,
        ) {
            if (!webGpuPluginAttempted.compareAndSet(false, true)) return
            val nativeLibDir = context?.applicationInfo?.nativeLibraryDir
            val candidate =
                nativeLibDir?.let { File(it, WEBGPU_PLUGIN_LIBRARY) }
                    ?.takeIf(File::isFile)
                    ?.absolutePath
                    ?: return
            runCatching {
                environment.registerExecutionProviderLibrary(WEBGPU_EP_NAME, candidate)
                Timber.tag(LOG_TAG).i("Registered WebGPU plugin EP from %s", candidate)
            }.onFailure { error ->
                Timber.tag(LOG_TAG).w(error, "Failed to register WebGPU plugin EP from %s", candidate)
            }
        }

        private fun discoverWebGpuEpDevices(environment: OrtEnvironment): List<OrtEpDevice> =
            runCatching {
                environment.epDevices.filter { it.epName == WEBGPU_EP_NAME }
            }.getOrDefault(emptyList())

        internal fun isSoftwareWebGpuAdapter(
            vendor: String?,
            metadataValues: Collection<String> = emptyList(),
        ): Boolean {
            val haystacks = buildList {
                if (!vendor.isNullOrBlank()) add(vendor)
                addAll(metadataValues)
            }
            return haystacks.any { value ->
                val lower = value.lowercase()
                lower.contains("llvmpipe") || lower.contains("swiftshader") || lower.contains("warp")
            }
        }

        internal fun recordRun(
            provider: AndroidOnnxProvider?,
            durationMs: Long,
        ) {
            _diagnostics.update { current ->
                if (provider == null || current.selectedProvider != provider) current else {
                    current.copy(
                        lastRunMs = durationMs,
                        runCount = current.runCount + 1L,
                        totalRunMs = current.totalRunMs + durationMs,
                    )
                }
            }
            Timber.tag(LOG_TAG).d("inference provider=%s duration=%d ms", provider, durationMs)
        }

        fun providerOrder(): List<AndroidOnnxProvider> =
            listOf(
                AndroidOnnxProvider.QNN_HTP,
                AndroidOnnxProvider.WEBGPU,
                AndroidOnnxProvider.QNN_GPU,
                AndroidOnnxProvider.NNAPI,
                AndroidOnnxProvider.XNNPACK,
            )

        /** Pure policy helper used by diagnostics/tests without loading ORT native libraries. */
        fun permittedProviderOrder(
            abi: String,
            sdkInt: Int,
            availableProviderNames: Set<String>,
            hasVulkan11: Boolean = true,
        ): List<AndroidOnnxProvider> =
            providerOrder().filter { provider ->
                provider.ortProvider().name in availableProviderNames &&
                    provider.platformRejectionReason(abi, sdkInt, hasVulkan11) == null
            }
    }
}

private fun AndroidOnnxProvider.ortProvider(): OrtProvider =
    when (this) {
        AndroidOnnxProvider.QNN_HTP -> OrtProvider.QNN
        AndroidOnnxProvider.WEBGPU -> OrtProvider.WEBGPU
        AndroidOnnxProvider.QNN_GPU -> OrtProvider.QNN
        AndroidOnnxProvider.NNAPI -> OrtProvider.NNAPI
        AndroidOnnxProvider.XNNPACK -> OrtProvider.XNNPACK
    }

private fun AndroidOnnxProvider.platformRejectionReason(
    abi: String,
    sdkInt: Int,
    hasVulkan11: Boolean,
): String? =
    when {
        this == AndroidOnnxProvider.QNN_HTP && abi != "arm64-v8a" -> "QNN HTP requires arm64-v8a"
        this == AndroidOnnxProvider.WEBGPU && abi != "arm64-v8a" -> "WebGPU requires arm64-v8a"
        this == AndroidOnnxProvider.WEBGPU && sdkInt < 29 -> "WebGPU Vulkan requires API 29+"
        this == AndroidOnnxProvider.WEBGPU && !hasVulkan11 -> "WebGPU requires Vulkan 1.1+"
        this == AndroidOnnxProvider.QNN_GPU && abi != "arm64-v8a" -> "QNN GPU requires arm64-v8a"
        this == AndroidOnnxProvider.NNAPI && sdkInt < 29 -> "NNAPI CPU_DISABLED requires API 29+"
        else -> null
    }

private fun elapsedMs(startedNanos: Long): Long =
    ((System.nanoTime() - startedNanos).coerceAtLeast(0L) / 1_000_000L)

private fun Throwable.rootMessage(): String {
    var current = this
    while (current.cause != null && current.cause !== current) current = current.cause!!
    return current.message?.lineSequence()?.firstOrNull()?.take(280) ?: current.javaClass.simpleName
}
