//! Strict exact-match resolver for finding a Spotify track's studio equivalent on YouTube Music.

use std::collections::HashSet;
use std::time::Duration;

use music::Track;

use crate::models::TrackDto;

const MAX_DURATION_DIFF_MS: i64 = 8_000;
const MIN_TITLE_SCORE: f64 = 0.85;

const VARIANT_MARKERS: &[&str] = &[
    "live",
    "en vivo",
    "remix",
    "acoustic",
    "acustico",
    "unplugged",
    "instrumental",
    "karaoke",
    "cover",
    "tribute",
    "sped up",
    "slowed",
    "reverb",
    "nightcore",
    "8d",
    "piano",
    "demo",
    "mashup",
    "8 bit",
];

const BENIGN_NOISE: &[&str] = &[
    "remastered",
    "remaster",
    "radio edit",
    "single version",
    "album version",
    "official audio",
    "official video",
    "official music video",
    "lyric video",
    "lyrics",
    "audio",
    "hd",
    "4k",
];

/// Extracts the primary artist name before featured/secondary separators.
pub fn primary_artist(artists: &str) -> String {
    let lower = artists.trim();
    for sep in [" feat.", " ft.", " feat ", " ft ", ",", "&", "·", ";", " x "] {
        if let Some(idx) = lower.to_lowercase().find(sep) {
            return lower[..idx].trim().to_owned();
        }
    }
    lower.to_owned()
}

/// Builds a focused YouTube Music search query for `track`.
pub fn build_youtube_search_query(track: &TrackDto) -> String {
    let artist = primary_artist(&track.artists);
    if artist.is_empty() {
        track.title.trim().to_owned()
    } else {
        format!("{} {}", track.title.trim(), artist)
    }
}

/// Finds the best exact studio match for `target` among YouTube Music `candidates`.
///
/// Rejects live/remix/cover/karaoke/sped-up/slowed variants when `target` is not one,
/// enforces `±8s` duration tolerance when both durations are known, and requires artist +
/// high title token similarity (`>= 0.85`).
pub fn find_exact_youtube_match<'a>(target: &TrackDto, candidates: &'a [Track]) -> Option<&'a Track> {
    let target_title_norm = normalize_text(&target.title);
    let target_album_norm = normalize_text(&target.album);
    let target_artist_tokens = significant_tokens(&primary_artist(&target.artists));
    let target_clean_tokens = clean_title_tokens(&target_title_norm);
    if target_clean_tokens.is_empty() {
        return None;
    }

    let target_ms = i64::try_from(target.duration_ms).ok().filter(|&ms| ms > 0);

    let mut best: Option<(&'a Track, f64)> = None;
    for candidate in candidates {
        if candidate.id.is_none() {
            continue;
        }
        let cand_title_norm = normalize_text(&candidate.name);
        if has_variant_mismatch(&target_title_norm, &target_album_norm, &cand_title_norm) {
            continue;
        }

        if let Some(t_ms) = target_ms
            && candidate.duration > Duration::ZERO
        {
            let c_ms = i64::try_from(candidate.duration.as_millis()).unwrap_or(i64::MAX);
            if (t_ms - c_ms).abs() > MAX_DURATION_DIFF_MS {
                continue;
            }
        }

        let cand_artist_norm = normalize_text(&candidate.artists);

        if !target_artist_tokens.is_empty()
            && !target_artist_tokens
                .iter()
                .any(|tok| cand_artist_norm.contains(tok) || cand_title_norm.contains(tok))
        {
            continue;
        }

        let cand_clean_tokens = clean_title_tokens(&cand_title_norm);
        let score = title_similarity(&target_clean_tokens, &cand_clean_tokens);
        if score < MIN_TITLE_SCORE {
            continue;
        }

        let duration_bonus = match target_ms {
            Some(t_ms) if candidate.duration > Duration::ZERO => {
                let c_ms = i64::try_from(candidate.duration.as_millis()).unwrap_or(i64::MAX);
                let diff = (t_ms - c_ms).abs() as f64;
                1.0 - (diff / MAX_DURATION_DIFF_MS as f64).min(1.0)
            }
            _ => 0.5,
        };
        let total_score = score * 0.8 + duration_bonus * 0.2;

        if best.is_none_or(|(_, best_score)| total_score > best_score) {
            best = Some((candidate, total_score));
        }
    }

    best.map(|(track, _)| track)
}

fn has_variant_mismatch(target_title: &str, target_album: &str, cand_title: &str) -> bool {
    for marker in VARIANT_MARKERS {
        let in_target =
            contains_phrase(target_title, marker) || contains_phrase(target_album, marker);
        let in_cand = contains_phrase(cand_title, marker);
        if in_cand && !in_target {
            return true;
        }
        if in_target && !in_cand && matches!(*marker, "live" | "remix" | "acoustic" | "instrumental" | "karaoke" | "cover") {
            return true;
        }
    }
    false
}

fn contains_phrase(haystack: &str, phrase: &str) -> bool {
    if phrase.contains(' ') {
        haystack.contains(phrase)
    } else {
        haystack.split_whitespace().any(|w| w == phrase)
    }
}

fn normalize_text(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let mut last_space = true;
    for ch in input.chars() {
        let mapped = match ch.to_lowercase().next().unwrap_or(ch) {
            'á' | 'à' | 'ä' | 'â' | 'ã' => 'a',
            'é' | 'è' | 'ë' | 'ê' => 'e',
            'í' | 'ì' | 'ï' | 'î' => 'i',
            'ó' | 'ò' | 'ö' | 'ô' | 'õ' => 'o',
            'ú' | 'ù' | 'ü' | 'û' => 'u',
            'ñ' => 'n',
            'ç' => 'c',
            c if c.is_ascii_alphanumeric() => c,
            _ => ' ',
        };
        if mapped == ' ' {
            if !last_space {
                out.push(' ');
                last_space = true;
            }
        } else {
            out.push(mapped);
            last_space = false;
        }
    }
    out.trim().to_owned()
}

fn clean_title_tokens(norm: &str) -> Vec<String> {
    let mut cleaned = norm.to_owned();
    for noise in BENIGN_NOISE {
        cleaned = cleaned.replace(noise, " ");
    }
    cleaned
        .split_whitespace()
        .filter(|tok| {
            !(tok.len() == 4
                && tok.chars().all(|c| c.is_ascii_digit())
                && (tok.starts_with("19") || tok.starts_with("20")))
        })
        .map(str::to_owned)
        .collect()
}

fn significant_tokens(input: &str) -> Vec<String> {
    normalize_text(input)
        .split_whitespace()
        .filter(|tok| tok.len() >= 2 && !matches!(*tok, "the" | "los" | "las" | "el" | "la"))
        .map(str::to_owned)
        .collect()
}

fn title_similarity(a: &[String], b: &[String]) -> f64 {
    if a.is_empty() || b.is_empty() {
        return 0.0;
    }
    if a == b {
        return 1.0;
    }
    let set_a: HashSet<&str> = a.iter().map(String::as_str).collect();
    let set_b: HashSet<&str> = b.iter().map(String::as_str).collect();
    let inter = set_a.intersection(&set_b).count() as f64;
    let denom = set_a.len().max(set_b.len()) as f64;
    inter / denom
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::models::SourceKind;
    use music::TrackId;

    fn spotify_dto(title: &str, artists: &str, duration_ms: u64) -> TrackDto {
        TrackDto {
            id: "spotify:track:123".to_owned(),
            source: SourceKind::Spotify,
            title: title.to_owned(),
            artists: artists.to_owned(),
            artist_ids: Vec::new(),
            album: "Album".to_owned(),
            album_id: None,
            cover_url: None,
            duration_ms,
            explicit: false,
            playable: true,
            track_number: 1,
        }
    }

    fn yt_track(id: &str, title: &str, artist: &str, duration_secs: u64) -> Track {
        let mut t = Track {
            id: Some(TrackId::from(id)),
            name: title.into(),
            artists: artist.into(),
            duration: Duration::from_secs(duration_secs),
            ..Track::default()
        };
        t.meta.edit(|m| m.source = Some(SourceKind::YouTube.to_track_source()));
        t
    }

    #[test]
    fn matches_exact_studio_with_remaster_and_accents() {
        let target = spotify_dto("Canción Animal (Remastered 2011)", "Soda Stereo", 245_000);
        let candidates = vec![
            yt_track("live1", "Canción Animal (En Vivo)", "Soda Stereo", 246),
            yt_track("ok1", "Cancion Animal", "Soda Stereo", 244),
        ];
        let matched = find_exact_youtube_match(&target, &candidates).expect("should match");
        assert_eq!(matched.id.as_ref().unwrap().provider(), Some("ok1"));
    }

    #[test]
    fn rejects_live_remix_karaoke_and_cover() {
        let target = spotify_dto("Blinding Lights", "The Weeknd", 200_000);
        let candidates = vec![
            yt_track("1", "Blinding Lights (Live)", "The Weeknd", 201),
            yt_track("2", "Blinding Lights (Remix)", "The Weeknd", 200),
            yt_track("3", "Blinding Lights (Slowed + Reverb)", "The Weeknd", 200),
            yt_track("4", "Blinding Lights (Karaoke)", "The Weeknd", 200),
            yt_track("5", "Blinding Lights (Cover)", "The Weeknd", 200),
        ];
        assert!(find_exact_youtube_match(&target, &candidates).is_none());
    }

    #[test]
    fn rejects_duration_mismatch_over_8_seconds() {
        let target = spotify_dto("Creep", "Radiohead", 238_000);
        let candidates = vec![yt_track("1", "Creep", "Radiohead", 252)];
        assert!(find_exact_youtube_match(&target, &candidates).is_none());
    }

    #[test]
    fn rejects_different_artist() {
        let target = spotify_dto("Hello", "Adele", 295_000);
        let candidates = vec![yt_track("1", "Hello", "Lionel Richie", 295)];
        assert!(find_exact_youtube_match(&target, &candidates).is_none());
    }
}
