use std::{
    collections::HashSet,
    ffi::OsString,
    fs,
    path::PathBuf,
    time::Instant,
};

use anyhow::{Context, Result, bail};
use ort::{inputs, value::Tensor};
use serde_json::{Value, json};

use crate::{emit, model_runtime};

const MAX_BYTES: usize = 256;
const NUM_STRUCT_FEATS: usize = 16;
const PAD_ID: i64 = 0;
const CLS_ID: i64 = 1;
const SEP_ID: i64 = 2;
const DEFAULT_THREADS: usize = 4;

const SONG_URL_HINTS: &[&str] = &[
    "lyrics", "lyric", "/track/", "/song/", "/songs/", "wrkid=", "/tabs/songs/",
    "מילים", "שיר", "歌詞", "가사", "letra", "paroles", "текст", "كلمات",
];

const CONTAINER_HINTS: &[&str] = &[
    "/album/", "/albums/", "/artist/", "/artists/", "/artist?", "/band/",
    "/music", "/discography", "prfid=", "discography", "album", "אלבום", "אמן",
];

const NAV_JUNK_HINTS: &[&str] = &[
    "login", "log in", "sign in", "sign up", "signup", "register", "privacy",
    "terms", "cookie", "about", "contact", "help", "faq", "merch", "/merch",
    "store", "cart", "checkout", "subscribe", "/tag/", "/tags/", "/genre/",
    "facebook.com", "twitter.com", "x.com/", "instagram.com", "tiktok.com",
    "youtube.com", "youtu.be", "spotify.com", "music.apple.com", "soundcloud.com",
    "missingsong", "הוסף שיר", "התחבר", "תקנון", "פרטיות", "צור קשר", "ראשי",
];

const ALT_VERSION_TERMS: &[&str] = &[
    "remix", "cover", "instrumental", "karaoke", "live", "slowed", "reverb",
    "nightcore", "acoustic", "translation", "romanized", "רמיקס", "קאבר", "תרגום",
];

pub fn run(args: impl Iterator<Item = OsString>) -> Result<()> {
    let args = Args::parse(args)?;

    let raw = fs::read_to_string(&args.input)
        .with_context(|| format!("read {}", args.input.display()))?;
    let payload: Value = serde_json::from_str(&raw).context("parse link-score input json")?;
    let artist = payload["artist"].as_str().unwrap_or("").trim();
    let title = payload["title"].as_str().unwrap_or("").trim();
    let page_title = payload["page_title"].as_str().unwrap_or("").trim();
    let page_url = payload["page_url"].as_str().unwrap_or("").trim();
    let links = payload["links"]
        .as_array()
        .context("link-score json missing 'links' array")?;

    emit(json!({ "type": "loading", "backend": "cpu", "task": "link-score" }));
    let load_started = Instant::now();
    model_runtime::init_onnx_runtime()?;
    let mut session = model_runtime::load_cpu_session(&args.model, args.threads)?;
    emit(json!({
        "type": "loaded",
        "backend": "cpu",
        "task": "link-score",
        "milliseconds": load_started.elapsed().as_millis(),
    }));

    if links.is_empty() {
        let out = json!({ "scores": [] });
        fs::write(&args.output, serde_json::to_vec(&out)?)
            .with_context(|| format!("write {}", args.output.display()))?;
        emit(json!({ "type": "done", "task": "link-score", "links": 0, "milliseconds": 0 }));
        return Ok(());
    }

    let started = Instant::now();
    let n = links.len();
    let mut batch_bytes = vec![PAD_ID; n * MAX_BYTES];
    let mut batch_feats = vec![0.0_f32; n * NUM_STRUCT_FEATS];

    for (i, item) in links.iter().enumerate() {
        let link_text = item["text"].as_str().unwrap_or("");
        let link_url = item["href"].as_str().unwrap_or("");
        let (bytes, feats) = encode_example(artist, title, page_title, page_url, link_text, link_url);
        batch_bytes[i * MAX_BYTES..(i + 1) * MAX_BYTES].copy_from_slice(&bytes);
        batch_feats[i * NUM_STRUCT_FEATS..(i + 1) * NUM_STRUCT_FEATS].copy_from_slice(&feats);
    }

    let byte_tensor = Tensor::from_array(([n, MAX_BYTES], batch_bytes))?;
    let feat_tensor = Tensor::from_array(([n, NUM_STRUCT_FEATS], batch_feats))?;
    let outputs = session.run(inputs![
        "byte_ids" => byte_tensor,
        "struct_feats" => feat_tensor,
    ])?;

    let (_, logits) = outputs["logits"].try_extract_tensor::<f32>()?;
    let mut scores = Vec::with_capacity(n);
    for i in 0..n {
        let row = &logits[i * 3..(i + 1) * 3];
        let (p0, p1, p2) = softmax3(row[0], row[1], row[2]);
        let label = if p2 >= p1 && p2 >= p0 {
            2
        } else if p1 >= p0 {
            1
        } else {
            0
        };
        scores.push(json!({
            "p_skip": p0,
            "p_container": p1,
            "p_song": p2,
            "label": label,
        }));
    }

    let out = json!({ "scores": scores });
    fs::write(&args.output, serde_json::to_vec(&out)?)
        .with_context(|| format!("write {}", args.output.display()))?;

    emit(json!({
        "type": "done",
        "task": "link-score",
        "links": n,
        "milliseconds": started.elapsed().as_millis(),
        "output": args.output,
    }));
    Ok(())
}

fn softmax3(a: f32, b: f32, c: f32) -> (f64, f64, f64) {
    let m = a.max(b).max(c) as f64;
    let ea = ((a as f64) - m).exp();
    let eb = ((b as f64) - m).exp();
    let ec = ((c as f64) - m).exp();
    let sum = (ea + eb + ec).max(1e-12);
    (ea / sum, eb / sum, ec / sum)
}

fn strip_title_noise(title: &str) -> String {
    // Strip common parenthesized/bracketed release noise (mirrors Python TITLE_NOISE_RE)
    let noise_prefixes = [
        "official", "lyric", "audio", "video", "hd", "hq", "4k", "best version",
        "full version", "unreleased", "leaked", "leak", "remaster", "clean",
        "explicit", "feat", "ft.", "prod",
    ];
    let mut out = String::with_capacity(title.len());
    let chars: Vec<char> = title.chars().collect();
    let mut i = 0;
    while i < chars.len() {
        let ch = chars[i];
        if ch == '(' || ch == '[' {
            let close = if ch == '(' { ')' } else { ']' };
            if let Some(rel_end) = chars[i + 1..].iter().position(|&c| c == close) {
                let inner: String = chars[i + 1..i + 1 + rel_end].iter().collect();
                let inner_low = inner.trim().to_lowercase();
                if noise_prefixes.iter().any(|p| inner_low.starts_with(p)) {
                    out.push(' ');
                    i += rel_end + 2;
                    continue;
                }
            }
        }
        out.push(ch);
        i += 1;
    }
    let collapsed = out.split_whitespace().collect::<Vec<_>>().join(" ");
    if collapsed.is_empty() {
        title.trim().to_owned()
    } else {
        collapsed
    }
}

fn strip_diacritics_and_lower(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for ch in s.to_lowercase().chars() {
        let code = ch as u32;
        if (0x0591..=0x05C7).contains(&code) || (0x0300..=0x036F).contains(&code) {
            continue;
        }
        // Basic Latin accent folding
        let mapped = match ch {
            'á' | 'à' | 'â' | 'ä' | 'ã' | 'å' => 'a',
            'é' | 'è' | 'ê' | 'ë' => 'e',
            'í' | 'ì' | 'î' | 'ï' => 'i',
            'ó' | 'ò' | 'ô' | 'ö' | 'õ' => 'o',
            'ú' | 'ù' | 'û' | 'ü' => 'u',
            'ñ' => 'n',
            'ç' => 'c',
            other => other,
        };
        out.push(mapped);
    }
    out
}

fn normalize_words(s: &str) -> Vec<String> {
    let clean = strip_diacritics_and_lower(s);
    let mut words = Vec::new();
    let mut cur = String::new();
    for ch in clean.chars() {
        if ch.is_alphanumeric() {
            cur.push(ch);
        } else if !cur.is_empty() {
            let char_count = cur.chars().count();
            if char_count >= 2 || (char_count == 1 && cur.chars().next().is_some_and(|c| c as u32 > 127)) {
                words.push(std::mem::take(&mut cur));
            } else {
                cur.clear();
            }
        }
    }
    if !cur.is_empty() {
        let char_count = cur.chars().count();
        if char_count >= 2 || (char_count == 1 && cur.chars().next().is_some_and(|c| c as u32 > 127)) {
            words.push(cur);
        }
    }
    words
}

fn char_trigrams(s: &str) -> HashSet<String> {
    let compact: Vec<char> = normalize_words(s).concat().chars().collect();
    let mut set = HashSet::new();
    if compact.is_empty() {
        return set;
    }
    if compact.len() < 3 {
        set.insert(compact.into_iter().collect());
        return set;
    }
    for w in compact.windows(3) {
        set.insert(w.iter().collect());
    }
    set
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Script {
    Hebrew,
    Japanese,
    Korean,
    Cjk,
    Cyrillic,
    Arabic,
}

fn dominant_non_latin_script(s: &str) -> Option<Script> {
    let (mut he, mut ja, mut ko, mut cjk, mut cyrl, mut ar) = (0usize, 0, 0, 0, 0, 0);
    for ch in s.chars() {
        let o = ch as u32;
        if (0x0590..=0x05FF).contains(&o) {
            he += 1;
        } else if (0x3040..=0x30FF).contains(&o) {
            ja += 1;
        } else if (0xAC00..=0xD7AF).contains(&o) {
            ko += 1;
        } else if (0x4E00..=0x9FFF).contains(&o) {
            cjk += 1;
        } else if (0x0400..=0x04FF).contains(&o) {
            cyrl += 1;
        } else if (0x0600..=0x06FF).contains(&o) {
            ar += 1;
        }
    }
    let pairs = [
        (Script::Hebrew, he),
        (Script::Japanese, ja),
        (Script::Korean, ko),
        (Script::Cjk, cjk),
        (Script::Cyrillic, cyrl),
        (Script::Arabic, ar),
    ];
    pairs
        .into_iter()
        .max_by_key(|&(_, count)| count)
        .and_then(|(sc, count)| if count >= 2 { Some(sc) } else { None })
}

fn percent_decode(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let (Some(h), Some(l)) = (hex_val(bytes[i + 1]), hex_val(bytes[i + 2])) {
                out.push((h << 4) | l);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn hex_val(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

fn url_host_and_path(url: &str) -> (String, String, usize) {
    let trimmed = url.trim();
    let after_scheme = trimmed
        .split_once("://")
        .map(|(_, rest)| rest)
        .unwrap_or(trimmed);
    let (host_port, rest) = match after_scheme.find('/') {
        Some(idx) => (&after_scheme[..idx], &after_scheme[idx..]),
        None => (after_scheme, ""),
    };
    let host = host_port
        .split(':')
        .next()
        .unwrap_or("")
        .to_lowercase()
        .trim_start_matches("www.")
        .to_owned();
    let path_only = rest.split('?').next().unwrap_or("").split('#').next().unwrap_or("");
    let depth = path_only.split('/').filter(|seg| !seg.is_empty()).count();
    let pq = percent_decode(rest.split('#').next().unwrap_or(""));
    (host, pq, depth)
}

fn same_domain_flag(page_host: &str, link_host: &str) -> f32 {
    if page_host.is_empty() || link_host.is_empty() {
        return 0.0;
    }
    if page_host == link_host {
        return 1.0;
    }
    if page_host.ends_with(&format!(".{link_host}")) || link_host.ends_with(&format!(".{page_host}")) {
        return 1.0;
    }
    let p_parts: Vec<&str> = page_host.split('.').collect();
    let l_parts: Vec<&str> = link_host.split('.').collect();
    if p_parts.len() >= 2 && l_parts.len() >= 2 && p_parts[p_parts.len() - 2..] == l_parts[l_parts.len() - 2..] {
        return 1.0;
    }
    0.0
}

fn word_recall(target_words: &[String], hay_words: &HashSet<String>, hay_str: &str) -> f32 {
    if target_words.is_empty() {
        return 0.0;
    }
    let hits = target_words
        .iter()
        .filter(|w| hay_words.contains(w.as_str()) || (w.chars().count() >= 3 && hay_str.contains(w.as_str())))
        .count();
    hits as f32 / target_words.len() as f32
}

pub(crate) fn encode_example(
    artist: &str,
    title: &str,
    page_title: &str,
    page_url: &str,
    link_text: &str,
    link_url: &str,
) -> ([i64; MAX_BYTES], [f32; NUM_STRUCT_FEATS]) {
    let clean_title = strip_title_noise(title);
    let clean_artist = artist.trim();

    let (page_host, page_pq, _) = url_host_and_path(page_url);
    let (link_host, link_pq, link_depth) = url_host_and_path(link_url);

    let s1 = format!("{clean_artist} | {clean_title}");
    let s2 = format!("{} | {page_host}{page_pq}", page_title.trim());
    let s3 = format!("{} | {link_host}{link_pq}", link_text.trim());

    let mut byte_ids = [PAD_ID; MAX_BYTES];
    let mut pos = 0usize;
    byte_ids[pos] = CLS_ID;
    pos += 1;
    for &b in s1.as_bytes().iter().take(72) {
        byte_ids[pos] = (b as i64) + 3;
        pos += 1;
    }
    byte_ids[pos] = SEP_ID;
    pos += 1;
    for &b in s2.as_bytes().iter().take(72) {
        byte_ids[pos] = (b as i64) + 3;
        pos += 1;
    }
    byte_ids[pos] = SEP_ID;
    pos += 1;
    for &b in s3.as_bytes().iter().take(108) {
        if pos >= MAX_BYTES {
            break;
        }
        byte_ids[pos] = (b as i64) + 3;
        pos += 1;
    }

    let t_words = normalize_words(&clean_title);
    let a_words = normalize_words(clean_artist);
    let t_compact = t_words.join(" ");
    let t_slug = t_words.join("-");
    let t_nospace = t_words.concat();

    let anchor_norm = strip_diacritics_and_lower(link_text);
    let anchor_words_vec = normalize_words(link_text);
    let anchor_words: HashSet<String> = anchor_words_vec.iter().cloned().collect();
    let anchor_compact = anchor_words_vec.join(" ");

    let url_raw = format!("{link_host} {link_pq}");
    let url_decoded = strip_diacritics_and_lower(&url_raw);
    let url_words: HashSet<String> = normalize_words(&url_decoded).into_iter().collect();
    let url_alnum: String = url_decoded.chars().filter(|c| c.is_alphanumeric()).collect();

    let page_raw = format!("{page_title} {page_host} {page_pq}");
    let page_norm = strip_diacritics_and_lower(&page_raw);
    let page_words: HashSet<String> = normalize_words(&page_norm).into_iter().collect();

    let f0 = word_recall(&t_words, &anchor_words, &anchor_norm);
    let f1 = word_recall(&t_words, &url_words, &url_decoded);

    let t_tri = char_trigrams(&clean_title);
    let a_tri = char_trigrams(link_text);
    let f2 = if t_tri.is_empty() {
        0.0
    } else {
        t_tri.intersection(&a_tri).count() as f32 / t_tri.len() as f32
    };

    let f3 = word_recall(&a_words, &anchor_words, &anchor_norm);
    let f4 = word_recall(&a_words, &url_words, &url_decoded);
    let f5 = word_recall(&a_words, &page_words, &page_norm);

    let f6 = if t_compact.chars().count() >= 2 && anchor_compact.contains(&t_compact) {
        1.0
    } else {
        0.0
    };
    let f7 = if t_slug.chars().count() >= 3
        && (url_decoded.contains(&t_slug) || (!t_nospace.is_empty() && url_alnum.contains(&t_nospace)))
    {
        1.0
    } else {
        0.0
    };
    let f8 = same_domain_flag(&page_host, &link_host);
    let f9 = (link_depth.min(8) as f32) / 8.0;
    let f10 = (link_text.trim().chars().count().min(80) as f32) / 80.0;

    let combined_link_lower = format!("{} {link_host}{}", link_text.to_lowercase(), link_pq.to_lowercase());
    let f11 = if SONG_URL_HINTS.iter().any(|h| combined_link_lower.contains(h)) {
        1.0
    } else {
        0.0
    };
    let f12 = if CONTAINER_HINTS.iter().any(|h| combined_link_lower.contains(h)) {
        1.0
    } else {
        0.0
    };
    let f13 = if NAV_JUNK_HINTS.iter().any(|h| combined_link_lower.contains(h)) {
        1.0
    } else {
        0.0
    };

    let target_lower = format!("{clean_artist} {clean_title}").to_lowercase();
    let f14 = if ALT_VERSION_TERMS
        .iter()
        .any(|t| combined_link_lower.contains(t) && !target_lower.contains(t))
    {
        1.0
    } else {
        0.0
    };

    let t_script = dominant_non_latin_script(&format!("{clean_artist} {clean_title}"));
    let f15 = match t_script {
        None => 0.5,
        Some(sc) => {
            if dominant_non_latin_script(link_text) == Some(sc) {
                1.0
            } else {
                0.0
            }
        }
    };

    (
        byte_ids,
        [f0, f1, f2, f3, f4, f5, f6, f7, f8, f9, f10, f11, f12, f13, f14, f15],
    )
}

struct Args {
    model: PathBuf,
    input: PathBuf,
    output: PathBuf,
    threads: usize,
}

impl Args {
    fn parse(mut args: impl Iterator<Item = OsString>) -> Result<Self> {
        let mut model = None;
        let mut input = None;
        let mut output = None;
        let mut threads = DEFAULT_THREADS;

        while let Some(arg) = args.next() {
            match arg.to_string_lossy().as_ref() {
                "--model" => model = args.next().map(PathBuf::from),
                "--input" => input = args.next().map(PathBuf::from),
                "--output" => output = args.next().map(PathBuf::from),
                "--threads" => {
                    let raw = args.next().context("missing --threads value")?;
                    threads = raw.to_string_lossy().parse().context("invalid --threads")?;
                }
                "--help" | "-h" => {
                    println!(
                        "archivetune-model-runner link-score --model <mini-jev.onnx> --input <links.json> --output <scores.json> [--threads 4]"
                    );
                    std::process::exit(0);
                }
                other => bail!("unknown argument {other}"),
            }
        }
        Ok(Self {
            model: model.context("missing --model")?,
            input: input.context("missing --input")?,
            output: output.context("missing --output")?,
            threads: threads.clamp(1, 16),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::encode_example;

    #[test]
    fn encodes_hebrew_bandcamp_track_with_dash_slug_accurately() {
        let (bytes, feats) = encode_example(
            "קורדרוי",
            "אתה כבר לא המלך יותר",
            "קורדרוי | קורדרוי",
            "https://corduroyband1111.bandcamp.com/album/--2",
            "אתה כבר לא המלך יותר",
            "https://corduroyband1111.bandcamp.com/track/---2",
        );
        assert_eq!(bytes[0], 1); // CLS
        assert_eq!(feats[0], 1.0); // full title word recall in anchor
        assert_eq!(feats[5], 1.0); // artist matched on current page!
        assert_eq!(feats[6], 1.0); // exact title in anchor
        assert_eq!(feats[8], 1.0); // same domain
        assert_eq!(feats[11], 1.0); // /track/ hint
        assert_eq!(feats[13], 0.0); // not nav junk
        assert_eq!(feats[15], 1.0); // Hebrew script match
    }
}
