/*
 * ArchiveTune (2026)
 * Ac Rukamori – github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.modelruntime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidOnnxRuntimeTest {
    private val allProviders = setOf("QNN", "WEBGPU", "NNAPI", "XNNPACK", "CPU")
    private val standardAndroidProviders = setOf("WEBGPU", "NNAPI", "XNNPACK", "CPU")

    @Test
    fun arm64_prefersQnnHtpThenWebGpuThenQnnGpuThenNnapiThenXnnpack() {
        assertEquals(
            listOf(
                AndroidOnnxProvider.QNN_HTP,
                AndroidOnnxProvider.WEBGPU,
                AndroidOnnxProvider.QNN_GPU,
                AndroidOnnxProvider.NNAPI,
                AndroidOnnxProvider.XNNPACK,
            ),
            AndroidOnnxRuntime.permittedProviderOrder("arm64-v8a", 35, allProviders),
        )
    }

    @Test
    fun arm64_standardAndroidOrtPrefersWebGpuThenNnapiThenXnnpack() {
        assertEquals(
            listOf(
                AndroidOnnxProvider.WEBGPU,
                AndroidOnnxProvider.NNAPI,
                AndroidOnnxProvider.XNNPACK,
            ),
            AndroidOnnxRuntime.permittedProviderOrder("arm64-v8a", 35, standardAndroidProviders),
        )
    }

    @Test
    fun arm64_withoutVulkan11_skipsWebGpu() {
        assertEquals(
            listOf(
                AndroidOnnxProvider.NNAPI,
                AndroidOnnxProvider.XNNPACK,
            ),
            AndroidOnnxRuntime.permittedProviderOrder("arm64-v8a", 35, standardAndroidProviders, hasVulkan11 = false),
        )
    }

    @Test
    fun nonArm64_stillAllowsNnapiAndXnnpackButNeverQnnOrWebGpu() {
        assertEquals(
            listOf(AndroidOnnxProvider.NNAPI, AndroidOnnxProvider.XNNPACK),
            AndroidOnnxRuntime.permittedProviderOrder("x86_64", 35, allProviders),
        )
    }

    @Test
    fun pre29_skipsWebGpuAndNnapi() {
        assertEquals(
            listOf(AndroidOnnxProvider.QNN_HTP, AndroidOnnxProvider.QNN_GPU, AndroidOnnxProvider.XNNPACK),
            AndroidOnnxRuntime.permittedProviderOrder("arm64-v8a", 28, allProviders),
        )
    }

    @Test
    fun missingProvider_isNotConsideredAsFallback() {
        assertEquals(
            listOf(AndroidOnnxProvider.XNNPACK),
            AndroidOnnxRuntime.permittedProviderOrder("arm64-v8a", 35, setOf("CPU", "XNNPACK")),
        )
    }

    @Test
    fun cpuOnlyProvider_isNeverSelectedAsPrimaryFallback() {
        assertEquals(
            emptyList<AndroidOnnxProvider>(),
            AndroidOnnxRuntime.permittedProviderOrder("arm64-v8a", 35, setOf("CPU")),
        )
    }

    @Test
    fun softwareWebGpuAdaptersAreRejected() {
        assertTrue(AndroidOnnxRuntime.isSoftwareWebGpuAdapter("Google SwiftShader"))
        assertTrue(AndroidOnnxRuntime.isSoftwareWebGpuAdapter("Mesa", listOf("llvmpipe (LLVM 18)")))
        assertTrue(AndroidOnnxRuntime.isSoftwareWebGpuAdapter("Microsoft Basic Render Driver", listOf("WARP")))
        assertFalse(AndroidOnnxRuntime.isSoftwareWebGpuAdapter("Qualcomm", listOf("Adreno (TM) 750")))
        assertFalse(AndroidOnnxRuntime.isSoftwareWebGpuAdapter("ARM", listOf("Mali-G715")))
    }
}
