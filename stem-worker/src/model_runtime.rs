use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};

use anyhow::{anyhow, Context, Result};
use ort::{environment::Environment, ep, memory::DeviceType, session::Session};

static WEBGPU_REGISTERED: AtomicBool = AtomicBool::new(false);

pub fn init_onnx_runtime() -> Result<()> {
    let default_lib = if cfg!(target_os = "windows") {
        "onnxruntime.dll"
    } else if cfg!(target_os = "macos") {
        "libonnxruntime.dylib"
    } else {
        "libonnxruntime.so"
    };
    let ort_dll = std::env::var_os("ARCHIVETUNE_ONNXRUNTIME")
        .map(PathBuf::from)
        .unwrap_or_else(|| {
            std::env::current_exe()
                .ok()
                .and_then(|path| path.parent().map(Path::to_path_buf))
                .unwrap_or_else(|| PathBuf::from("."))
                .join(default_lib)
        });
    ort::init_from(&ort_dll)
        .with_context(|| format!("load ONNX Runtime from {}", ort_dll.display()))?
        .commit();

    try_register_webgpu_ep(&ort_dll);
    Ok(())
}

fn try_register_webgpu_ep(ort_dll: &Path) {
    if WEBGPU_REGISTERED.load(Ordering::Relaxed) {
        return;
    }
    if std::env::var_os("ARCHIVETUNE_DISABLE_WEBGPU").is_some() {
        return;
    }
    let Some(plugin_path) = find_webgpu_plugin(ort_dll) else {
        return;
    };
    if let Ok(env) = Environment::current() {
        if let Ok(handle) = env.register_ep_library("WebGpuExecutionProvider", &plugin_path) {
            // Keep the WebGPU plugin library registered for the lifetime of this worker process.
            std::mem::forget(handle);
            WEBGPU_REGISTERED.store(true, Ordering::Relaxed);
        }
    }
}

fn find_webgpu_plugin(ort_dll: &Path) -> Option<PathBuf> {
    if let Some(explicit) = std::env::var_os("ARCHIVETUNE_WEBGPU_EP").map(PathBuf::from) {
        if explicit.is_file() {
            return Some(explicit);
        }
    }
    let plugin_name = if cfg!(target_os = "windows") {
        "onnxruntime_providers_webgpu.dll"
    } else if cfg!(target_os = "macos") {
        "libonnxruntime_providers_webgpu.dylib"
    } else {
        "libonnxruntime_providers_webgpu.so"
    };
    if let Some(dir) = ort_dll.parent() {
        let candidate = dir.join(plugin_name);
        if candidate.is_file() {
            return Some(candidate);
        }
    }
    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            let candidate = dir.join(plugin_name);
            if candidate.is_file() {
                return Some(candidate);
            }
        }
    }
    None
}

pub fn load_cpu_session(model: &Path, intra_threads: usize) -> Result<Session> {
    Session::builder()?
        .with_intra_threads(intra_threads)
        .map_err(|error| anyhow!(error.to_string()))?
        .with_parallel_execution(false)
        .map_err(|error| anyhow!(error.to_string()))?
        .commit_from_file(model)
        .with_context(|| format!("load model {}", model.display()))
}

pub fn load_directml_session(model: &Path) -> Result<Session> {
    Session::builder()?
        // The runner is one-shot and every stem segment has the same fixed shape. Retaining
        // CPU arena/prepacked copies only inflates its peak working set; DirectML owns the
        // device-side execution buffers for the active segment.
        .with_memory_pattern(false)
        .map_err(|error| anyhow!(error.to_string()))?
        .with_prepacking(false)
        .map_err(|error| anyhow!(error.to_string()))?
        .with_parallel_execution(false)
        .map_err(|error| anyhow!(error.to_string()))?
        .with_execution_providers([ep::DirectML::default().with_device_id(0).build()])
        .map_err(|error| anyhow!(error.to_string()))?
        .commit_from_file(model)
        .with_context(|| format!("load model {}", model.display()))
}

/// Attempts to load a model on the best cross-platform GPU execution provider:
/// 1. `WebGpuExecutionProvider` (Dawn -> Vulkan on Linux/Android, D3D12/Vulkan on Windows, Metal on macOS)
/// 2. `DirectML` on Windows (if `allow_directml` is true and WebGPU wasn't present)
/// 3. `CPU` fallback with `intra_threads`
pub fn load_gpu_or_cpu_session(
    model: &Path,
    intra_threads: usize,
    allow_directml: bool,
) -> Result<(Session, &'static str)> {
    if WEBGPU_REGISTERED.load(Ordering::Relaxed) {
        if let Ok(session) = try_load_webgpu_session(model, intra_threads) {
            return Ok((session, "webgpu"));
        }
    }
    if allow_directml && cfg!(target_os = "windows") {
        if let Ok(session) = load_directml_session(model) {
            return Ok((session, "directml"));
        }
    }
    let session = load_cpu_session(model, intra_threads)?;
    Ok((session, "cpu"))
}

fn try_load_webgpu_session(model: &Path, intra_threads: usize) -> Result<Session> {
    let env = Environment::current().map_err(|e| anyhow!(e.to_string()))?;
    let mut gpu_devices = Vec::new();
    let mut fallback_webgpu_devices = Vec::new();
    for dev in env.devices() {
        if dev.ep().ok() != Some("WebGpuExecutionProvider") {
            continue;
        }
        let hw = dev.hardware_device();
        let vendor = hw.vendor().unwrap_or_default().to_ascii_lowercase();
        let is_software = vendor.contains("llvmpipe") || vendor.contains("swiftshader") || vendor.contains("warp");
        if hw.ty() == DeviceType::GPU && !is_software {
            gpu_devices.push(dev);
        } else {
            fallback_webgpu_devices.push(dev);
        }
    }
    let chosen = if !gpu_devices.is_empty() {
        gpu_devices.into_iter().take(1).collect::<Vec<_>>()
    } else if !fallback_webgpu_devices.is_empty() {
        fallback_webgpu_devices.into_iter().take(1).collect::<Vec<_>>()
    } else {
        return Err(anyhow!("no WebGPU hardware device discovered"));
    };

    Session::builder()?
        .with_intra_threads(intra_threads)
        .map_err(|error| anyhow!(error.to_string()))?
        .with_parallel_execution(false)
        .map_err(|error| anyhow!(error.to_string()))?
        .with_devices(chosen, None)
        .map_err(|error| anyhow!(error.to_string()))?
        .commit_from_file(model)
        .with_context(|| format!("load model on WebGPU {}", model.display()))
}
