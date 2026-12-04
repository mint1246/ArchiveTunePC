use std::{
    collections::{HashMap, HashSet},
    ffi::{CStr, CString, OsString, c_char, c_int, c_void},
    fs,
    path::{Path, PathBuf},
    process::Command,
    time::Instant,
};

use anyhow::{Context, Result, bail};
use hound::{SampleFormat, WavReader};
use libloading::{Library, Symbol};
use ort::{inputs, session::Session, value::Tensor};
use realfft::RealFftPlanner;
use serde_json::{Value, json};

use crate::{emit, model_runtime};

const TARGET_SAMPLE_RATE: usize = 16_000;
const FBANK_FRAME_LEN: usize = 400;   // 25 ms at 16 kHz
const FBANK_FRAME_SHIFT: usize = 160; // 10 ms at 16 kHz
const FBANK_FFT_SIZE: usize = 512;
const FBANK_NUM_BINS: usize = 80;
const FBANK_LOW_FREQ: f32 = 20.0;
const FBANK_HIGH_FREQ: f32 = 8000.0;
const FBANK_PREEMPH: f32 = 0.97;

// 10-second sliding windows with 2s overlap (matches Zipformer's pretrained utterance length
// and prevents loud beat drops from suppressing quiet intros/bridges in global self-attention!)
const WINDOW_FRAMES: usize = 1000; // 10.0 s at 10ms/frame
const OVERLAP_FRAMES: usize = 200; // 2.0 s overlap
const DEFAULT_THREADS: usize = 4;

pub fn run(args: impl Iterator<Item = OsString>) -> Result<()> {
    let args = Args::parse(args)?;

    let raw_lyrics = fs::read_to_string(&args.lyrics)
        .with_context(|| format!("read {}", args.lyrics.display()))?;
    let lyrics_json: Value = serde_json::from_str(&raw_lyrics).context("parse lyrics json")?;
    let raw_lines: Vec<String> = lyrics_json["lines"]
        .as_array()
        .context("lyrics json is missing 'lines' array")?
        .iter()
        .filter_map(|v| v.as_str().map(|s| s.trim().to_owned()))
        .filter(|s| !s.is_empty())
        .collect();

    // Exclude non-sung bracketed section markers (`[Intro: ...]`, `[ורס רץ]`, `[Verse 1]`, etc.)
    // so they never steal sung audio frames from CTC forced alignment.
    let lines: Vec<String> = raw_lines
        .into_iter()
        .filter_map(|line| strip_non_sung_section_tags(&line))
        .collect();

    if lines.is_empty() {
        bail!("lyrics json contains no alignable sung lines");
    }

    let token_to_id = load_zipa_tokens(&args.zipa_tokens)?;
    if token_to_id.is_empty() {
        bail!("zipa tokens file is empty: {}", args.zipa_tokens.display());
    }

    emit(json!({ "type": "loading", "backend": "auto", "task": "align" }));
    let load_started = Instant::now();
    model_runtime::init_onnx_runtime()?;
    let (mut zipa_session, zipa_backend) =
        model_runtime::load_gpu_or_cpu_session(&args.zipa_model, args.threads, false)?;
    let mut renikud = match args.renikud_model.as_deref() {
        Some(path) if path.is_file() => Some(RenikudG2p::load(path, args.threads)?),
        _ => None,
    };
    let mut espeak_lib = EspeakLibrary::try_load(
        args.espeak_lib.as_deref(),
        args.espeak_data.as_deref(),
    );
    let has_espeak_cli = espeak_lib.is_none() && probe_espeak_cli(args.espeak.as_deref());
    emit(json!({
        "type": "loaded",
        "backend": zipa_backend,
        "task": "align",
        "milliseconds": load_started.elapsed().as_millis(),
        "has_renikud": renikud.is_some(),
        "has_espeak_lib": espeak_lib.is_some(),
        "has_espeak_cli": has_espeak_cli,
    }));

    // 1. Read & resample/downmix audio to 16 kHz mono f32
    let audio = read_audio_16k_mono(&args.audio)?;
    let duration_ms = ((audio.len() as u64) * 1000 / TARGET_SAMPLE_RATE as u64).max(1);
    emit(json!({
        "type": "audio",
        "task": "align",
        "samples": audio.len(),
        "duration_seconds": audio.len() as f64 / TARGET_SAMPLE_RATE as f64,
    }));

    let started = Instant::now();

    // 2. Phonemize each lyric line word-by-word into ZIPA IPA token IDs.
    //    - Contiguous Hebrew word runs go through renikud.onnx WITH sentence context.
    //    - Non-Hebrew words (English, Japanese, Russian, numbers like 6'4, etc.) go through
    //      bundled in-process libespeak-ng (or CLI espeak-ng fallback).
    let mut word_records: Vec<WordRecord> = Vec::new();
    let mut flat_tokens: Vec<usize> = Vec::new();

    for (line_idx, line) in lines.iter().enumerate() {
        let words = split_display_words(line);
        let ipa_words = phonemize_line_mixed(
            &words,
            renikud.as_mut(),
            espeak_lib.as_mut(),
            if has_espeak_cli { args.espeak.as_deref().or(Some("espeak-ng")) } else { None },
        );

        for (word_text, ipa) in words.into_iter().zip(ipa_words.into_iter()) {
            let start_tok = flat_tokens.len();
            let mut ids = ipa_to_zipa_token_ids(&ipa, &token_to_id);
            if ids.is_empty() {
                ids = ipa_to_zipa_token_ids(&word_text.to_lowercase(), &token_to_id);
            }
            flat_tokens.extend(ids);
            let end_tok = flat_tokens.len();
            word_records.push(WordRecord {
                line_idx,
                text: word_text,
                start_tok,
                end_tok,
            });
        }
    }

    if flat_tokens.is_empty() {
        bail!("phonemization produced no alignable IPA tokens");
    }
    emit(json!({ "type": "progress", "task": "align", "value": 0.20 }));

    // 3. Gently high-pass above ~100 Hz to clear 808/kick sub-bass before Kaldi 80-bin fbank
    let vocal_audio = apply_vocal_highpass_100hz(&audio);
    let fbank = compute_kaldi_fbank(&vocal_audio);
    let total_fbank_frames = fbank.len() / FBANK_NUM_BINS;
    if total_fbank_frames < 4 {
        bail!("audio is too short for alignment ({total_fbank_frames} fbank frames)");
    }
    emit(json!({ "type": "progress", "task": "align", "value": 0.38 }));

    // 4. Run zipa-small (or 2-head zipa-dual) on WebGPU (or CPU fallback) in overlapping 30s windows
    let zipa_out = run_zipa_windowed(&mut zipa_session, &fbank, total_fbank_frames)?;
    let total_out_frames = zipa_out.total_out_frames;
    let vocab_size = zipa_out.vocab_size;
    if total_out_frames == 0 || vocab_size == 0 {
        bail!("zipa-small produced empty acoustic emissions");
    }
    emit(json!({
        "type": "progress",
        "task": "align",
        "value": 0.80,
        "has_dual_vocal": zipa_out.log_probs_bg.is_some(),
    }));

    // 5. Exact CTC Viterbi forced alignment (Pass 1 Lead -> optional Pass 2/3 Dual-Vocal Overlap)
    let frame_ms = duration_ms as f64 / total_out_frames as f64;
    let aligned_lines = align_lines_with_dual_vocal(
        &lines,
        &word_records,
        &flat_tokens,
        &zipa_out.log_probs,
        zipa_out.log_probs_bg.as_deref(),
        total_out_frames,
        vocab_size,
        frame_ms,
        duration_ms,
    )?;

    let bg_line_count = aligned_lines
        .iter()
        .filter(|l| l["is_background"].as_bool().unwrap_or(false))
        .count();
    let output_json = json!({
        "duration_ms": duration_ms,
        "frames": total_out_frames,
        "has_dual_vocal": zipa_out.log_probs_bg.is_some(),
        "background_lines": bg_line_count,
        "lines": aligned_lines,
    });
    fs::write(&args.output, serde_json::to_vec(&output_json)?)
        .with_context(|| format!("write {}", args.output.display()))?;

    emit(json!({
        "type": "done",
        "task": "align",
        "milliseconds": started.elapsed().as_millis(),
        "lines": lines.len(),
        "words": word_records.len(),
        "has_dual_vocal": zipa_out.log_probs_bg.is_some(),
        "background_lines": bg_line_count,
        "output": args.output,
    }));
    Ok(())
}

// ============================================================================
// ReNikud ONNX Hebrew G2P (1-to-1 port of renikud_onnx/__init__.py)
// ============================================================================

struct RenikudG2p {
    session: Session,
    vocab: HashMap<String, i64>,
    consonant_vocab: HashMap<usize, String>,
    vowel_vocab: HashMap<usize, String>,
    cls_id: i64,
    sep_id: i64,
    unk_id: i64,
    letter_constraints: HashMap<char, Vec<usize>>,
    geresh_map: HashMap<char, String>,
}

impl RenikudG2p {
    fn load(model_path: &Path, threads: usize) -> Result<Self> {
        let session = model_runtime::load_cpu_session(model_path, threads)?;
        let meta = session.metadata()?;

        let vocab_str = meta.custom("vocab").context("renikud.onnx missing metadata 'vocab'")?;
        let vocab: HashMap<String, i64> = serde_json::from_str(&vocab_str)?;

        let cons_str = meta
            .custom("consonant_vocab")
            .context("renikud.onnx missing metadata 'consonant_vocab'")?;
        let cons_raw: HashMap<String, String> = serde_json::from_str(&cons_str)?;
        let consonant_vocab = cons_raw
            .into_iter()
            .filter_map(|(k, v)| k.parse::<usize>().ok().map(|id| (id, v)))
            .collect();

        let vow_str = meta
            .custom("vowel_vocab")
            .context("renikud.onnx missing metadata 'vowel_vocab'")?;
        let vow_raw: HashMap<String, String> = serde_json::from_str(&vow_str)?;
        let vowel_vocab = vow_raw
            .into_iter()
            .filter_map(|(k, v)| k.parse::<usize>().ok().map(|id| (id, v)))
            .collect();

        let cls_id: i64 = meta
            .custom("cls_token_id")
            .and_then(|s| s.parse().ok())
            .unwrap_or(2);
        let sep_id: i64 = meta
            .custom("sep_token_id")
            .and_then(|s| s.parse().ok())
            .unwrap_or(3);
        let unk_id = *vocab.get("[UNK]").unwrap_or(&0);

        let mut letter_constraints = HashMap::new();
        if let Some(lc_str) = meta.custom("letter_consonant_constraints") {
            let raw: HashMap<String, Vec<usize>> = serde_json::from_str(&lc_str)?;
            for (k, v) in raw {
                if let Some(ch) = k.chars().next() {
                    letter_constraints.insert(ch, v);
                }
            }
        }

        let mut geresh_map = HashMap::new();
        if let Some(gm_str) = meta.custom("geresh_map") {
            let raw: HashMap<String, String> = serde_json::from_str(&gm_str)?;
            for (k, v) in raw {
                if let Some(ch) = k.chars().next() {
                    geresh_map.insert(ch, v);
                }
            }
        }

        drop(meta);

        Ok(Self {
            session,
            vocab,
            consonant_vocab,
            vowel_vocab,
            cls_id,
            sep_id,
            unk_id,
            letter_constraints,
            geresh_map,
        })
    }

    fn phonemize(&mut self, text: &str) -> Result<String> {
        // Normalize Hebrew geresh/gershayim punctuation & strip existing nikud marks (0591..05C7)
        let cleaned: String = text
            .chars()
            .filter(|&c| !(c >= '\u{0591}' && c <= '\u{05C7}'))
            .map(|c| match c {
                '׳' | '`' | '´' => '\'',
                '״' | '“' | '”' => '"',
                other => other,
            })
            .collect();

        let chars: Vec<char> = cleaned.chars().collect();
        if chars.is_empty() {
            return Ok(String::new());
        }

        let mut ids = Vec::with_capacity(chars.len() + 2);
        ids.push(self.cls_id);
        let mut key_buf = [0u8; 4];
        for &c in &chars {
            let s = c.encode_utf8(&mut key_buf);
            ids.push(*self.vocab.get(s).unwrap_or(&self.unk_id));
        }
        ids.push(self.sep_id);
        let seq_len = ids.len();
        let mask = vec![1_i64; seq_len];

        let ids_tensor = Tensor::from_array(([1, seq_len], ids))?;
        let mask_tensor = Tensor::from_array(([1, seq_len], mask))?;
        let outputs = self.session.run(inputs![
            "input_ids" => ids_tensor,
            "attention_mask" => mask_tensor,
        ])?;

        let (c_shape, c_logits) = outputs["consonant_logits"].try_extract_tensor::<f32>()?;
        let (v_shape, v_logits) = outputs["vowel_logits"].try_extract_tensor::<f32>()?;
        let (s_shape, s_logits) = outputs["stress_logits"].try_extract_tensor::<f32>()?;
        let c_classes = c_shape[2] as usize;
        let v_classes = v_shape[2] as usize;
        let s_classes = s_shape[2] as usize;

        // Find stressed character index per whitespace-delimited word
        let mut stressed: HashSet<usize> = HashSet::new();
        let mut i = 0;
        while i < chars.len() {
            if chars[i].is_whitespace() {
                i += 1;
                continue;
            }
            let start = i;
            while i < chars.len() && !chars[i].is_whitespace() {
                i += 1;
            }
            let mut best_pos = start;
            let mut best_score = f32::NEG_INFINITY;
            for pos in start..i {
                let tok_idx = pos + 1; // offset by [CLS]
                let score = s_logits[tok_idx * s_classes + 1];
                if score > best_score {
                    best_score = score;
                    best_pos = pos;
                }
            }
            stressed.insert(best_pos);
        }

        let mut out = String::new();
        for (pos, &ch) in chars.iter().enumerate() {
            if !is_hebrew_char(ch) {
                if ch != '\'' && ch != '"' {
                    out.push(ch);
                }
                continue;
            }
            let tok_idx = pos + 1;
            let c_row = &c_logits[tok_idx * c_classes..(tok_idx + 1) * c_classes];
            let v_row = &v_logits[tok_idx * v_classes..(tok_idx + 1) * v_classes];

            let mut cid = argmax_slice(c_row);
            if let Some(allowed) = self.letter_constraints.get(&ch) {
                if !allowed.contains(&cid) {
                    cid = allowed
                        .iter()
                        .copied()
                        .filter(|&x| x < c_row.len())
                        .max_by(|&a, &b| c_row[a].total_cmp(&c_row[b]))
                        .unwrap_or(cid);
                }
            }
            let mut consonant = self
                .consonant_vocab
                .get(&cid)
                .map(String::as_str)
                .unwrap_or("∅");

            if let Some(geresh_c) = self.geresh_map.get(&ch) {
                if chars.get(pos + 1) == Some(&'\'') {
                    consonant = geresh_c.as_str();
                }
            }

            let vid = argmax_slice(v_row);
            let vowel = self
                .vowel_vocab
                .get(&vid)
                .map(String::as_str)
                .unwrap_or("∅");
            let is_stressed = stressed.contains(&pos);
            let word_final = pos + 1 >= chars.len() || !chars[pos + 1].is_alphabetic();

            if ch == 'ח' && word_final && vowel == "a" {
                if is_stressed {
                    out.push('ˈ');
                }
                out.push_str("aχ");
            } else {
                if consonant != "∅" {
                    out.push_str(consonant);
                }
                if is_stressed {
                    out.push('ˈ');
                }
                if vowel != "∅" {
                    out.push_str(vowel);
                }
            }
        }
        Ok(out)
    }
}

fn is_hebrew_char(c: char) -> bool {
    ('\u{05D0}'..='\u{05EA}').contains(&c)
}

fn argmax_slice(slice: &[f32]) -> usize {
    slice
        .iter()
        .enumerate()
        .max_by(|(_, a), (_, b)| a.total_cmp(b))
        .map_or(0, |(idx, _)| idx)
}

// ============================================================================
// Bundled in-process libespeak-ng FFI + Mixed-Language G2P Routing
// ============================================================================

type EspeakInitializeFn = unsafe extern "C" fn(c_int, c_int, *const c_char, c_int) -> c_int;
type EspeakSetVoiceFn = unsafe extern "C" fn(*const c_char) -> c_int;
type EspeakTextToPhonemesFn = unsafe extern "C" fn(*mut *const c_void, c_int, c_int) -> *const c_char;

struct EspeakLibrary {
    _lib: Library,
    set_voice: EspeakSetVoiceFn,
    text_to_phonemes: EspeakTextToPhonemesFn,
    current_voice: String,
}

impl EspeakLibrary {
    fn try_load(explicit_lib: Option<&Path>, explicit_data: Option<&Path>) -> Option<Self> {
        let lib_path = find_espeak_library(explicit_lib)?;
        let data_parent = find_espeak_data_parent(explicit_data, &lib_path)?;
        let data_parent_c = CString::new(data_parent.to_string_lossy().as_bytes()).ok()?;

        unsafe {
            let lib = Library::new(&lib_path).ok()?;
            let init_fn: Symbol<'_, EspeakInitializeFn> = lib.get(b"espeak_Initialize\0").ok()?;
            let set_voice: EspeakSetVoiceFn = *lib.get::<EspeakSetVoiceFn>(b"espeak_SetVoiceByName\0").ok()?;
            let text_to_phonemes: EspeakTextToPhonemesFn =
                *lib.get::<EspeakTextToPhonemesFn>(b"espeak_TextToPhonemes\0").ok()?;

            // AUDIO_OUTPUT_SYNCHRONOUS = 2, buflength = 0, options = 0
            let sr = init_fn(2, 0, data_parent_c.as_ptr(), 0);
            if sr <= 0 {
                return None;
            }
            let default_voice = CString::new("en-us").ok()?;
            let _ = set_voice(default_voice.as_ptr());

            Some(Self {
                _lib: lib,
                set_voice,
                text_to_phonemes,
                current_voice: "en-us".to_owned(),
            })
        }
    }

    fn phonemize(&mut self, text: &str, voice: &str) -> String {
        if self.current_voice != voice {
            if let Ok(v) = CString::new(voice) {
                unsafe {
                    if (self.set_voice)(v.as_ptr()) == 0 {
                        self.current_voice = voice.to_owned();
                    }
                }
            }
        }
        let Ok(c_text) = CString::new(text) else {
            return text.to_lowercase();
        };
        let mut ptr: *const c_void = c_text.as_ptr() as *const c_void;
        let mut out = String::new();
        let mut guard = 0usize;
        while !ptr.is_null() && guard < 64 {
            guard += 1;
            let raw = unsafe {
                // textmode=1 (espeakCHARS_UTF8), phonememode=2 (IPA)
                (self.text_to_phonemes)(&mut ptr as *mut *const c_void, 1, 2)
            };
            if raw.is_null() {
                break;
            }
            let piece = unsafe { CStr::from_ptr(raw) }.to_string_lossy();
            if !piece.is_empty() {
                if !out.is_empty() {
                    out.push(' ');
                }
                out.push_str(piece.trim());
            }
        }
        out
    }
}

fn find_espeak_library(explicit: Option<&Path>) -> Option<PathBuf> {
    if let Some(p) = explicit.filter(|p| p.is_file()) {
        return Some(p.to_path_buf());
    }
    if let Some(env_p) = std::env::var_os("ARCHIVETUNE_ESPEAK_LIB").map(PathBuf::from) {
        if env_p.is_file() {
            return Some(env_p);
        }
    }
    let lib_name = if cfg!(target_os = "windows") {
        "espeak-ng.dll"
    } else if cfg!(target_os = "macos") {
        "libespeak-ng.dylib"
    } else {
        "libespeak-ng.so"
    };
    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            for candidate in [
                dir.join(lib_name),
                dir.join("espeak-ng").join(lib_name),
            ] {
                if candidate.is_file() {
                    return Some(candidate);
                }
            }
        }
    }
    if cfg!(target_os = "linux") {
        for sys in [
            Path::new("/usr/lib/libespeak-ng.so.1"),
            Path::new("/usr/lib/libespeak-ng.so"),
            Path::new("/usr/lib/x86_64-linux-gnu/libespeak-ng.so.1"),
            Path::new("/usr/lib64/libespeak-ng.so.1"),
        ] {
            if sys.is_file() {
                return Some(sys.to_path_buf());
            }
        }
    }
    None
}

fn find_espeak_data_parent(explicit: Option<&Path>, lib_path: &Path) -> Option<PathBuf> {
    let normalize_parent = |p: &Path| -> Option<PathBuf> {
        if p.join("phontab").is_file() {
            p.parent().map(Path::to_path_buf)
        } else if p.join("espeak-ng-data").join("phontab").is_file() {
            Some(p.to_path_buf())
        } else {
            None
        }
    };
    if let Some(p) = explicit.and_then(normalize_parent) {
        return Some(p);
    }
    if let Some(env_p) = std::env::var_os("ARCHIVETUNE_ESPEAK_DATA")
        .map(PathBuf::from)
        .as_deref()
        .and_then(normalize_parent)
    {
        return Some(env_p);
    }
    if let Some(lib_dir) = lib_path.parent().and_then(normalize_parent) {
        return Some(lib_dir);
    }
    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            if let Some(p) = normalize_parent(dir) {
                return Some(p);
            }
            if let Some(p) = normalize_parent(&dir.join("espeak-ng")) {
                return Some(p);
            }
        }
    }
    for sys in [Path::new("/usr/share"), Path::new("/usr/local/share")] {
        if let Some(p) = normalize_parent(sys) {
            return Some(p);
        }
    }
    None
}

fn probe_espeak_cli(explicit: Option<&str>) -> bool {
    let bin = explicit.unwrap_or("espeak-ng");
    Command::new(bin)
        .arg("--version")
        .output()
        .map(|o| o.status.success())
        .unwrap_or(false)
}

/// Removes non-sung bracketed section markers (`[Intro: Artist]`, `[ורס רץ]`, `[Verse 1]`, etc.).
/// Returns `None` if the entire line was a structural section header.
fn strip_non_sung_section_tags(line: &str) -> Option<String> {
    let trimmed = line.trim();
    if trimmed.is_empty() {
        return None;
    }
    let mut cleaned = String::with_capacity(trimmed.len());
    let mut depth = 0usize;
    for ch in trimmed.chars() {
        match ch {
            '[' => depth += 1,
            ']' => {
                if depth > 0 {
                    depth -= 1;
                }
            }
            _ if depth == 0 => cleaned.push(ch),
            _ => {}
        }
    }
    let out = cleaned.split_whitespace().collect::<Vec<_>>().join(" ");
    if out.is_empty() { None } else { Some(out) }
}

/// Normalizes numeric punctuation like `6'4` -> `6 4` before sending to espeak-ng so it produces
/// spoken digits (`sˈɪks fˈɔːɹ`) rather than skipping punctuation-bound numerals.
fn normalize_word_for_espeak(word: &str) -> String {
    let chars: Vec<char> = word.chars().collect();
    let mut out = String::with_capacity(word.len() + 2);
    for (i, &ch) in chars.iter().enumerate() {
        if matches!(ch, '\'' | '"' | '/' | '-' | ':')
            && i > 0
            && i + 1 < chars.len()
            && chars[i - 1].is_ascii_digit()
            && chars[i + 1].is_ascii_digit()
        {
            out.push(' ');
        } else {
            out.push(ch);
        }
    }
    out
}

/// Routes every word in a line to the right phonemizer:
/// - Contiguous Hebrew word runs go through `renikud.onnx` WITH full run context (accurate vowels).
/// - Non-Hebrew words go through in-process `libespeak-ng` (or CLI fallback) with per-word voice detection.
fn phonemize_line_mixed(
    words: &[String],
    mut renikud: Option<&mut RenikudG2p>,
    mut espeak_lib: Option<&mut EspeakLibrary>,
    espeak_cli: Option<&str>,
) -> Vec<String> {
    let mut out = vec![String::new(); words.len()];
    let mut i = 0usize;
    while i < words.len() {
        if words[i].chars().any(is_hebrew_char) {
            let start = i;
            while i < words.len() && words[i].chars().any(is_hebrew_char) {
                i += 1;
            }
            let run = &words[start..i];
            if let Some(ref mut g2p) = renikud {
                let joined = run.join(" ");
                let mut filled = false;
                if let Ok(ipa_run) = g2p.phonemize(&joined) {
                    let parts: Vec<&str> = ipa_run.split_whitespace().collect();
                    if parts.len() == run.len() {
                        for (offset, part) in parts.into_iter().enumerate() {
                            out[start + offset] = part.to_owned();
                        }
                        filled = true;
                    }
                }
                if !filled {
                    for (offset, w) in run.iter().enumerate() {
                        out[start + offset] = g2p.phonemize(w).unwrap_or_else(|_| w.clone());
                    }
                }
            } else {
                for (offset, w) in run.iter().enumerate() {
                    out[start + offset] = w.clone();
                }
            }
        } else {
            let w = &words[i];
            let norm = normalize_word_for_espeak(w);
            let voice = detect_espeak_voice(&norm);
            out[i] = if let Some(ref mut lib) = espeak_lib {
                let ipa = lib.phonemize(&norm, voice);
                if ipa.is_empty() { norm.to_lowercase() } else { ipa }
            } else if let Some(bin) = espeak_cli {
                espeak_cli_word(&norm, voice, bin)
            } else {
                norm.to_lowercase()
            };
            i += 1;
        }
    }
    out
}

fn detect_espeak_voice(text: &str) -> &'static str {
    let mut ja = 0;
    let mut ko = 0;
    let mut zh = 0;
    let mut ru = 0;
    let mut ar = 0;
    let mut el = 0;
    for c in text.chars() {
        if ('\u{3040}'..='\u{30FF}').contains(&c) {
            ja += 1;
        } else if ('\u{AC00}'..='\u{D7AF}').contains(&c) {
            ko += 1;
        } else if ('\u{4E00}'..='\u{9FFF}').contains(&c) {
            zh += 1;
        } else if ('\u{0400}'..='\u{04FF}').contains(&c) {
            ru += 1;
        } else if ('\u{0600}'..='\u{06FF}').contains(&c) {
            ar += 1;
        } else if ('\u{0370}'..='\u{03FF}').contains(&c) {
            el += 1;
        }
    }
    if ja > 0 {
        "ja"
    } else if ko > 0 {
        "ko"
    } else if zh > 0 {
        "cmn"
    } else if ru > 0 {
        "ru"
    } else if ar > 0 {
        "ar"
    } else if el > 0 {
        "el"
    } else {
        "en-us"
    }
}

fn espeak_cli_word(word: &str, voice: &str, bin: &str) -> String {
    if let Ok(output) = Command::new(bin)
        .args(["-q", "--ipa=3", "-v", voice, word])
        .output()
    {
        if output.status.success() {
            let s = String::from_utf8_lossy(&output.stdout).trim().to_owned();
            if !s.is_empty() {
                return s;
            }
        }
    }
    word.to_lowercase()
}

fn split_display_words(line: &str) -> Vec<String> {
    let ws: Vec<String> = line
        .split_whitespace()
        .map(str::to_owned)
        .collect();
    if ws.len() > 1 {
        return ws;
    }
    // For CJK/Japanese lines without spaces, split into short chunks (2-4 chars) for smooth karaoke highlighting
    let chars: Vec<char> = line.trim().chars().collect();
    let cjk = chars.iter().filter(|&&c| {
        ('\u{3040}'..='\u{30FF}').contains(&c) || ('\u{4E00}'..='\u{9FFF}').contains(&c)
    }).count();
    if cjk >= 4 && ws.len() == 1 {
        return chars
            .chunks(3)
            .map(|ch| ch.iter().collect::<String>())
            .collect();
    }
    ws
}

fn load_zipa_tokens(path: &Path) -> Result<HashMap<String, usize>> {
    let raw = fs::read_to_string(path).with_context(|| format!("read {}", path.display()))?;
    let mut map = HashMap::new();
    for line in raw.lines() {
        let mut parts = line.split_whitespace();
        if let (Some(tok), Some(id_str)) = (parts.next(), parts.next()) {
            if let Ok(id) = id_str.parse::<usize>() {
                if id >= 4 {
                    map.insert(tok.to_owned(), id);
                }
            }
        }
    }
    Ok(map)
}

fn ipa_to_zipa_token_ids(ipa: &str, vocab: &HashMap<String, usize>) -> Vec<usize> {
    // Normalize common IPA variants to match zipa-small no-diacritics tokens.txt
    let mut ids = Vec::new();
    let chars: Vec<char> = ipa.chars().collect();
    let mut i = 0;
    while i < chars.len() {
        let ch = chars[i];
        if ch.is_whitespace() || matches!(ch, 'ˈ' | 'ˌ' | '_' | '-' | '.' | ',' | '!' | '?' | '"' | '\'' | '(' | ')' | 'ː') {
            i += 1;
            continue;
        }
        // Map common espeak/renikud IPA glyphs into tokens.txt
        let mapped = match ch {
            'ɡ' => 'g',
            'ɫ' => 'l',
            'ᵻ' => 'ɨ',
            'ɝ' => 'ɜ',
            'ɚ' => 'ə',
            'r' => 'r',
            other => other,
        };
        let mut buf = [0u8; 4];
        let s = mapped.encode_utf8(&mut buf);
        if let Some(&id) = vocab.get(s) {
            ids.push(id);
        }
        i += 1;
    }
    ids
}

// ============================================================================
// Pure-Rust Kaldi 80-bin Log-Mel Filterbank (16 kHz, 25ms win, 10ms hop)
// ============================================================================

fn read_audio_16k_mono(path: &Path) -> Result<Vec<f32>> {
    let mut reader =
        WavReader::open(path).with_context(|| format!("open wav {}", path.display()))?;
    let spec = reader.spec();
    let channels = spec.channels.max(1) as usize;
    let src_sr = spec.sample_rate as usize;

    let raw: Vec<f32> = match (spec.sample_format, spec.bits_per_sample) {
        (SampleFormat::Float, 32) => reader.samples::<f32>().collect::<Result<_, _>>()?,
        (SampleFormat::Int, 16) => reader
            .samples::<i16>()
            .map(|s| s.map(|v| v as f32 / 32768.0))
            .collect::<Result<_, _>>()?,
        (SampleFormat::Int, 32) => reader
            .samples::<i32>()
            .map(|s| s.map(|v| v as f32 / 2147483648.0))
            .collect::<Result<_, _>>()?,
        (fmt, bits) => bail!("unsupported WAV format: {fmt:?} {bits}-bit"),
    };

    let frames = raw.len() / channels;
    let mut mono = Vec::with_capacity(frames);
    for frame in raw.chunks_exact(channels) {
        let sum: f32 = frame.iter().copied().sum();
        mono.push(sum / channels as f32);
    }

    if src_sr == TARGET_SAMPLE_RATE {
        return Ok(mono);
    }
    // Linear resampling to 16 kHz if caller supplied 22.05k or 44.1k WAV (e.g. cached HTDemucs vocals.wav!)
    let ratio = src_sr as f64 / TARGET_SAMPLE_RATE as f64;
    let out_len = ((mono.len() as f64) / ratio).floor() as usize;
    let mut resampled = Vec::with_capacity(out_len);
    for i in 0..out_len {
        let pos = i as f64 * ratio;
        let idx = pos as usize;
        let frac = (pos - idx as f64) as f32;
        let s0 = mono[idx.min(mono.len() - 1)];
        let s1 = mono[(idx + 1).min(mono.len() - 1)];
        resampled.push(s0 + (s1 - s0) * frac);
    }
    Ok(resampled)
}

fn hz_to_mel(hz: f32) -> f32 {
    1127.0 * (1.0 + hz / 700.0).ln()
}

fn build_kaldi_mel_bank() -> Vec<Vec<(usize, f32)>> {
    let n_bins = FBANK_FFT_SIZE / 2 + 1;
    let mel_low = hz_to_mel(FBANK_LOW_FREQ);
    let mel_high = hz_to_mel(FBANK_HIGH_FREQ);
    let mel_delta = (mel_high - mel_low) / (FBANK_NUM_BINS + 1) as f32;
    let fft_bin_width = TARGET_SAMPLE_RATE as f32 / FBANK_FFT_SIZE as f32;

    let mut bank = Vec::with_capacity(FBANK_NUM_BINS);
    for m in 0..FBANK_NUM_BINS {
        let left_mel = mel_low + m as f32 * mel_delta;
        let center_mel = mel_low + (m + 1) as f32 * mel_delta;
        let right_mel = mel_low + (m + 2) as f32 * mel_delta;
        let mut weights = Vec::new();
        for k in 0..n_bins {
            let mel = hz_to_mel(k as f32 * fft_bin_width);
            let up = (mel - left_mel) / (center_mel - left_mel);
            let down = (right_mel - mel) / (right_mel - center_mel);
            let w = up.min(down).max(0.0);
            if w > 0.0 {
                weights.push((k, w));
            }
        }
        bank.push(weights);
    }
    bank
}

fn compute_kaldi_fbank(audio: &[f32]) -> Vec<f32> {
    if audio.is_empty() {
        return Vec::new();
    }
    // snip_edges=False: num_frames = (len + shift/2) / shift
    let num_frames = (audio.len() + FBANK_FRAME_SHIFT / 2) / FBANK_FRAME_SHIFT;
    if num_frames == 0 {
        return Vec::new();
    }

    // Povey window: hanning^0.85
    let mut window = vec![0.0_f32; FBANK_FRAME_LEN];
    for i in 0..FBANK_FRAME_LEN {
        let a = 2.0 * std::f32::consts::PI * i as f32 / (FBANK_FRAME_LEN - 1) as f32;
        window[i] = (0.5 - 0.5 * a.cos()).powf(0.85);
    }

    let mel_bank = build_kaldi_mel_bank();
    let mut planner = RealFftPlanner::<f32>::new();
    let r2c = planner.plan_fft_forward(FBANK_FFT_SIZE);
    let mut fft_in = r2c.make_input_vec();
    let mut fft_out = r2c.make_output_vec();
    let mut scratch = r2c.make_scratch_vec();

    let mut features = vec![0.0_f32; num_frames * FBANK_NUM_BINS];
    let n = audio.len() as isize;
    let half_win = (FBANK_FRAME_LEN / 2) as isize;

    for f in 0..num_frames {
        let center = (f * FBANK_FRAME_SHIFT + FBANK_FRAME_SHIFT / 2) as isize;
        let start = center - half_win;

        let mut frame = [0.0_f32; FBANK_FRAME_LEN];
        let mut mean = 0.0_f32;
        for i in 0..FBANK_FRAME_LEN {
            let mut idx = start + i as isize;
            if idx < 0 {
                idx = (-idx).min(n - 1);
            } else if idx >= n {
                idx = (2 * n - 1 - idx).clamp(0, n - 1);
            }
            let v = audio[idx as usize];
            frame[i] = v;
            mean += v;
        }
        mean /= FBANK_FRAME_LEN as f32;

        // Remove DC offset + preemphasis + Povey window
        let mut prev = frame[0] - mean;
        fft_in.fill(0.0);
        fft_in[0] = (prev - FBANK_PREEMPH * prev) * window[0];
        for i in 1..FBANK_FRAME_LEN {
            let cur = frame[i] - mean;
            fft_in[i] = (cur - FBANK_PREEMPH * prev) * window[i];
            prev = cur;
        }

        let _ = r2c.process_with_scratch(&mut fft_in, &mut fft_out, &mut scratch);

        let dst = &mut features[f * FBANK_NUM_BINS..(f + 1) * FBANK_NUM_BINS];
        for (m, weights) in mel_bank.iter().enumerate() {
            let mut energy = 0.0_f32;
            for &(bin, w) in weights {
                let c = fft_out[bin];
                energy += w * (c.re * c.re + c.im * c.im);
            }
            dst[m] = energy.max(1.1920929e-7).ln();
        }
    }
    features
}

// ============================================================================
// Windowed zipa-small.int8.onnx Inference + Exact CTC Viterbi Forced Alignment
// ============================================================================

struct ZipaWindowedOutput {
    log_probs: Vec<f32>,
    log_probs_bg: Option<Vec<f32>>,
    total_out_frames: usize,
    vocab_size: usize,
}

fn run_zipa_windowed(
    session: &mut Session,
    fbank: &[f32],
    total_frames: usize,
) -> Result<ZipaWindowedOutput> {
    let stride = WINDOW_FRAMES - OVERLAP_FRAMES;
    let mut stitched: Vec<f32> = Vec::new();
    let mut stitched_bg: Option<Vec<f32>> = None;
    let mut total_out_frames = 0usize;
    let mut vocab_size = 0usize;

    let mut win_start = 0usize;
    let mut win_idx = 0usize;
    while win_start < total_frames {
        let win_end = (win_start + WINDOW_FRAMES).min(total_frames);
        let win_len = win_end - win_start;
        if win_len < 8 && win_idx > 0 {
            break;
        }

        let slice = fbank[win_start * FBANK_NUM_BINS..win_end * FBANK_NUM_BINS].to_vec();
        let x = Tensor::from_array(([1, win_len, FBANK_NUM_BINS], slice))?;
        let x_lens = Tensor::from_array(([1], vec![win_len as i64]))?;
        let outputs = session.run(inputs!["x" => x, "x_lens" => x_lens])?;

        let (lp_shape, lp_data) = outputs["log_probs"].try_extract_tensor::<f32>()?;
        let (_, lp_lens) = outputs["log_probs_len"].try_extract_tensor::<i64>()?;
        let out_t = (lp_lens[0] as usize).min(lp_shape[1] as usize);
        let v = lp_shape[2] as usize;
        if vocab_size == 0 {
            vocab_size = v;
        }

        // Trim left/right half-overlap in output frame space
        let scale = out_t as f64 / win_len as f64;
        let left_trim = if win_idx == 0 {
            0
        } else {
            ((OVERLAP_FRAMES as f64 * 0.5) * scale).round() as usize
        };
        let is_last = win_end >= total_frames;
        let right_trim = if is_last {
            0
        } else {
            ((OVERLAP_FRAMES as f64 * 0.5) * scale).round() as usize
        };
        let keep_start = left_trim.min(out_t);
        let keep_end = out_t.saturating_sub(right_trim).max(keep_start);

        if keep_end > keep_start {
            stitched.extend_from_slice(&lp_data[keep_start * v..keep_end * v]);
            if let Some(bg_val) = outputs.get("log_probs_bg") {
                if let Ok((_, bg_data)) = bg_val.try_extract_tensor::<f32>() {
                    let bg_buf = stitched_bg.get_or_insert_with(Vec::new);
                    if bg_data.len() >= keep_end * v {
                        bg_buf.extend_from_slice(&bg_data[keep_start * v..keep_end * v]);
                    }
                }
            }
            total_out_frames += keep_end - keep_start;
        }

        if is_last {
            break;
        }
        win_start += stride;
        win_idx += 1;
    }

    let expected_len = total_out_frames * vocab_size;
    let log_probs_bg = stitched_bg.filter(|b| b.len() == expected_len && expected_len > 0);
    Ok(ZipaWindowedOutput {
        log_probs: stitched,
        log_probs_bg,
        total_out_frames,
        vocab_size,
    })
}

/// Lightweight first-order high-pass filter (~100 Hz at 16 kHz) that removes booming 808/kick
/// sub-bass energy without altering vocal formants (>300 Hz) or adding any extra ML model.
fn apply_vocal_highpass_100hz(audio: &[f32]) -> Vec<f32> {
    if audio.len() < 2 {
        return audio.to_vec();
    }
    // RC = 1 / (2*pi*100), dt = 1/16000 => alpha = RC / (RC + dt) ≈ 0.9622
    let alpha = 0.9622_f32;
    let mut out = vec![0.0_f32; audio.len()];
    out[0] = audio[0];
    for i in 1..audio.len() {
        out[i] = alpha * (out[i - 1] + audio[i] - audio[i - 1]);
    }
    out
}

/// Builds per-blank-state stay penalties of length `u + 1` for CTC states `2*i`:
/// - Inter-line blanks (start, end, between lines): `0.0` (intros, guitar solos, pauses are free)
/// - Intra-line blanks (between words in the same line): `-0.06` (keeps a lyric line cohesive)
/// - Intra-word blanks (between phonemes inside ONE word): `-0.35` (prevents a word's first
///   phoneme from latching onto an early transient and stretching 10+ seconds across silence!)
fn build_blank_stay_penalties(num_tokens: usize, words: &[WordRecord]) -> Vec<f32> {
    let mut penalties = vec![0.0_f32; num_tokens + 1];
    // Mark every blank strictly inside a word as intra-word (-0.35)
    for w in words {
        if w.end_tok > w.start_tok + 1 {
            for b in (w.start_tok + 1)..w.end_tok {
                if b < penalties.len() {
                    penalties[b] = -0.35;
                }
            }
        }
    }
    // Mark blanks between adjacent words on the SAME line as intra-line (-0.06)
    for pair in words.windows(2) {
        let (a, b) = (&pair[0], &pair[1]);
        if a.line_idx == b.line_idx && a.end_tok == b.start_tok && a.end_tok > 0 && a.end_tok < penalties.len() {
            penalties[a.end_tok] = -0.06;
        }
    }
    penalties
}

/// Exact CTC Viterbi forced alignment over `[T, V]` log-probabilities (`blank_id = 0`).
/// `blank_stay_penalties` has length `tokens.len() + 1` (for each blank state `2*i`).
/// Returns `(start_frame, end_frame)` for every token in `tokens`.
fn ctc_viterbi_align(
    log_probs: &[f32],
    num_frames: usize,
    vocab_size: usize,
    tokens: &[usize],
    blank_stay_penalties: &[f32],
) -> Result<Vec<(usize, usize)>> {
    let u = tokens.len();
    if u == 0 || num_frames == 0 {
        bail!("cannot align empty tokens or empty frames");
    }
    // Expanded blank-interleaved state sequence: [0, tok_0, 0, tok_1, ..., tok_{u-1}, 0]
    let s_len = 2 * u + 1;
    let mut states = vec![0usize; s_len];
    for (i, &tok) in tokens.iter().enumerate() {
        states[2 * i + 1] = tok.min(vocab_size - 1);
    }

    let neg_inf = f32::NEG_INFINITY;
    let mut prev = vec![neg_inf; s_len];
    let mut curr = vec![neg_inf; s_len];
    // Backpointer offset: 0 = stayed in s, 1 = came from s-1, 2 = came from s-2
    let mut back = vec![0u8; num_frames * s_len];

    prev[0] = log_probs[states[0]];
    if s_len > 1 {
        prev[1] = log_probs[states[1]];
    }

    for t in 1..num_frames {
        let row = &log_probs[t * vocab_size..(t + 1) * vocab_size];
        let bp_row = &mut back[t * s_len..(t + 1) * s_len];
        curr.fill(neg_inf);

        for s in 0..s_len {
            let emit = row[states[s]];
            let stay_pen = if s % 2 == 0 {
                blank_stay_penalties.get(s / 2).copied().unwrap_or(0.0)
            } else {
                0.0
            };
            let mut best = prev[s] + stay_pen;
            let mut step: u8 = 0;

            if s >= 1 && prev[s - 1] > best {
                best = prev[s - 1];
                step = 1;
            }
            if s >= 2 && states[s] != 0 && states[s] != states[s - 2] && prev[s - 2] > best {
                best = prev[s - 2];
                step = 2;
            }
            if best.is_finite() {
                curr[s] = best + emit;
                bp_row[s] = step;
            }
        }
        std::mem::swap(&mut prev, &mut curr);
    }

    // Choose best final state (last token or trailing blank)
    let mut s = if s_len >= 2 && prev[s_len - 2] > prev[s_len - 1] {
        s_len - 2
    } else {
        s_len - 1
    };

    // If audio was too short for all tokens, fall back to best finite state
    if !prev[s].is_finite() {
        s = prev
            .iter()
            .enumerate()
            .filter(|(_, v)| v.is_finite())
            .max_by(|(_, a), (_, b)| a.total_cmp(b))
            .map_or(0, |(idx, _)| idx);
    }

    let mut path = vec![0usize; num_frames];
    path[num_frames - 1] = s;
    for t in (1..num_frames).rev() {
        let step = back[t * s_len + s] as usize;
        s = s.saturating_sub(step);
        path[t - 1] = s;
    }

    let mut spans = vec![(usize::MAX, 0usize); u];
    for (t, &state_idx) in path.iter().enumerate() {
        if state_idx % 2 == 1 {
            let tok_idx = state_idx / 2;
            if t < spans[tok_idx].0 {
                spans[tok_idx].0 = t;
            }
            if t + 1 > spans[tok_idx].1 {
                spans[tok_idx].1 = t + 1;
            }
        }
    }

    // Interpolate any unvisited tokens cleanly between neighbors
    let mut last_frame = 0usize;
    for span in &mut spans {
        if span.0 == usize::MAX {
            span.0 = last_frame;
            span.1 = (last_frame + 1).min(num_frames);
        } else {
            last_frame = span.1;
        }
    }
    Ok(spans)
}

#[derive(Clone)]
struct WordRecord {
    line_idx: usize,
    text: String,
    start_tok: usize,
    end_tok: usize,
}

fn is_parenthesized_line(line: &str) -> bool {
    let t = line.trim();
    t.starts_with('(') && t.ends_with(')') && t.len() >= 3
}

/// Returns true when `candidate` echoes/repeats a substantial share of the words (or 4+ char word
/// prefixes, e.g. "beautiful" vs "beautifully") of `anchor`. Used to prevent Lead->BG acoustic
/// bleed from snapping a sequential echo line backwards onto the exact lead phrase it repeats.
fn is_echo_of_anchor(candidate: &str, anchor: &str) -> bool {
    fn norm_words(s: &str) -> Vec<String> {
        s.split(|c: char| !c.is_alphanumeric())
            .filter(|w| !w.is_empty())
            .map(|w| w.to_lowercase())
            .collect()
    }
    let cand_words = norm_words(candidate);
    let anc_words = norm_words(anchor);
    if cand_words.is_empty() || anc_words.is_empty() {
        return false;
    }
    let mut matched = 0usize;
    let mut long_stem_hit = false;
    for cw in &cand_words {
        let cw_len = cw.chars().count();
        let hit = anc_words.iter().any(|aw| {
            let aw_len = aw.chars().count();
            if aw == cw {
                if cw_len >= 5 {
                    long_stem_hit = true;
                }
                return true;
            }
            if cw_len >= 5 && aw_len >= 5 && cw.chars().take(5).eq(aw.chars().take(5)) {
                long_stem_hit = true;
                return true;
            }
            cw_len >= 4 && aw_len >= 4 && cw.chars().take(4).eq(aw.chars().take(4))
        });
        if hit {
            matched += 1;
        }
    }
    long_stem_hit || (matched as f32 / cand_words.len() as f32) >= 0.45
}

/// Measures actual Head-B non-blank acoustic activity over `[start_f .. end_f)`:
/// returns `(mean_non_blank_prob, active_frame_count)` where an active frame has `1 - P(blank) >= 0.12`.
fn head_b_activity(bg_lp: &[f32], vocab_size: usize, start_f: usize, end_f: usize) -> (f32, usize) {
    let total_frames = bg_lp.len() / vocab_size.max(1);
    let sf = start_f.min(total_frames);
    let ef = end_f.min(total_frames);
    if ef <= sf || vocab_size <= 1 {
        return (0.0, 0);
    }
    let mut non_blank_sum = 0.0_f32;
    let mut active_frames = 0usize;
    for t in sf..ef {
        let p_blk = bg_lp[t * vocab_size].exp().clamp(0.0, 1.0);
        let p_nb = 1.0 - p_blk;
        non_blank_sum += p_nb;
        if p_nb >= 0.12 {
            active_frames += 1;
        }
    }
    (non_blank_sum / (ef - sf) as f32, active_frames)
}

/// Mean peak token emission log-probability across a slice of tokens and their aligned frame spans.
fn mean_token_confidence(
    log_probs: &[f32],
    vocab_size: usize,
    tokens: &[usize],
    spans: &[(usize, usize)],
) -> f32 {
    if tokens.is_empty() || spans.len() != tokens.len() {
        return f32::NEG_INFINITY;
    }
    let total_frames = log_probs.len() / vocab_size.max(1);
    let mut sum = 0.0_f32;
    let mut count = 0usize;
    for (&tok, &(sf, ef)) in tokens.iter().zip(spans.iter()) {
        if sf >= total_frames || ef <= sf {
            continue;
        }
        let tok_c = tok.min(vocab_size - 1);
        let end = ef.min(total_frames);
        let mut best = f32::NEG_INFINITY;
        for t in sf..end {
            let v = log_probs[t * vocab_size + tok_c];
            if v > best {
                best = v;
            }
        }
        if best.is_finite() {
            sum += best;
            count += 1;
        }
    }
    if count == 0 {
        f32::NEG_INFINITY
    } else {
        sum / count as f32
    }
}

/// Three-pass dual-vocal forced alignment:
/// 1. Pass 1: Global serial CTC Viterbi on Lead head (`log_probs`).
/// 2. Pass 2 (when 2-head `log_probs_bg` is present): For each line, search a local window
///    around the previous line on Background head (`log_probs_bg`). Works for BOTH `(...)`
///    backing lines AND unparenthesized simultaneous duets!
/// 3. Pass 3 (when >= 1 overlapping background line is detected): Re-align Lead-only lines
///    on Lead head so overlapping background lines don't steal frames from Lead vocals.
fn align_lines_with_dual_vocal(
    lines: &[String],
    word_records: &[WordRecord],
    flat_tokens: &[usize],
    log_probs: &[f32],
    log_probs_bg: Option<&[f32]>,
    total_out_frames: usize,
    vocab_size: usize,
    frame_ms: f64,
    duration_ms: u64,
) -> Result<Vec<Value>> {
    // Pass 1: Serial global alignment on Lead head
    let blank_penalties = build_blank_stay_penalties(flat_tokens.len(), word_records);
    let mut token_spans = ctc_viterbi_align(
        log_probs,
        total_out_frames,
        vocab_size,
        flat_tokens,
        &blank_penalties,
    )?;

    let mut is_overlap = vec![false; lines.len()];
    let mut is_background = vec![false; lines.len()];
    let mut bg_line_spans: HashMap<usize, Vec<(usize, usize)>> = HashMap::new();

    if let Some(bg_lp) = log_probs_bg {
        // Group word indices and token ranges per line
        let mut line_tok_ranges: Vec<(usize, usize)> = vec![(usize::MAX, 0); lines.len()];
        let mut line_words: Vec<Vec<WordRecord>> = vec![Vec::new(); lines.len()];
        for w in word_records {
            if w.end_tok > w.start_tok {
                if w.start_tok < line_tok_ranges[w.line_idx].0 {
                    line_tok_ranges[w.line_idx].0 = w.start_tok;
                }
                if w.end_tok > line_tok_ranges[w.line_idx].1 {
                    line_tok_ranges[w.line_idx].1 = w.end_tok;
                }
            }
            line_words[w.line_idx].push(w.clone());
        }

        // Compute Pass-1 line frame bounds
        let mut line_frames: Vec<(usize, usize)> = vec![(0, 0); lines.len()];
        for i in 0..lines.len() {
            let (ts, te) = line_tok_ranges[i];
            if ts < te && te <= token_spans.len() {
                line_frames[i] = (token_spans[ts].0, token_spans[te - 1].1);
            }
        }

        let pad_before = 0usize; // Never pull a BG line before the lead line it overlaps!
        let pad_after = (1400.0 / frame_ms.max(1.0)).round() as usize;
        let min_overlap_frames = ((300.0 / frame_ms.max(1.0)).round() as usize).max(4);
        let echo_onset_delay = ((250.0 / frame_ms.max(1.0)).round() as usize).max(2);

        // Pass 2: Test each line `i >= 1` for simultaneous overlap with its preceding lead line
        let mut last_lead_idx: Option<usize> = if line_tok_ranges.first().is_some_and(|&(s, e)| s < e) {
            Some(0)
        } else {
            None
        };
        let mut bg_count_on_anchor: usize = 0;

        let mut anchor_with_bg: Vec<usize> = Vec::new();
        let min_stagger_frames = ((120.0 / frame_ms.max(1.0)).round() as usize).max(2);

        for i in 1..lines.len() {
            let (ts, te) = line_tok_ranges[i];
            let n_tok = te.saturating_sub(ts);
            if ts >= te || n_tok < 2 || te > flat_tokens.len() {
                continue;
            }
            let Some(anchor_idx) = last_lead_idx else {
                last_lead_idx = Some(i);
                bg_count_on_anchor = 0;
                continue;
            };
            let is_paren = is_parenthesized_line(&lines[i]);
            let max_bg_for_anchor = if is_paren { 2 } else { 1 };
            if bg_count_on_anchor >= max_bg_for_anchor {
                last_lead_idx = Some(i);
                bg_count_on_anchor = 0;
                continue;
            }
            let (anc_s, anc_e) = line_frames[anchor_idx];
            if anc_e <= anc_s {
                last_lead_idx = Some(i);
                bg_count_on_anchor = 0;
                continue;
            }

            // Cap search window before the next line's Pass-1 start so Pass 2 never steals into the next bar
            let next_start_cap = line_frames
                .get(i + 1)
                .filter(|&&(ns, ne)| ne > ns && ns > anc_s)
                .map(|&(ns, _)| ns)
                .unwrap_or(total_out_frames);
            let win_s = anc_s.saturating_sub(pad_before);
            let win_e = (anc_e + pad_after).min(next_start_cap).min(total_out_frames);
            if win_e <= win_s + n_tok + 2 {
                last_lead_idx = Some(i);
                bg_count_on_anchor = 0;
                continue;
            }

            // Rebase word token indices to 0..n_tok for local Viterbi
            let local_words: Vec<WordRecord> = line_words[i]
                .iter()
                .map(|w| WordRecord {
                    line_idx: 0,
                    text: w.text.clone(),
                    start_tok: w.start_tok.saturating_sub(ts),
                    end_tok: w.end_tok.saturating_sub(ts),
                })
                .collect();
            let local_tokens = &flat_tokens[ts..te];
            let local_pen = build_blank_stay_penalties(n_tok, &local_words);
            let bg_slice = &bg_lp[win_s * vocab_size..win_e * vocab_size];
            let Ok(local_spans) = ctc_viterbi_align(
                bg_slice,
                win_e - win_s,
                vocab_size,
                local_tokens,
                &local_pen,
            ) else {
                last_lead_idx = Some(i);
                bg_count_on_anchor = 0;
                continue;
            };

            let global_bg_spans: Vec<(usize, usize)> = local_spans
                .iter()
                .map(|&(a, b)| (a + win_s, b + win_s))
                .collect();
            let bg_s = global_bg_spans[0].0;
            let bg_e = global_bg_spans[n_tok - 1].1;
            let ov_s = bg_s.max(anc_s);
            let ov_e = bg_e.min(anc_e);
            let overlap = ov_e.saturating_sub(ov_s);
            let bg_dur_frames = bg_e.saturating_sub(bg_s);
            let max_sane_frames = ((n_tok as f64 * 600.0 + 2500.0) / frame_ms.max(1.0)) as usize;
            let overlap_frac = overlap as f32 / bg_dur_frames.max(1) as f32;

            if overlap < min_overlap_frames
                || overlap_frac < 0.28
                || bg_dur_frames < n_tok
                || bg_dur_frames > max_sane_frames
            {
                last_lead_idx = Some(i);
                bg_count_on_anchor = 0;
                continue;
            }

            // Require genuine Head-B non-blank acoustic activity during the overlapping segment
            let (mean_nb, active_frames) = head_b_activity(bg_lp, vocab_size, ov_s, ov_e);
            let conf_serial = mean_token_confidence(
                log_probs,
                vocab_size,
                local_tokens,
                &token_spans[ts..te],
            );
            let conf_bg = mean_token_confidence(
                bg_lp,
                vocab_size,
                local_tokens,
                &global_bg_spans,
            );
            let is_echo = is_echo_of_anchor(&lines[i], &lines[anchor_idx]);
            let (p1_s, _p1_e) = line_frames[i];
            let detached_from_pass1 = p1_s > 0 && bg_e <= p1_s;

            let accept = if is_paren {
                mean_nb >= 0.12
                    && active_frames >= 3
                    && ((conf_bg > -5.5 && conf_bg > conf_serial + 0.55)
                        || (conf_serial < -4.5 && conf_bg > -5.2))
            } else if is_echo {
                // Delayed same-phrase echo overlap (like Samurai "Very beautifully" -> "Very beautiful, uh"):
                // If Pass-1 Lead already heard the echo cleanly right after the anchor, don't yank it backward!
                bg_s >= anc_s + echo_onset_delay
                    && conf_serial < -3.5
                    && mean_nb >= 0.16
                    && active_frames >= 4
                    && conf_bg > -4.2
                    && conf_bg > conf_serial + 1.4
            } else {
                // Unparenthesized simultaneous / staggered overlap:
                // Never steal a line that Pass-1 Lead already aligned cleanly (`conf_serial > -2.6`),
                // and reject completely detached jumps (`bg_e <= p1_s`) unless Pass 1 was weak.
                let onset_ok = bg_s >= anc_s + min_stagger_frames || conf_bg > -2.5;
                let jump_ok = !detached_from_pass1 || conf_serial < -3.6;
                onset_ok
                    && jump_ok
                    && conf_serial <= -2.6
                    && mean_nb >= 0.16
                    && active_frames >= 4
                    && conf_bg > -4.6
                    && conf_bg > conf_serial + 1.4
            };

            if accept {
                is_overlap[i] = true;
                // Only mark right-aligned duet/background style for parenthesized or mostly-contained
                // backing lines; staggered overhanging bars stay left-aligned (matching BetterLyrics TTML!)
                is_background[i] = is_paren || overlap_frac >= 0.65;
                bg_count_on_anchor += 1;
                bg_line_spans.insert(i, global_bg_spans);
                if anchor_with_bg.last() != Some(&anchor_idx) {
                    anchor_with_bg.push(anchor_idx);
                }
            } else {
                last_lead_idx = Some(i);
                bg_count_on_anchor = 0;
            }
        }

        // Pass 3: Surgically re-align ONLY anchor lines that had promoted overlapping lines,
        // bounded to [anc_s .. next_lead_s] on Head A. Every other lead line keeps its exact
        // untouched Pass-1 alignment from the 700k-hour frozen backbone (zero collateral drift!).
        if !bg_line_spans.is_empty() {
            for &anchor_idx in &anchor_with_bg {
                let (ats, ate) = line_tok_ranges[anchor_idx];
                let a_ntok = ate.saturating_sub(ats);
                if ats >= ate || a_ntok == 0 || ate > flat_tokens.len() {
                    continue;
                }
                let (anc_s, _) = line_frames[anchor_idx];
                // Find the next non-overlapping lead line's Pass-1 start
                let mut next_lead_s = total_out_frames;
                for j in (anchor_idx + 1)..lines.len() {
                    if !is_overlap[j] && line_frames[j].1 > line_frames[j].0 {
                        next_lead_s = line_frames[j].0;
                        break;
                    }
                }
                let win_s = anc_s.min(total_out_frames);
                let win_e = next_lead_s.min(total_out_frames);
                if win_e <= win_s + a_ntok + 1 {
                    continue;
                }
                let local_words: Vec<WordRecord> = line_words[anchor_idx]
                    .iter()
                    .map(|w| WordRecord {
                        line_idx: 0,
                        text: w.text.clone(),
                        start_tok: w.start_tok.saturating_sub(ats),
                        end_tok: w.end_tok.saturating_sub(ats),
                    })
                    .collect();
                let local_tokens = &flat_tokens[ats..ate];
                let local_pen = build_blank_stay_penalties(a_ntok, &local_words);
                let lead_slice = &log_probs[win_s * vocab_size..win_e * vocab_size];
                if let Ok(local_spans) = ctc_viterbi_align(
                    lead_slice,
                    win_e - win_s,
                    vocab_size,
                    local_tokens,
                    &local_pen,
                ) {
                    for (k, &(a, b)) in local_spans.iter().enumerate() {
                        token_spans[ats + k] = (a + win_s, b + win_s);
                    }
                }
            }

            // Write confirmed Head-B overlapping spans into token_spans
            for (line_idx, spans) in bg_line_spans {
                let (ts, te) = line_tok_ranges[line_idx];
                if te - ts == spans.len() {
                    token_spans[ts..te].copy_from_slice(&spans);
                }
            }
        }
    }

    Ok(build_aligned_lines(
        lines,
        word_records,
        &token_spans,
        &is_overlap,
        &is_background,
        frame_ms,
        duration_ms,
    ))
}

fn build_aligned_lines(
    lines: &[String],
    words: &[WordRecord],
    token_spans: &[(usize, usize)],
    is_overlap: &[bool],
    is_background: &[bool],
    frame_ms: f64,
    duration_ms: u64,
) -> Vec<Value> {
    let mut per_line: Vec<Vec<Value>> = vec![Vec::new(); lines.len()];
    let mut line_bounds: Vec<(u64, u64)> = vec![(u64::MAX, 0); lines.len()];
    let mut prev_lead_end_ms = 0u64;
    let mut prev_line_word_end: Vec<u64> = vec![0u64; lines.len()];

    for w in words {
        let ov = is_overlap.get(w.line_idx).copied().unwrap_or(false);
        // Lead lines remain monotonic with previous lead lines; overlapping lines only
        // enforce monotonicity within their own line so they can overlap Lead freely!
        let min_start_ms = if ov {
            prev_line_word_end[w.line_idx]
        } else {
            prev_lead_end_ms.max(prev_line_word_end[w.line_idx])
        };

        let (start_ms, end_ms) = if w.end_tok > w.start_tok && w.end_tok <= token_spans.len() {
            let sf = token_spans[w.start_tok].0;
            let ef = token_spans[w.end_tok - 1].1;
            let s = ((sf as f64) * frame_ms).round() as u64;
            let e = ((ef as f64) * frame_ms).round() as u64;
            let s = s.max(min_start_ms).min(duration_ms.saturating_sub(40));
            let e = e.max(s + 80).min(duration_ms);
            (s, e)
        } else {
            let s = min_start_ms.min(duration_ms.saturating_sub(40));
            let e = (s + 160).min(duration_ms);
            (s, e)
        };
        prev_line_word_end[w.line_idx] = end_ms;
        if !ov {
            prev_lead_end_ms = end_ms;
        }

        if start_ms < line_bounds[w.line_idx].0 {
            line_bounds[w.line_idx].0 = start_ms;
        }
        if end_ms > line_bounds[w.line_idx].1 {
            line_bounds[w.line_idx].1 = end_ms;
        }
        per_line[w.line_idx].push(json!({
            "text": w.text,
            "start_ms": start_ms,
            "end_ms": end_ms,
        }));
    }

    let mut out = Vec::with_capacity(lines.len());
    let mut last_line_end = 0u64;
    for (idx, line_text) in lines.iter().enumerate() {
        let bg = is_background.get(idx).copied().unwrap_or(false);
        // Clamp stray first-word CTC boundary snaps (e.g. a 80ms word snapping to frame 0
        // followed by a >1s instrumental gap before word 1 of the same line)
        if per_line[idx].len() >= 2 {
            let w0_s = per_line[idx][0]["start_ms"].as_u64().unwrap_or(0);
            let w0_e = per_line[idx][0]["end_ms"].as_u64().unwrap_or(0);
            let w1_s = per_line[idx][1]["start_ms"].as_u64().unwrap_or(0);
            if w0_e.saturating_sub(w0_s) <= 240 && w1_s.saturating_sub(w0_e) >= 1000 {
                let new_e = w1_s;
                let new_s = w1_s.saturating_sub(180);
                per_line[idx][0]["start_ms"] = json!(new_s);
                per_line[idx][0]["end_ms"] = json!(new_e);
                line_bounds[idx].0 = new_s;
            }
        }
        let (s, e) = if line_bounds[idx].0 != u64::MAX {
            line_bounds[idx]
        } else {
            let s = last_line_end.min(duration_ms.saturating_sub(100));
            (s, (s + 1000).min(duration_ms))
        };
        if !bg {
            last_line_end = e;
        }
        out.push(json!({
            "text": line_text,
            "start_ms": s,
            "end_ms": e,
            "is_background": bg,
            "words": per_line[idx],
        }));
    }
    out
}

struct Args {
    zipa_model: PathBuf,
    zipa_tokens: PathBuf,
    renikud_model: Option<PathBuf>,
    audio: PathBuf,
    lyrics: PathBuf,
    output: PathBuf,
    espeak: Option<String>,
    espeak_lib: Option<PathBuf>,
    espeak_data: Option<PathBuf>,
    threads: usize,
}

impl Args {
    fn parse(mut args: impl Iterator<Item = OsString>) -> Result<Self> {
        let mut zipa_model = None;
        let mut zipa_tokens = None;
        let mut renikud_model = None;
        let mut audio = None;
        let mut lyrics = None;
        let mut output = None;
        let mut espeak = None;
        let mut espeak_lib = None;
        let mut espeak_data = None;
        let mut threads = DEFAULT_THREADS;

        while let Some(arg) = args.next() {
            match arg.to_string_lossy().as_ref() {
                "--zipa-model" => zipa_model = args.next().map(PathBuf::from),
                "--zipa-tokens" => zipa_tokens = args.next().map(PathBuf::from),
                "--renikud-model" => renikud_model = args.next().map(PathBuf::from),
                "--audio" => audio = args.next().map(PathBuf::from),
                "--lyrics" => lyrics = args.next().map(PathBuf::from),
                "--output" => output = args.next().map(PathBuf::from),
                "--espeak" => espeak = args.next().map(|s| s.to_string_lossy().into_owned()),
                "--espeak-lib" => espeak_lib = args.next().map(PathBuf::from),
                "--espeak-data" => espeak_data = args.next().map(PathBuf::from),
                "--threads" => {
                    let raw = args.next().context("missing --threads value")?;
                    threads = raw.to_string_lossy().parse().context("invalid --threads")?;
                }
                "--help" | "-h" => {
                    println!(
                        "archivetune-model-runner align --zipa-model <zipa.onnx> --zipa-tokens <tokens.txt> [--renikud-model <renikud.onnx>] [--espeak-lib <libespeak-ng>] [--espeak-data <dir>] --audio <16k.wav> --lyrics <lines.json> --output <aligned.json>"
                    );
                    std::process::exit(0);
                }
                other => bail!("unknown argument {other}"),
            }
        }
        Ok(Self {
            zipa_model: zipa_model.context("missing --zipa-model")?,
            zipa_tokens: zipa_tokens.context("missing --zipa-tokens")?,
            renikud_model,
            audio: audio.context("missing --audio")?,
            lyrics: lyrics.context("missing --lyrics")?,
            output: output.context("missing --output")?,
            espeak,
            espeak_lib,
            espeak_data,
            threads: threads.clamp(1, 16),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::{
        WordRecord, build_blank_stay_penalties, ctc_viterbi_align, normalize_word_for_espeak,
        strip_non_sung_section_tags,
    };

    #[test]
    fn ctc_viterbi_recovers_ordered_token_frames() {
        // 12 frames, 5 classes (0=blk, 1=a, 2=b, 3=c)
        let mut lp = vec![-10.0_f32; 12 * 5];
        let peaks = [0, 0, 1, 1, 0, 2, 2, 2, 0, 3, 3, 0];
        for (t, &cls) in peaks.iter().enumerate() {
            lp[t * 5 + cls] = -0.05;
        }
        let spans = ctc_viterbi_align(&lp, 12, 5, &[1, 2, 3], &[0.0; 4]).unwrap();
        assert_eq!(spans[0], (2, 4));
        assert_eq!(spans[1], (5, 8));
        assert_eq!(spans[2], (9, 11));
    }

    #[test]
    fn intra_word_blank_penalty_prevents_early_transient_word_stretch() {
        // 30 frames: a fake transient for token 1 at frame 0, then blanks, then real word [1, 2] at frames 22..25
        let mut lp = vec![-8.0_f32; 30 * 4];
        for t in 0..30 {
            lp[t * 4 + 0] = -0.05; // blank dominant
        }
        lp[0 * 4 + 1] = -0.2; // early fake transient slightly better than token 1 at frame 22
        lp[22 * 4 + 1] = -1.2;
        lp[23 * 4 + 2] = -0.2;
        lp[24 * 4 + 2] = -0.2;

        let words = vec![WordRecord {
            line_idx: 0,
            text: "Find".to_owned(),
            start_tok: 0,
            end_tok: 2,
        }];
        let pen = build_blank_stay_penalties(2, &words);
        let spans = ctc_viterbi_align(&lp, 30, 4, &[1, 2], &pen).unwrap();
        // With intra-word blank penalty, token 1 stays clustered next to token 2 at frame 22 instead of stretching from frame 0!
        assert!(spans[0].0 >= 20, "expected word start near real vocal (>=20), got {:?}", spans);
    }

    #[test]
    fn strips_bracketed_section_headers_without_touching_sung_adlibs() {
        assert_eq!(strip_non_sung_section_tags("[אינטרו: לאבי סיפרה]"), None);
        assert_eq!(strip_non_sung_section_tags("[ורס רץ]"), None);
        assert_eq!(strip_non_sung_section_tags("[Verse 1: Artist]"), None);
        assert_eq!(
            strip_non_sung_section_tags("(Guyku music)"),
            Some("(Guyku music)".to_owned())
        );
        assert_eq!(
            strip_non_sung_section_tags("[Chorus] Can you be? (way up)"),
            Some("Can you be? (way up)".to_owned())
        );
        assert_eq!(normalize_word_for_espeak("6'4"), "6 4");
    }

    #[test]
    fn dual_vocal_pass2_aligns_overlapping_background_lines_without_parens() {
        use super::align_lines_with_dual_vocal;

        // 40 frames (40ms each -> 1600ms total), 6 classes (0=blk, 1..5 phonemes)
        // Lead sings line 0 ([1, 2]) at frames 4..18 and line 2 ([5, 1]) at frames 24..34.
        // Background sings line 1 ([3, 4]) SIMULTANEOUSLY at frames 8..16 (NOT in parens!).
        let t_total = 40usize;
        let v = 6usize;
        let mut lead_lp = vec![-8.0_f32; t_total * v];
        let mut bg_lp = vec![-8.0_f32; t_total * v];
        for t in 0..t_total {
            lead_lp[t * v] = -0.05;
            bg_lp[t * v] = -0.05;
        }
        // Lead line 0: tokens 1, 2 at frames 4..18
        for t in 4..11 {
            lead_lp[t * v + 1] = -0.1;
            lead_lp[t * v] = -4.0;
        }
        for t in 11..18 {
            lead_lp[t * v + 2] = -0.1;
            lead_lp[t * v] = -4.0;
        }
        // Lead line 2: tokens 5, 1 at frames 24..34
        for t in 24..29 {
            lead_lp[t * v + 5] = -0.1;
            lead_lp[t * v] = -4.0;
        }
        for t in 29..34 {
            lead_lp[t * v + 1] = -0.1;
            lead_lp[t * v] = -4.0;
        }
        // Background line 1: tokens 3, 4 overlapping line 0 at frames 8..16!
        for t in 8..12 {
            bg_lp[t * v + 3] = -0.1;
            bg_lp[t * v] = -4.0;
        }
        for t in 12..16 {
            bg_lp[t * v + 4] = -0.1;
            bg_lp[t * v] = -4.0;
        }

        let lines = vec![
            "lead one".to_owned(),
            "duet overlap".to_owned(),
            "lead two".to_owned(),
        ];
        let words = vec![
            WordRecord { line_idx: 0, text: "lead".to_owned(), start_tok: 0, end_tok: 1 },
            WordRecord { line_idx: 0, text: "one".to_owned(), start_tok: 1, end_tok: 2 },
            WordRecord { line_idx: 1, text: "duet".to_owned(), start_tok: 2, end_tok: 3 },
            WordRecord { line_idx: 1, text: "overlap".to_owned(), start_tok: 3, end_tok: 4 },
            WordRecord { line_idx: 2, text: "lead".to_owned(), start_tok: 4, end_tok: 5 },
            WordRecord { line_idx: 2, text: "two".to_owned(), start_tok: 5, end_tok: 6 },
        ];
        let flat_tokens = vec![1, 2, 3, 4, 5, 1];
        let out = align_lines_with_dual_vocal(
            &lines,
            &words,
            &flat_tokens,
            &lead_lp,
            Some(&bg_lp),
            t_total,
            v,
            40.0,
            1600,
        )
        .unwrap();

        assert_eq!(out[0]["is_background"], false);
        assert_eq!(out[1]["is_background"], true);
        assert_eq!(out[2]["is_background"], false);
        let l0_start = out[0]["start_ms"].as_u64().unwrap();
        let l0_end = out[0]["end_ms"].as_u64().unwrap();
        let l1_start = out[1]["start_ms"].as_u64().unwrap();
        let l1_end = out[1]["end_ms"].as_u64().unwrap();
        assert!(
            l1_start < l0_end && l1_end > l0_start,
            "expected line 1 ({l1_start}..{l1_end}) to overlap line 0 ({l0_start}..{l0_end})"
        );
    }

    #[test]
    fn dual_vocal_pass2_rejects_solo_echo_bleed_without_head_b_activity() {
        use super::{align_lines_with_dual_vocal, is_echo_of_anchor};

        assert!(is_echo_of_anchor("Very beautiful, uh", "Very beautifully alliterated"));
        assert!(is_echo_of_anchor("Took a tea", "Lit a fag, took a drag, took a tea"));
        assert!(!is_echo_of_anchor("we suffer stifling pains", "distrusting his own judgment"));

        // Solo track: Head B stays >98% blank with only tiny -4.5 residual bleed on the repeated phrase
        let t_total = 60usize;
        let v = 6usize;
        let mut lead_lp = vec![-8.0_f32; t_total * v];
        let mut bg_lp = vec![-8.0_f32; t_total * v];
        for t in 0..t_total {
            lead_lp[t * v] = -0.02;
            bg_lp[t * v] = -0.01; // ~99% blank!
        }
        // Lead line 0 ("Really neat") at frames 5..20; sequential echo line 1 ("Really neat") at frames 25..40
        for t in 5..12 {
            lead_lp[t * v + 1] = -0.1;
            lead_lp[t * v] = -4.0;
            bg_lp[t * v + 1] = -4.5; // faint bleed, still blank argmax
        }
        for t in 12..20 {
            lead_lp[t * v + 2] = -0.1;
            lead_lp[t * v] = -4.0;
            bg_lp[t * v + 2] = -4.5;
        }
        for t in 25..32 {
            lead_lp[t * v + 1] = -0.2;
            lead_lp[t * v] = -3.5;
        }
        for t in 32..40 {
            lead_lp[t * v + 2] = -0.2;
            lead_lp[t * v] = -3.5;
        }

        let lines = vec!["Really neat".to_owned(), "Really neat".to_owned()];
        let words = vec![
            WordRecord { line_idx: 0, text: "Really".to_owned(), start_tok: 0, end_tok: 1 },
            WordRecord { line_idx: 0, text: "neat".to_owned(), start_tok: 1, end_tok: 2 },
            WordRecord { line_idx: 1, text: "Really".to_owned(), start_tok: 2, end_tok: 3 },
            WordRecord { line_idx: 1, text: "neat".to_owned(), start_tok: 3, end_tok: 4 },
        ];
        let flat_tokens = vec![1, 2, 1, 2];
        let out = align_lines_with_dual_vocal(
            &lines,
            &words,
            &flat_tokens,
            &lead_lp,
            Some(&bg_lp),
            t_total,
            v,
            40.0,
            2400,
        )
        .unwrap();

        assert_eq!(out[0]["is_background"], false);
        assert_eq!(out[1]["is_background"], false);
        assert!(out[1]["start_ms"].as_u64().unwrap() >= out[0]["end_ms"].as_u64().unwrap());
    }
}
