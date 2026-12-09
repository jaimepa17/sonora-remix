//! Which place a track's audio comes from, once more than one place can be connected.

use std::fmt;
use std::sync::Arc;

use serde::{Deserialize, Serialize};

/// The place a track plays from: a connected account, named by the slug it signs in under, or
/// the music folder.
///
/// A provider listing does not fill this in itself. The app stamps it where it takes the listing,
/// because only the app knows which account it asked, and a track read from storage before the
/// field existed leaves it `None`, which means the active account or the music folder as before.
#[derive(Clone, Debug, PartialEq, Eq, Hash, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum TrackSource {
    Local,
    Provider(Arc<str>),
}

impl TrackSource {
    /// The source of a track an account handed out, under the slug that account signs in by.
    pub fn provider(slug: impl AsRef<str>) -> Self {
        Self::Provider(Arc::from(slug.as_ref()))
    }

    pub fn is_local(&self) -> bool {
        matches!(self, Self::Local)
    }

    /// The account's slug, or `None` for the music folder.
    pub fn provider_slug(&self) -> Option<&str> {
        match self {
            Self::Local => None,
            Self::Provider(slug) => Some(slug),
        }
    }

    /// The text a stored reference keeps its source by: `local` for the music folder, the
    /// account's slug otherwise. It is read back by [`TrackSource::read`].
    pub fn text(&self) -> &str {
        match self {
            Self::Local => "local",
            Self::Provider(slug) => slug,
        }
    }

    /// Reads back the text [`TrackSource::text`] wrote.
    pub fn read(text: &str) -> Self {
        match text {
            "local" => Self::Local,
            slug => Self::provider(slug),
        }
    }
}

impl fmt::Display for TrackSource {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.text())
    }
}
