use std::{
    ffi::OsString,
    fs,
    path::PathBuf,
    time::Instant,
};

use anyhow::{Context, Result, bail};
use ort::{inputs, value::Tensor};
use serde_json::{Value, json};
use tokenizers::{PaddingDirection, PaddingParams, PaddingStrategy, Tokenizer, TruncationParams};

use crate::{emit, model_runtime};

const DEFAULT_MAX_LENGTH: usize = 512;
const DEFAULT_THREADS: usize = 4;
const DEFAULT_BATCH_SIZE: usize = 8;
const NUM_LABELS: usize = 3;
const PAD_TOKEN_ID: u32 = 0;

pub fn run(args: impl Iterator<Item = OsString>) -> Result<()> {
    let args = Args::parse(args)?;

    let raw_input = fs::read_to_string(&args.input)
        .with_context(|| format!("read {}", args.input.display()))?;
    let input_json: Value = serde_json::from_str(&raw_input).context("parse input json")?;
    let texts: Vec<String> = input_json["inputs"]
        .as_array()
        .context("input json is missing 'inputs' array")?
        .iter()
        .map(|v| v.as_str().unwrap_or_default().to_owned())
        .collect();

    if texts.is_empty() {
        let empty = json!({ "scores": [] });
        fs::write(&args.output, serde_json::to_vec(&empty)?)
            .with_context(|| format!("write {}", args.output.display()))?;
        emit(json!({ "type": "done", "task": "lyrics-extract", "count": 0, "milliseconds": 0 }));
        return Ok(());
    }

    emit(json!({ "type": "loading", "backend": "cpu", "task": "lyrics-extract" }));
    let load_started = Instant::now();

    let mut tokenizer = Tokenizer::from_file(&args.tokenizer)
        .map_err(|e| anyhow::anyhow!("load tokenizer {}: {e}", args.tokenizer.display()))?;
    tokenizer
        .with_truncation(Some(TruncationParams {
            max_length: args.max_length,
            ..Default::default()
        }))
        .map_err(|e| anyhow::anyhow!("configure truncation: {e}"))?;
    tokenizer.with_padding(Some(PaddingParams {
        strategy: PaddingStrategy::BatchLongest,
        direction: PaddingDirection::Right,
        pad_id: PAD_TOKEN_ID,
        pad_token: "<pad>".to_owned(),
        ..Default::default()
    }));

    model_runtime::init_onnx_runtime()?;
    let (mut session, backend) = model_runtime::load_gpu_or_cpu_session(&args.model, args.threads, false)?;

    emit(json!({
        "type": "loaded",
        "backend": backend,
        "task": "lyrics-extract",
        "milliseconds": load_started.elapsed().as_millis(),
    }));

    let started = Instant::now();
    let mut all_scores = Vec::with_capacity(texts.len());

    for chunk in texts.chunks(DEFAULT_BATCH_SIZE) {
        let encodings = tokenizer
            .encode_batch(chunk.to_vec(), true)
            .map_err(|e| anyhow::anyhow!("tokenize batch: {e}"))?;
        let batch_size = encodings.len();
        let seq_len = encodings.first().map_or(0, |e| e.get_ids().len());
        if seq_len == 0 {
            for _ in 0..batch_size {
                all_scores.push(json!({
                    "not_lyrics": 1.0,
                    "original_lyrics": 0.0,
                    "alt_lyrics": 0.0,
                    "label": 0,
                }));
            }
            continue;
        }

        let mut ids = Vec::with_capacity(batch_size * seq_len);
        let mut mask = Vec::with_capacity(batch_size * seq_len);
        for enc in &encodings {
            for &id in enc.get_ids() {
                ids.push(id as i64);
            }
            for &m in enc.get_attention_mask() {
                mask.push(m as i64);
            }
        }

        let ids_tensor = Tensor::from_array(([batch_size, seq_len], ids))?;
        let mask_tensor = Tensor::from_array(([batch_size, seq_len], mask))?;
        let outputs = session.run(inputs![
            "input_ids" => ids_tensor,
            "attention_mask" => mask_tensor,
        ])?;

        let (shape, logits) = outputs["logits"].try_extract_tensor::<f32>()?;
        if shape.len() == 2 && shape[0] as usize == batch_size && shape[1] as usize == NUM_LABELS {
            // Legacy v2 block-level sequence classification: [batch, 3]
            for row in logits.chunks_exact(NUM_LABELS) {
                let probs = softmax3(row[0], row[1], row[2]);
                let label = argmax3(probs);
                all_scores.push(json!({
                    "not_lyrics": probs[0],
                    "original_lyrics": probs[1],
                    "alt_lyrics": probs[2],
                    "label": label,
                }));
            }
        } else if shape.len() == 3
            && shape[0] as usize == batch_size
            && shape[1] as usize == seq_len
            && shape[2] as usize == NUM_LABELS
        {
            // v3 line-level token classification: [batch, seq_len, 3]
            for (b, enc) in encodings.iter().enumerate() {
                let text = &chunk[b];
                let token_logits = &logits[b * seq_len * NUM_LABELS..(b + 1) * seq_len * NUM_LABELS];
                let score_json = pool_line_token_logits(
                    text,
                    enc.get_offsets(),
                    enc.get_attention_mask(),
                    token_logits,
                );
                all_scores.push(score_json);
            }
        } else {
            bail!(
                "unexpected lyrics-extract logits shape: {:?} (batch={batch_size}, seq={seq_len})",
                shape
            );
        }
    }

    let result = json!({ "scores": all_scores });
    fs::write(&args.output, serde_json::to_vec(&result)?)
        .with_context(|| format!("write {}", args.output.display()))?;

    emit(json!({
        "type": "done",
        "task": "lyrics-extract",
        "count": all_scores.len(),
        "milliseconds": started.elapsed().as_millis(),
        "output": args.output,
    }));
    Ok(())
}

fn softmax3(a: f32, b: f32, c: f32) -> [f32; 3] {
    let m = a.max(b).max(c);
    let ea = (a - m).exp();
    let eb = (b - m).exp();
    let ec = (c - m).exp();
    let sum = (ea + eb + ec).max(1e-12);
    [ea / sum, eb / sum, ec / sum]
}

fn argmax3(p: [f32; 3]) -> usize {
    if p[1] >= p[0] && p[1] >= p[2] {
        1
    } else if p[2] >= p[0] && p[2] >= p[1] {
        2
    } else {
        0
    }
}

/// Pools per-token logits `[seq_len, 3]` over every non-empty line following `Block:\n` using
/// the tokenizer's UTF-8 byte offsets, matching `train_line_extractor.py`'s exact span pooling.
fn pool_line_token_logits(
    text: &str,
    offsets: &[(usize, usize)],
    attention_mask: &[u32],
    token_logits: &[f32],
) -> Value {
    let body_start = text
        .find("Block:\n")
        .map(|idx| idx + "Block:\n".len())
        .unwrap_or(0);
    let body = &text[body_start..];

    let mut line_spans: Vec<(usize, usize, &str)> = Vec::new();
    let mut cursor = body_start;
    for raw_line in body.split('\n') {
        let line_len = raw_line.len();
        let trimmed = raw_line.trim();
        if !trimmed.is_empty() {
            let lead = raw_line.len() - raw_line.trim_start().len();
            let start = cursor + lead;
            let end = start + trimmed.len();
            line_spans.push((start, end, trimmed));
        }
        cursor += line_len + 1;
    }

    let mut line_results = Vec::with_capacity(line_spans.len());
    let mut orig_probs = Vec::new();
    let mut alt_probs = Vec::new();
    let mut not_probs = Vec::new();

    for (s_start, s_end, line_text) in line_spans {
        let mut sum = [0.0f32; NUM_LABELS];
        let mut count = 0usize;
        for (t, &(o0, o1)) in offsets.iter().enumerate() {
            if t >= attention_mask.len() || attention_mask[t] == 0 {
                break;
            }
            if o1 <= o0 {
                continue; // special token
            }
            if o1 <= s_start {
                continue;
            }
            if o0 >= s_end {
                break;
            }
            let base = t * NUM_LABELS;
            if base + 2 < token_logits.len() {
                sum[0] += token_logits[base];
                sum[1] += token_logits[base + 1];
                sum[2] += token_logits[base + 2];
                count += 1;
            }
        }
        let probs = if count > 0 {
            let inv = 1.0 / count as f32;
            softmax3(sum[0] * inv, sum[1] * inv, sum[2] * inv)
        } else {
            // Line lay past truncation window; treat conservatively as non-lyric (caller windows long blocks).
            [1.0, 0.0, 0.0]
        };
        let label = argmax3(probs);
        match label {
            1 => orig_probs.push(probs[1]),
            2 => alt_probs.push(probs[2]),
            _ => not_probs.push(probs[0]),
        }
        line_results.push(json!({
            "text": line_text,
            "not_lyrics": probs[0],
            "original_lyrics": probs[1],
            "alt_lyrics": probs[2],
            "label": label,
        }));
    }

    let (block_label, p_not, p_orig, p_alt) = if !orig_probs.is_empty() {
        let mean_orig = orig_probs.iter().sum::<f32>() / orig_probs.len() as f32;
        (1usize, (1.0 - mean_orig).max(0.0), mean_orig, 0.0f32)
    } else if !alt_probs.is_empty() {
        let mean_alt = alt_probs.iter().sum::<f32>() / alt_probs.len() as f32;
        (2usize, (1.0 - mean_alt).max(0.0), 0.0f32, mean_alt)
    } else {
        let mean_not = if not_probs.is_empty() {
            1.0f32
        } else {
            not_probs.iter().sum::<f32>() / not_probs.len() as f32
        };
        (0usize, mean_not, 0.0f32, 0.0f32)
    };

    json!({
        "not_lyrics": p_not,
        "original_lyrics": p_orig,
        "alt_lyrics": p_alt,
        "label": block_label,
        "lines": line_results,
    })
}

#[derive(Debug)]
struct Args {
    model: PathBuf,
    tokenizer: PathBuf,
    input: PathBuf,
    output: PathBuf,
    max_length: usize,
    threads: usize,
}

impl Args {
    fn parse(mut args: impl Iterator<Item = OsString>) -> Result<Self> {
        let mut model = None;
        let mut tokenizer = None;
        let mut input = None;
        let mut output = None;
        let mut max_length = DEFAULT_MAX_LENGTH;
        let mut threads = DEFAULT_THREADS;

        while let Some(arg) = args.next() {
            match arg.to_string_lossy().as_ref() {
                "--model" => model = args.next().map(PathBuf::from),
                "--tokenizer" => tokenizer = args.next().map(PathBuf::from),
                "--input" => input = args.next().map(PathBuf::from),
                "--output" => output = args.next().map(PathBuf::from),
                "--max-length" => {
                    let raw = args.next().context("missing value for --max-length")?;
                    max_length = raw
                        .to_string_lossy()
                        .parse()
                        .context("invalid --max-length")?;
                }
                "--threads" => {
                    let raw = args.next().context("missing value for --threads")?;
                    threads = raw
                        .to_string_lossy()
                        .parse()
                        .context("invalid --threads")?;
                }
                "--help" | "-h" => {
                    println!(
                        "archivetune-model-runner lyrics-extract --model <mmbert.onnx> --tokenizer <tokenizer.json> --input <blocks.json> --output <scores.json>"
                    );
                    std::process::exit(0);
                }
                other => bail!("unknown argument {other}"),
            }
        }
        Ok(Self {
            model: model.context("missing --model")?,
            tokenizer: tokenizer.context("missing --tokenizer")?,
            input: input.context("missing --input")?,
            output: output.context("missing --output")?,
            max_length: max_length.clamp(32, 1024),
            threads: threads.clamp(1, 16),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::{argmax3, pool_line_token_logits, softmax3};

    #[test]
    fn softmax_sums_to_one_and_preserves_argmax() {
        let p = softmax3(-2.0, 4.5, 0.2);
        let sum = p[0] + p[1] + p[2];
        assert!((sum - 1.0).abs() < 1e-5, "sum={sum}");
        assert_eq!(argmax3(p), 1);
        assert!(p[1] > 0.98);
    }

    #[test]
    fn line_token_pooling_handles_multibyte_hebrew_and_excludes_credits() {
        let text = "Song: קורדרוי - מלך\nBlock:\nמילים: יוסי\nאתה כבר לא המלך יותר";
        let body_start = text.find("Block:\n").unwrap() + "Block:\n".len();
        let line1 = "מילים: יוסי";
        let l1_start = body_start;
        let l1_end = l1_start + line1.len();
        let l2_start = l1_end + 1;
        let l2_end = text.len();

        let offsets = vec![(0, 0), (0, body_start), (l1_start, l1_end), (l2_start, l2_end), (0, 0)];
        let mask = vec![1, 1, 1, 1, 1];
        // Token 2 (credit line) -> label 0; Token 3 (lyric line) -> label 1
        let logits = vec![
            0.0, 0.0, 0.0,
            0.0, 0.0, 0.0,
            5.0, -2.0, -2.0,
            -2.0, 5.0, -2.0,
            0.0, 0.0, 0.0,
        ];
        let out = pool_line_token_logits(text, &offsets, &mask, &logits);
        assert_eq!(out["label"].as_u64(), Some(1));
        let lines = out["lines"].as_array().unwrap();
        assert_eq!(lines.len(), 2);
        assert_eq!(lines[0]["text"].as_str(), Some("מילים: יוסי"));
        assert_eq!(lines[0]["label"].as_u64(), Some(0));
        assert_eq!(lines[1]["text"].as_str(), Some("אתה כבר לא המלך יותר"));
        assert_eq!(lines[1]["label"].as_u64(), Some(1));
    }
}
