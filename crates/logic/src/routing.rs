//! Multi-source playback routing and search result stamping shared between desktop and Android.

use music::{Found, Track, TrackSource};

use crate::hub::stamp_tracks;

/// Resolves which source a track plays from: its stamped `meta.source` if present, otherwise
/// `TrackSource::Local` for local files or stations, or `active_source` for legacy provider tracks.
pub fn source_of(track: &Track, active_source: Option<&TrackSource>) -> TrackSource {
    if let Some(source) = &track.meta.source {
        return source.clone();
    }
    match track.id.as_ref() {
        Some(id) if id.plays_locally() => TrackSource::Local,
        _ => active_source
            .cloned()
            .unwrap_or_else(|| TrackSource::provider("")),
    }
}

/// Whether the next track can gaplessly segue inside the currently playing engine.
///
/// A gapless join is only possible when both tracks route through the exact same source engine.
pub fn can_segue(current: Option<&TrackSource>, next: &TrackSource) -> bool {
    current == Some(next)
}

/// Stamps `source` onto every song returned inside a [`Found`] search response.
pub fn stamp_found(mut found: Found, source: &TrackSource) -> Found {
    if let Ok(tracks) = &mut found.tracks {
        stamp_tracks(tracks, source);
    }
    found
}

#[cfg(test)]
mod tests {
    use music::{Found, Track, TrackId, TrackSource};

    use super::{can_segue, source_of, stamp_found};

    #[test]
    fn resolves_explicit_and_fallback_sources() {
        let active = TrackSource::provider("spotify");
        let yt = TrackSource::provider("youtube");

        let mut stamped = Track {
            id: Some(TrackId::Provider("yt-1".to_owned())),
            ..Track::default()
        };
        stamped.meta.edit(|meta| meta.source = Some(yt.clone()));
        assert_eq!(source_of(&stamped, Some(&active)), yt);

        let local = Track {
            id: Some(TrackId::from("local:/music/song.flac")),
            ..Track::default()
        };
        assert_eq!(source_of(&local, Some(&active)), TrackSource::Local);

        let legacy_provider = Track {
            id: Some(TrackId::Provider("sp-1".to_owned())),
            ..Track::default()
        };
        assert_eq!(source_of(&legacy_provider, Some(&active)), active);
    }

    #[test]
    fn segue_requires_matching_source() {
        let sp = TrackSource::provider("spotify");
        let yt = TrackSource::provider("youtube");
        assert!(can_segue(Some(&sp), &sp));
        assert!(!can_segue(Some(&sp), &yt));
        assert!(!can_segue(None, &sp));
    }

    #[test]
    fn stamp_found_stamps_song_hits() {
        let yt = TrackSource::provider("youtube");
        let found = Found {
            tracks: Ok(vec![Track {
                id: Some(TrackId::Provider("abc".to_owned())),
                ..Track::default()
            }]),
            albums: Ok(Vec::new()),
            playlists: Ok(Vec::new()),
            artists: Ok(Vec::new()),
        };
        let stamped = stamp_found(found, &yt);
        assert_eq!(stamped.tracks.unwrap()[0].meta.source.as_ref(), Some(&yt));
    }
}
