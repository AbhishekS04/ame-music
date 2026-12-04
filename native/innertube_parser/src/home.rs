use serde::de::{self, DeserializeSeed, IgnoredAny, MapAccess, SeqAccess, Visitor};
use serde::{Deserialize, Deserializer};
use std::borrow::Cow;
use std::collections::{HashMap, HashSet};
use std::fmt;

const NULL_STR_SENTINEL: u32 = u32::MAX;
const FLAG_IS_VIDEO: u8 = 1 << 0;
const FLAG_IS_EXPLICIT: u8 = 1 << 1;
const FLAG_IS_PRIVATE_UPLOAD: u8 = 1 << 2;

// ============================================================================
// Public Domain & Wire Models
// ============================================================================

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum ShelfLayout {
    Cards = 0,
    List = 1,
    Video = 2,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ShelfItem {
    pub title: String,
    pub subtitle: String,
    pub thumbnail_url: Option<String>,
    pub video_id: Option<String>,
    pub browse_id: Option<String>,
    pub is_video: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HomeShelf {
    pub title: String,
    pub items: Vec<ShelfItem>,
    pub subtitle: String,
    pub more_browse_id: Option<String>,
    pub more_params: Option<String>,
    pub layout: ShelfLayout,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HomeFeed {
    pub shelves: Vec<HomeShelf>,
    pub continuation: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ArtistRef {
    pub name: String,
    pub browse_id: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SongRecord {
    pub video_id: String,
    pub title: String,
    pub artist: String,
    pub thumbnail_url: Option<String>,
    pub duration_text: Option<String>,
    pub artist_id: Option<String>,
    pub artists: Vec<ArtistRef>,
    pub album_id: Option<String>,
    pub album_name: Option<String>,
    pub set_video_id: Option<String>,
    pub is_video: bool,
    pub is_explicit: bool,
    pub feedback_token: Option<String>,
    pub is_private_upload: bool,
    pub raw_artist_segment: String,
}

// ============================================================================
// Public Parsers & Wire Encoders
// ============================================================================

pub fn parse_home(raw: &[u8]) -> Result<HomeFeed, serde_json::Error> {
    let mut state = HomeParseState::default();
    let mut de = serde_json::Deserializer::from_slice(raw);
    HomeRootSeed { state: &mut state }.deserialize(&mut de)?;
    Ok(HomeFeed {
        shelves: state.shelves,
        continuation: state.cont.resolve(),
    })
}

pub fn parse_home_continuation(raw: &[u8]) -> Result<HomeFeed, serde_json::Error> {
    let mut state = HomeParseState::default();
    let mut de = serde_json::Deserializer::from_slice(raw);
    HomeContinuationSeed { state: &mut state }.deserialize(&mut de)?;
    Ok(HomeFeed {
        shelves: state.shelves,
        continuation: state.cont.resolve(),
    })
}

pub fn collect_songs_deep(
    raw: &[u8],
    show: Option<&str>,
) -> Result<Vec<SongRecord>, serde_json::Error> {
    let mut state = SongsDeepState {
        show,
        ..Default::default()
    };
    let mut de = serde_json::Deserializer::from_slice(raw);
    SongsDeepSeed { state: &mut state }.deserialize(&mut de)?;

    let page_credit = state
        .responsive_header
        .as_ref()
        .or(state.detail_header.as_ref())
        .map(extract_page_credit)
        .unwrap_or_default();

    let mut ordered: Vec<SongRecord> = Vec::with_capacity(state.rows.len());
    let mut index_by_id: HashMap<String, usize> = HashMap::with_capacity(state.rows.len());

    for row in state.rows {
        let song = match row {
            CollectedRow::Responsive(pending) => finalize_responsive_song(pending, &page_credit),
            CollectedRow::MultiRow(s) => s,
        };
        if let Some(&idx) = index_by_id.get(&song.video_id) {
            ordered[idx] = song;
        } else {
            let idx = ordered.len();
            index_by_id.insert(song.video_id.clone(), idx);
            ordered.push(song);
        }
    }

    Ok(ordered)
}

pub fn extract_visitor_data(raw: &[u8]) -> Option<String> {
    #[derive(Default, Deserialize)]
    #[serde(default)]
    struct ResponseContext<'a> {
        #[serde(borrow, rename = "visitorData")]
        visitor_data: OptStr<'a>,
    }

    #[derive(Default, Deserialize)]
    #[serde(default)]
    struct RootContextOnly<'a> {
        #[serde(borrow, rename = "responseContext")]
        response_context: ResponseContext<'a>,
    }

    serde_json::from_slice::<RootContextOnly<'_>>(raw)
        .ok()
        .and_then(|r| r.response_context.visitor_data.into_string())
        .filter(|s| !s.is_empty())
}

fn push_u32(buf: &mut Vec<u8>, v: u32) {
    buf.extend_from_slice(&v.to_le_bytes());
}

fn push_str(buf: &mut Vec<u8>, s: &str) {
    push_u32(buf, s.len() as u32);
    buf.extend_from_slice(s.as_bytes());
}

fn push_opt_str(buf: &mut Vec<u8>, s: Option<&str>) {
    match s {
        Some(val) => push_str(buf, val),
        None => push_u32(buf, NULL_STR_SENTINEL),
    }
}

pub fn encode_home_feed(feed: &HomeFeed) -> Vec<u8> {
    let approx_items: usize = feed.shelves.iter().map(|s| s.items.len()).sum();
    let mut buf = Vec::with_capacity(64 + feed.shelves.len() * 64 + approx_items * 96);

    push_opt_str(&mut buf, feed.continuation.as_deref());
    push_u32(&mut buf, feed.shelves.len() as u32);

    for shelf in &feed.shelves {
        push_str(&mut buf, &shelf.title);
        push_str(&mut buf, &shelf.subtitle);
        push_opt_str(&mut buf, shelf.more_browse_id.as_deref());
        push_opt_str(&mut buf, shelf.more_params.as_deref());
        buf.push(shelf.layout as u8);
        push_u32(&mut buf, shelf.items.len() as u32);

        for item in &shelf.items {
            push_str(&mut buf, &item.title);
            push_str(&mut buf, &item.subtitle);
            push_opt_str(&mut buf, item.thumbnail_url.as_deref());
            push_opt_str(&mut buf, item.video_id.as_deref());
            push_opt_str(&mut buf, item.browse_id.as_deref());
            buf.push(u8::from(item.is_video));
        }
    }

    buf
}

pub fn encode_songs(songs: &[SongRecord]) -> Vec<u8> {
    let mut buf = Vec::with_capacity(16 + songs.len() * 192);
    push_u32(&mut buf, songs.len() as u32);

    for song in songs {
        push_str(&mut buf, &song.video_id);
        push_str(&mut buf, &song.title);
        push_str(&mut buf, &song.artist);
        push_opt_str(&mut buf, song.thumbnail_url.as_deref());
        push_opt_str(&mut buf, song.duration_text.as_deref());
        push_opt_str(&mut buf, song.artist_id.as_deref());
        push_opt_str(&mut buf, song.album_id.as_deref());
        push_opt_str(&mut buf, song.album_name.as_deref());
        push_opt_str(&mut buf, song.set_video_id.as_deref());
        push_opt_str(&mut buf, song.feedback_token.as_deref());
        push_str(&mut buf, &song.raw_artist_segment);

        let mut flags = 0u8;
        if song.is_video {
            flags |= FLAG_IS_VIDEO;
        }
        if song.is_explicit {
            flags |= FLAG_IS_EXPLICIT;
        }
        if song.is_private_upload {
            flags |= FLAG_IS_PRIVATE_UPLOAD;
        }
        buf.push(flags);

        push_u32(&mut buf, song.artists.len() as u32);
        for artist in &song.artists {
            push_str(&mut buf, &artist.name);
            push_opt_str(&mut buf, artist.browse_id.as_deref());
        }
    }

    buf
}

// ============================================================================
// Pure Rust Helpers (Regex-Free Parity with InnertubeParser.kt / Models.kt)
// ============================================================================

fn shelf_layout_for(title: &str, items: &[ShelfItem], from_list: bool) -> ShelfLayout {
    let Some(first) = items.first() else {
        return ShelfLayout::Cards;
    };
    if from_list && first.video_id.is_some() {
        return ShelfLayout::List;
    }
    if title.trim().eq_ignore_ascii_case("Listen again") {
        return ShelfLayout::List;
    }
    if items.iter().filter(|i| i.is_video).count() * 2 > items.len() {
        return ShelfLayout::Video;
    }
    ShelfLayout::Cards
}

fn is_word_byte(b: u8) -> bool {
    b.is_ascii_alphanumeric() || b == b'_'
}

fn contains_video_word(s: &str) -> bool {
    let bytes = s.as_bytes();
    let len = bytes.len();
    let mut i = 0;
    while i + 5 <= len {
        if bytes[i..i + 5].eq_ignore_ascii_case(b"video") {
            let start_ok = i == 0 || !is_word_byte(bytes[i - 1]);
            let mut end = i + 5;
            if end < len && (bytes[end] == b's' || bytes[end] == b'S') {
                end += 1;
            }
            let end_ok = end == len || !is_word_byte(bytes[end]);
            if start_ok && end_ok {
                return true;
            }
        }
        i += 1;
    }
    false
}

fn is_duration(s: &str) -> bool {
    let trimmed = s.trim();
    let Some((mins, secs)) = trimmed.split_once(':') else {
        return false;
    };
    !mins.is_empty()
        && mins.bytes().all(|b| b.is_ascii_digit())
        && secs.len() == 2
        && secs.bytes().all(|b| b.is_ascii_digit())
}

fn is_year(s: &str) -> bool {
    let t = s.trim();
    t.len() == 4 && t.bytes().all(|b| b.is_ascii_digit())
}

fn is_type_word(s: &str) -> bool {
    let t = s.trim();
    t.eq_ignore_ascii_case("song")
        || t.eq_ignore_ascii_case("video")
        || t.eq_ignore_ascii_case("album")
        || t.eq_ignore_ascii_case("single")
        || t.eq_ignore_ascii_case("ep")
        || t.eq_ignore_ascii_case("artist")
        || t.eq_ignore_ascii_case("playlist")
        || t.eq_ignore_ascii_case("podcast")
        || t.eq_ignore_ascii_case("episode")
}

fn is_release_word(s: &str) -> bool {
    let t = s.trim();
    t.eq_ignore_ascii_case("album")
        || t.eq_ignore_ascii_case("single")
        || t.eq_ignore_ascii_case("ep")
}

fn is_tally(s: &str) -> bool {
    let bytes = s.trim().as_bytes();
    let len = bytes.len();
    let mut i = 0;
    while i < len {
        if bytes[i].is_ascii_digit() || bytes[i] == b'.' || bytes[i] == b',' {
            let mut j = i + 1;
            while j < len
                && (bytes[j].is_ascii_digit() || bytes[j] == b'.' || bytes[j] == b',')
            {
                j += 1;
            }
            if bytes[i..j].iter().any(u8::is_ascii_digit) {
                if j < len && matches!(bytes[j], b'K' | b'M' | b'B' | b'k' | b'm' | b'b') {
                    j += 1;
                }
                let ws_start = j;
                while j < len && bytes[j].is_ascii_whitespace() {
                    j += 1;
                }
                if j > ws_start {
                    let word_start = j;
                    while j < len && is_word_byte(bytes[j]) {
                        j += 1;
                    }
                    let word = &s.trim()[word_start..j];
                    if [
                        "plays",
                        "views",
                        "likes",
                        "songs",
                        "tracks",
                        "subscribers",
                        "hour",
                        "hours",
                        "minute",
                        "minutes",
                        "second",
                        "seconds",
                    ]
                    .iter()
                    .any(|kw| word.eq_ignore_ascii_case(kw))
                    {
                        return true;
                    }
                }
            }
        }
        i += 1;
    }
    false
}

fn episode_runtime(text: &str) -> Option<String> {
    let mut hours = 0u64;
    let mut mins = 0u64;
    let mut secs = 0u64;
    let mut matched = false;

    let bytes = text.as_bytes();
    let len = bytes.len();
    let mut i = 0;
    while i < len {
        if bytes[i].is_ascii_digit() {
            let num_start = i;
            while i < len && bytes[i].is_ascii_digit() {
                i += 1;
            }
            if let Ok(val) = text[num_start..i].parse::<u64>() {
                let mut k = i;
                while k < len && bytes[k].is_ascii_whitespace() {
                    k += 1;
                }
                let unit_start = k;
                while k < len && bytes[k].is_ascii_alphabetic() {
                    k += 1;
                }
                let unit = &text[unit_start..k];
                if unit.eq_ignore_ascii_case("hour")
                    || unit.eq_ignore_ascii_case("hours")
                    || unit.eq_ignore_ascii_case("hr")
                {
                    hours = val;
                    matched = true;
                    i = k;
                    continue;
                } else if unit.eq_ignore_ascii_case("min") {
                    mins = val;
                    matched = true;
                    i = k;
                    continue;
                } else if unit.eq_ignore_ascii_case("sec") {
                    secs = val;
                    matched = true;
                    i = k;
                    continue;
                }
            }
        }
        i += 1;
    }

    if !matched {
        return None;
    }

    if hours > 0 {
        Some(format!("{hours}:{mins:02}:{secs:02}"))
    } else {
        Some(format!("{mins}:{secs:02}"))
    }
}

// ============================================================================
// Zero-Allocation / Borrowed Serde Key & Scalar Wrappers
// ============================================================================

struct BorrowedStr<'de>(Cow<'de, str>);

impl<'de> Deserialize<'de> for BorrowedStr<'de> {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        struct V;
        impl<'de> Visitor<'de> for V {
            type Value = BorrowedStr<'de>;
            fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
                f.write_str("a map key string")
            }
            fn visit_borrowed_str<E: de::Error>(self, v: &'de str) -> Result<Self::Value, E> {
                Ok(BorrowedStr(Cow::Borrowed(v)))
            }
            fn visit_str<E: de::Error>(self, v: &str) -> Result<Self::Value, E> {
                Ok(BorrowedStr(Cow::Owned(v.to_owned())))
            }
            fn visit_string<E: de::Error>(self, v: String) -> Result<Self::Value, E> {
                Ok(BorrowedStr(Cow::Owned(v)))
            }
        }
        deserializer.deserialize_str(V)
    }
}

#[derive(Default)]
struct OptStr<'de>(Option<Cow<'de, str>>);

impl<'de> OptStr<'de> {
    fn as_deref(&self) -> Option<&str> {
        self.0.as_deref()
    }

    fn into_string(self) -> Option<String> {
        self.0.map(Cow::into_owned)
    }
}

impl<'de: 'a, 'a> Deserialize<'de> for OptStr<'a> {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        struct V<'a>(std::marker::PhantomData<&'a ()>);
        impl<'de: 'a, 'a> Visitor<'de> for V<'a> {
            type Value = OptStr<'a>;

            fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
                f.write_str("an optional string")
            }

            fn visit_borrowed_str<E: de::Error>(self, v: &'de str) -> Result<Self::Value, E> {
                Ok(OptStr(Some(Cow::Borrowed(v))))
            }

            fn visit_str<E: de::Error>(self, v: &str) -> Result<Self::Value, E> {
                Ok(OptStr(Some(Cow::Owned(v.to_owned()))))
            }

            fn visit_string<E: de::Error>(self, v: String) -> Result<Self::Value, E> {
                Ok(OptStr(Some(Cow::Owned(v))))
            }

            fn visit_unit<E: de::Error>(self) -> Result<Self::Value, E> {
                Ok(OptStr(None))
            }

            fn visit_none<E: de::Error>(self) -> Result<Self::Value, E> {
                Ok(OptStr(None))
            }

            fn visit_bool<E: de::Error>(self, _v: bool) -> Result<Self::Value, E> {
                Ok(OptStr(None))
            }

            fn visit_i64<E: de::Error>(self, _v: i64) -> Result<Self::Value, E> {
                Ok(OptStr(None))
            }

            fn visit_u64<E: de::Error>(self, _v: u64) -> Result<Self::Value, E> {
                Ok(OptStr(None))
            }

            fn visit_f64<E: de::Error>(self, _v: f64) -> Result<Self::Value, E> {
                Ok(OptStr(None))
            }

            fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<Self::Value, A::Error> {
                while seq.next_element::<IgnoredAny>()?.is_some() {}
                Ok(OptStr(None))
            }

            fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<Self::Value, A::Error> {
                while map.next_entry::<IgnoredAny, IgnoredAny>()?.is_some() {}
                Ok(OptStr(None))
            }
        }
        deserializer.deserialize_any(V(std::marker::PhantomData))
    }
}

/// Accepts JSON integers, floats, or numeric strings (matching Kotlin `JsonPrimitive.contentOrNull?.toDoubleOrNull()`).
#[derive(Default, Clone, Copy)]
struct OptF64(Option<f64>);

impl<'de> Deserialize<'de> for OptF64 {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        struct V;
        impl<'de> Visitor<'de> for V {
            type Value = OptF64;

            fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
                f.write_str("a number or numeric string")
            }

            fn visit_f64<E: de::Error>(self, v: f64) -> Result<Self::Value, E> {
                Ok(OptF64(Some(v)))
            }

            fn visit_i64<E: de::Error>(self, v: i64) -> Result<Self::Value, E> {
                Ok(OptF64(Some(v as f64)))
            }

            fn visit_u64<E: de::Error>(self, v: u64) -> Result<Self::Value, E> {
                Ok(OptF64(Some(v as f64)))
            }

            fn visit_str<E: de::Error>(self, v: &str) -> Result<Self::Value, E> {
                Ok(OptF64(v.parse::<f64>().ok()))
            }

            fn visit_unit<E: de::Error>(self) -> Result<Self::Value, E> {
                Ok(OptF64(None))
            }

            fn visit_none<E: de::Error>(self) -> Result<Self::Value, E> {
                Ok(OptF64(None))
            }

            fn visit_bool<E: de::Error>(self, _v: bool) -> Result<Self::Value, E> {
                Ok(OptF64(None))
            }

            fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<Self::Value, A::Error> {
                while seq.next_element::<IgnoredAny>()?.is_some() {}
                Ok(OptF64(None))
            }

            fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<Self::Value, A::Error> {
                while map.next_entry::<IgnoredAny, IgnoredAny>()?.is_some() {}
                Ok(OptF64(None))
            }
        }
        deserializer.deserialize_any(V)
    }
}

// ============================================================================
// Typed Borrowed Innertube Sub-Structs (Zero DOM)
// ============================================================================

#[derive(Default, Deserialize)]
#[serde(default)]
struct Thumbnail<'a> {
    #[serde(borrow)]
    url: OptStr<'a>,
    width: OptF64,
    height: OptF64,
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct ThumbnailList<'a> {
    #[serde(borrow)]
    thumbnails: Vec<Thumbnail<'a>>,
}

impl<'a> ThumbnailList<'a> {
    fn best(&self) -> Option<String> {
        self.thumbnails
            .last()
            .and_then(|t| t.url.as_deref().map(str::to_owned))
    }

    fn is_not_square(&self) -> bool {
        let Some(last) = self.thumbnails.last() else {
            return false;
        };
        let (Some(w), Some(h)) = (last.width.0, last.height.0) else {
            return false;
        };
        if w <= 0.0 || h <= 0.0 {
            return false;
        }
        let ratio = w / h;
        !(0.85..=1.15).contains(&ratio)
    }
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct MusicThumbnailRenderer<'a> {
    #[serde(borrow)]
    thumbnail: ThumbnailList<'a>,
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct ThumbnailContainer<'a> {
    #[serde(borrow, rename = "musicThumbnailRenderer")]
    music_thumbnail_renderer: MusicThumbnailRenderer<'a>,
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct BrowseEndpointMusicConfig<'a> {
    #[serde(borrow, rename = "pageType")]
    page_type: OptStr<'a>,
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct BrowseEndpointSupportedConfigs<'a> {
    #[serde(borrow, rename = "browseEndpointContextMusicConfig")]
    music_config: BrowseEndpointMusicConfig<'a>,
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct BrowseEndpoint<'a> {
    #[serde(borrow, rename = "browseId")]
    browse_id: OptStr<'a>,
    #[serde(borrow, rename = "browseEndpointContextSupportedConfigs")]
    configs: BrowseEndpointSupportedConfigs<'a>,
}

impl<'a> BrowseEndpoint<'a> {
    fn page_type(&self) -> &str {
        self.configs.music_config.page_type.as_deref().unwrap_or("")
    }
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct WatchEndpoint<'a> {
    #[serde(borrow, rename = "videoId")]
    video_id: OptStr<'a>,
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct NavigationEndpoint<'a> {
    #[serde(borrow, rename = "browseEndpoint")]
    browse_endpoint: BrowseEndpoint<'a>,
    #[serde(borrow, rename = "watchEndpoint")]
    watch_endpoint: WatchEndpoint<'a>,
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct TextRun<'a> {
    #[serde(borrow)]
    text: OptStr<'a>,
    #[serde(borrow, rename = "navigationEndpoint")]
    navigation_endpoint: NavigationEndpoint<'a>,
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct RunsContainer<'a> {
    #[serde(borrow)]
    runs: Vec<TextRun<'a>>,
}

impl<'a> RunsContainer<'a> {
    fn join_text(&self) -> String {
        let cap: usize = self
            .runs
            .iter()
            .filter_map(|r| r.text.as_deref().map(str::len))
            .sum();
        let mut out = String::with_capacity(cap);
        for run in &self.runs {
            if let Some(t) = run.text.as_deref() {
                out.push_str(t);
            }
        }
        out
    }
}

/// Owned run representation used when collecting flex columns / page headers across a streaming pass.
#[derive(Default)]
struct OwnedRun {
    text: String,
    browse_id: Option<String>,
    page_type: String,
}

impl OwnedRun {
    fn from_borrowed(r: TextRun<'_>) -> Self {
        let page_type = r.navigation_endpoint.browse_endpoint.page_type().to_owned();
        Self {
            text: r.text.into_string().unwrap_or_default(),
            browse_id: r.navigation_endpoint.browse_endpoint.browse_id.into_string(),
            page_type,
        }
    }
}

fn join_owned_runs(runs: &[OwnedRun]) -> String {
    let cap: usize = runs.iter().map(|r| r.text.len()).sum();
    let mut out = String::with_capacity(cap);
    for r in runs {
        out.push_str(&r.text);
    }
    out
}

#[derive(Default, Clone)]
struct Credits {
    artist_id: Option<String>,
    artist_name: Option<String>,
    artists: Vec<ArtistRef>,
    album_id: Option<String>,
    album_name: Option<String>,
}

fn credits_of<'a>(runs: impl Iterator<Item = &'a OwnedRun>) -> Credits {
    let mut credits = Credits::default();
    for run in runs {
        let Some(id) = run.browse_id.as_deref() else {
            continue;
        };
        let is_artist = run.page_type.contains("ARTIST");
        let is_album = run.page_type.contains("ALBUM");
        if !is_artist && !is_album {
            continue;
        }
        if is_artist {
            if !run.text.trim().is_empty() {
                credits.artists.push(ArtistRef {
                    name: run.text.clone(),
                    browse_id: Some(id.to_owned()),
                });
            }
            if credits.artist_id.is_none() {
                credits.artist_id = Some(id.to_owned());
                credits.artist_name = Some(run.text.clone());
            }
        } else if credits.album_id.is_none() {
            credits.album_id = Some(id.to_owned());
            credits.album_name = Some(run.text.clone());
        }
    }
    credits
}

fn artist_names_from_runs(runs: &[OwnedRun]) -> Option<String> {
    let mut groups: Vec<Vec<&OwnedRun>> = vec![Vec::new()];
    for run in runs {
        if run.text.trim() == "•" {
            groups.push(Vec::new());
        } else if let Some(last) = groups.last_mut() {
            last.push(run);
        }
    }
    let artist_group = groups
        .into_iter()
        .find(|group| group.iter().any(|r| r.page_type.contains("ARTIST")))?;

    let mut seen: HashSet<&str> = HashSet::new();
    let mut names: Vec<&str> = Vec::new();
    for (idx, run) in artist_group.into_iter().enumerate() {
        if idx % 2 != 0 {
            continue;
        }
        let trimmed = run.text.trim();
        if !trimmed.is_empty() && seen.insert(trimmed) {
            names.push(trimmed);
        }
    }
    if names.is_empty() {
        None
    } else {
        let joined = names.join(", ");
        if joined.trim().is_empty() {
            None
        } else {
            Some(joined)
        }
    }
}

fn show_name_from_runs(runs: &[OwnedRun]) -> Option<String> {
    runs.iter()
        .find(|r| r.page_type.contains("PODCAST_SHOW"))
        .map(|r| r.text.trim())
        .filter(|s| !s.is_empty())
        .map(str::to_owned)
}

// ============================================================================
// Continuation Token State & Zero-DOM Scanner
// ============================================================================

#[derive(Default)]
struct ContinuationState {
    seen_item_renderer: bool,
    item_token: Option<String>,
    next_continuation: Option<String>,
}

impl ContinuationState {
    fn resolve(self) -> Option<String> {
        self.item_token.or(self.next_continuation)
    }

    fn record_item_renderer(&mut self, renderer: &ContinuationItemRenderer<'_>) {
        if self.seen_item_renderer {
            return;
        }
        self.seen_item_renderer = true;
        let ep = &renderer.continuation_endpoint;
        let token = ep
            .continuation_command
            .as_ref()
            .and_then(|c| c.token.as_deref())
            .or_else(|| {
                ep.command_executor_command
                    .as_ref()
                    .and_then(|exec| {
                        exec.commands
                            .iter()
                            .find_map(|cmd| cmd.continuation_command.as_ref())
                    })
                    .and_then(|c| c.token.as_deref())
            });
        if let Some(t) = token {
            self.item_token = Some(t.to_owned());
        }
    }

    fn record_next_continuation(&mut self, data: &NextContinuationData<'_>) {
        if self.next_continuation.is_none() {
            if let Some(t) = data.continuation.as_deref() {
                self.next_continuation = Some(t.to_owned());
            }
        }
    }
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct ContinuationCommand<'a> {
    #[serde(borrow)]
    token: OptStr<'a>,
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct ExecutorCommandEntry<'a> {
    #[serde(borrow, rename = "continuationCommand")]
    continuation_command: Option<ContinuationCommand<'a>>,
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct CommandExecutorCommand<'a> {
    #[serde(borrow)]
    commands: Vec<ExecutorCommandEntry<'a>>,
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct ContinuationEndpoint<'a> {
    #[serde(borrow, rename = "continuationCommand")]
    continuation_command: Option<ContinuationCommand<'a>>,
    #[serde(borrow, rename = "commandExecutorCommand")]
    command_executor_command: Option<CommandExecutorCommand<'a>>,
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct ContinuationItemRenderer<'a> {
    #[serde(borrow, rename = "continuationEndpoint")]
    continuation_endpoint: ContinuationEndpoint<'a>,
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct NextContinuationData<'a> {
    #[serde(borrow)]
    continuation: OptStr<'a>,
}

/// Zero-DOM recursive scanner that only extracts continuation tokens from arbitrary JSON subtrees.
struct ContinuationScanSeed<'a> {
    cont: &'a mut ContinuationState,
}

impl<'de, 'a> DeserializeSeed<'de> for ContinuationScanSeed<'a> {
    type Value = ();

    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<(), D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for ContinuationScanSeed<'a> {
    type Value = ();

    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("any JSON value")
    }

    fn visit_bool<E: de::Error>(self, _: bool) -> Result<(), E> { Ok(()) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<(), E> { Ok(()) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<(), E> { Ok(()) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<(), E> { Ok(()) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<(), E> { Ok(()) }
    fn visit_unit<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_none<E: de::Error>(self) -> Result<(), E> { Ok(()) }

    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<(), A::Error> {
        while seq
            .next_element_seed(ContinuationScanSeed { cont: self.cont })?
            .is_some()
        {}
        Ok(())
    }

    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        while let Some(key) = map.next_key::<BorrowedStr<'de>>()? {
            match key.0.as_ref() {
                "continuationItemRenderer" if !self.cont.seen_item_renderer => {
                    let renderer: Option<ContinuationItemRenderer<'_>> = map.next_value()?;
                    if let Some(r) = renderer {
                        self.cont.record_item_renderer(&r);
                    }
                }
                "nextContinuationData" if self.cont.next_continuation.is_none() => {
                    let data: Option<NextContinuationData<'_>> = map.next_value()?;
                    if let Some(d) = data {
                        self.cont.record_next_continuation(&d);
                    }
                }
                _ => {
                    map.next_value_seed(ContinuationScanSeed { cont: self.cont })?;
                }
            }
        }
        Ok(())
    }
}

// ============================================================================
// Two-Row Item Renderer
// ============================================================================

#[derive(Default, Deserialize)]
#[serde(default)]
struct TwoRowItemRenderer<'a> {
    #[serde(borrow)]
    title: RunsContainer<'a>,
    #[serde(borrow)]
    subtitle: RunsContainer<'a>,
    #[serde(borrow, rename = "navigationEndpoint")]
    navigation_endpoint: NavigationEndpoint<'a>,
    #[serde(borrow, rename = "thumbnailRenderer")]
    thumbnail_renderer: ThumbnailContainer<'a>,
    #[serde(borrow, rename = "aspectRatio")]
    aspect_ratio: OptStr<'a>,
}

fn parse_two_row_item(renderer: TwoRowItemRenderer<'_>) -> Option<ShelfItem> {
    let title = renderer.title.join_text();
    if title.trim().is_empty() {
        return None;
    }

    let browse_id = renderer.navigation_endpoint.browse_endpoint.browse_id.as_deref();
    let watch_video_id = renderer.navigation_endpoint.watch_endpoint.video_id.as_deref();
    let video_id: Option<String> = watch_video_id
        .map(str::to_owned)
        .or_else(|| browse_id.and_then(|id| id.strip_prefix("MPED")).map(str::to_owned));
    let resolved_browse_id: Option<String> = browse_id
        .filter(|id| !id.starts_with("MPED"))
        .map(str::to_owned);

    let thumbs = &renderer.thumbnail_renderer.music_thumbnail_renderer.thumbnail;
    let subtitle = renderer.subtitle.join_text();

    let is_video = resolved_browse_id.is_none()
        && video_id.is_some()
        && (thumbs.is_not_square()
            || renderer
                .aspect_ratio
                .as_deref()
                .is_some_and(|a| a.contains("16_9")));

    if let Some(ref bid) = resolved_browse_id {
        if !bid.starts_with("VL")
            && !bid.starts_with("PL")
            && !bid.starts_with("MPRE")
            && !bid.starts_with("UC")
            && (contains_video_word(&title) || contains_video_word(&subtitle))
        {
            return None;
        }
    }

    Some(ShelfItem {
        title,
        subtitle,
        thumbnail_url: thumbs.best(),
        video_id,
        browse_id: resolved_browse_id,
        is_video,
    })
}

// ============================================================================
// Responsive List Item Renderer (Zero-DOM Streaming Visitor + Flag Scanner)
// ============================================================================

#[derive(Default)]
struct RowScanFlags {
    has_explicit_badge: bool,
    has_delete_private_cmd: bool,
    first_music_video_type: Option<String>,
}

/// Zero-DOM scanner for nested metadata inside a `musicResponsiveListItemRenderer`
/// or `musicMultiRowListItemRenderer` (`MUSIC_EXPLICIT_BADGE`, `musicVideoType`,
/// `musicDeletePrivatelyOwnedEntityCommand`).
struct RowFlagScanSeed<'a> {
    flags: &'a mut RowScanFlags,
}

impl<'de, 'a> DeserializeSeed<'de> for RowFlagScanSeed<'a> {
    type Value = ();

    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<(), D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for RowFlagScanSeed<'a> {
    type Value = ();

    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("any JSON value")
    }

    fn visit_str<E: de::Error>(self, v: &str) -> Result<(), E> {
        if v == "MUSIC_EXPLICIT_BADGE" {
            self.flags.has_explicit_badge = true;
        }
        Ok(())
    }

    fn visit_bool<E: de::Error>(self, _: bool) -> Result<(), E> { Ok(()) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<(), E> { Ok(()) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<(), E> { Ok(()) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<(), E> { Ok(()) }
    fn visit_unit<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_none<E: de::Error>(self) -> Result<(), E> { Ok(()) }

    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<(), A::Error> {
        while seq
            .next_element_seed(RowFlagScanSeed { flags: self.flags })?
            .is_some()
        {}
        Ok(())
    }

    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        while let Some(key) = map.next_key::<BorrowedStr<'de>>()? {
            match key.0.as_ref() {
                "musicDeletePrivatelyOwnedEntityCommand" => {
                    self.flags.has_delete_private_cmd = true;
                    map.next_value_seed(RowFlagScanSeed { flags: self.flags })?;
                }
                "musicVideoType" if self.flags.first_music_video_type.is_none() => {
                    let val: OptStr<'de> = map.next_value()?;
                    if let Some(s) = val.as_deref() {
                        if s == "MUSIC_EXPLICIT_BADGE" {
                            self.flags.has_explicit_badge = true;
                        }
                        self.flags.first_music_video_type = Some(s.to_owned());
                    }
                }
                _ => {
                    map.next_value_seed(RowFlagScanSeed { flags: self.flags })?;
                }
            }
        }
        Ok(())
    }
}

#[derive(Default)]
struct ParsedResponsiveRenderer {
    playlist_video_id: Option<String>,
    playlist_set_video_id: Option<String>,
    overlay_video_id: Option<String>,
    nav_browse_id: Option<String>,
    nav_page_type: String,
    flex_columns: Vec<Vec<OwnedRun>>,
    fixed_columns: Vec<String>,
    thumbnail_url: Option<String>,
    thumbnails_not_square: bool,
    feedback_token: Option<String>,
    flags: RowScanFlags,
}

/// Captures `videoId` from `overlay.musicItemThumbnailOverlayRenderer.content.musicPlayButtonRenderer.playNavigationEndpoint.watchEndpoint.videoId`
/// while simultaneously scanning all nested fields for `RowScanFlags`.
struct OverlaySeed<'a> {
    overlay_video_id: &'a mut Option<String>,
    flags: &'a mut RowScanFlags,
    depth: u8,
}

impl<'de, 'a> DeserializeSeed<'de> for OverlaySeed<'a> {
    type Value = ();

    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<(), D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for OverlaySeed<'a> {
    type Value = ();

    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("overlay object")
    }

    fn visit_str<E: de::Error>(self, v: &str) -> Result<(), E> {
        if v == "MUSIC_EXPLICIT_BADGE" {
            self.flags.has_explicit_badge = true;
        }
        Ok(())
    }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<(), E> { Ok(()) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<(), E> { Ok(()) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<(), E> { Ok(()) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<(), E> { Ok(()) }
    fn visit_unit<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_none<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<(), A::Error> {
        while seq
            .next_element_seed(RowFlagScanSeed { flags: self.flags })?
            .is_some()
        {}
        Ok(())
    }

    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        let expected_key = match self.depth {
            0 => "musicItemThumbnailOverlayRenderer",
            1 => "content",
            2 => "musicPlayButtonRenderer",
            3 => "playNavigationEndpoint",
            4 => "watchEndpoint",
            5 => "videoId",
            _ => "",
        };
        while let Some(key) = map.next_key::<BorrowedStr<'de>>()? {
            let k = key.0.as_ref();
            if k == "musicDeletePrivatelyOwnedEntityCommand" {
                self.flags.has_delete_private_cmd = true;
            }
            if k == expected_key {
                if self.depth == 5 {
                    let val: OptStr<'de> = map.next_value()?;
                    if let Some(s) = val.into_string() {
                        *self.overlay_video_id = Some(s);
                    }
                } else {
                    map.next_value_seed(OverlaySeed {
                        overlay_video_id: self.overlay_video_id,
                        flags: self.flags,
                        depth: self.depth + 1,
                    })?;
                }
            } else if k == "musicVideoType" && self.flags.first_music_video_type.is_none() {
                let val: OptStr<'de> = map.next_value()?;
                if let Some(s) = val.into_string() {
                    self.flags.first_music_video_type = Some(s);
                }
            } else {
                map.next_value_seed(RowFlagScanSeed { flags: self.flags })?;
            }
        }
        Ok(())
    }
}

/// Captures `feedbackToken` from `menu.menuRenderer.items[*].menuServiceItemRenderer` where `icon.iconType == "DELETE"`,
/// while scanning the entire menu for `RowScanFlags` (especially `musicDeletePrivatelyOwnedEntityCommand`).
struct MenuSeed<'a> {
    feedback_token: &'a mut Option<String>,
    flags: &'a mut RowScanFlags,
}

impl<'de, 'a> DeserializeSeed<'de> for MenuSeed<'a> {
    type Value = ();

    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<(), D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for MenuSeed<'a> {
    type Value = ();

    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("menu object")
    }

    fn visit_bool<E: de::Error>(self, _: bool) -> Result<(), E> { Ok(()) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<(), E> { Ok(()) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<(), E> { Ok(()) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<(), E> { Ok(()) }
    fn visit_str<E: de::Error>(self, v: &str) -> Result<(), E> {
        if v == "MUSIC_EXPLICIT_BADGE" {
            self.flags.has_explicit_badge = true;
        }
        Ok(())
    }
    fn visit_unit<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_none<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<(), A::Error> {
        while seq
            .next_element_seed(RowFlagScanSeed { flags: self.flags })?
            .is_some()
        {}
        Ok(())
    }

    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        while let Some(key) = map.next_key::<BorrowedStr<'de>>()? {
            match key.0.as_ref() {
                "menuRenderer" => {
                    map.next_value_seed(MenuRendererSeed {
                        feedback_token: self.feedback_token,
                        flags: self.flags,
                    })?;
                }
                "musicDeletePrivatelyOwnedEntityCommand" => {
                    self.flags.has_delete_private_cmd = true;
                    map.next_value_seed(RowFlagScanSeed { flags: self.flags })?;
                }
                _ => {
                    map.next_value_seed(RowFlagScanSeed { flags: self.flags })?;
                }
            }
        }
        Ok(())
    }
}

struct MenuRendererSeed<'a> {
    feedback_token: &'a mut Option<String>,
    flags: &'a mut RowScanFlags,
}

impl<'de, 'a> DeserializeSeed<'de> for MenuRendererSeed<'a> {
    type Value = ();
    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<(), D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for MenuRendererSeed<'a> {
    type Value = ();
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("menuRenderer")
    }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<(), E> { Ok(()) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<(), E> { Ok(()) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<(), E> { Ok(()) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<(), E> { Ok(()) }
    fn visit_str<E: de::Error>(self, v: &str) -> Result<(), E> {
        if v == "MUSIC_EXPLICIT_BADGE" {
            self.flags.has_explicit_badge = true;
        }
        Ok(())
    }
    fn visit_unit<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_none<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<(), A::Error> {
        while seq.next_element_seed(RowFlagScanSeed { flags: self.flags })?.is_some() {}
        Ok(())
    }
    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        while let Some(key) = map.next_key::<BorrowedStr<'de>>()? {
            match key.0.as_ref() {
                "items" => {
                    map.next_value_seed(MenuItemsSeed {
                        feedback_token: self.feedback_token,
                        flags: self.flags,
                    })?;
                }
                "musicDeletePrivatelyOwnedEntityCommand" => {
                    self.flags.has_delete_private_cmd = true;
                    map.next_value_seed(RowFlagScanSeed { flags: self.flags })?;
                }
                _ => {
                    map.next_value_seed(RowFlagScanSeed { flags: self.flags })?;
                }
            }
        }
        Ok(())
    }
}

struct MenuItemsSeed<'a> {
    feedback_token: &'a mut Option<String>,
    flags: &'a mut RowScanFlags,
}

impl<'de, 'a> DeserializeSeed<'de> for MenuItemsSeed<'a> {
    type Value = ();
    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<(), D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for MenuItemsSeed<'a> {
    type Value = ();
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("menu items array")
    }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<(), E> { Ok(()) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<(), E> { Ok(()) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<(), E> { Ok(()) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<(), E> { Ok(()) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<(), E> { Ok(()) }
    fn visit_unit<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_none<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        while map.next_entry::<IgnoredAny, IgnoredAny>()?.is_some() {}
        Ok(())
    }
    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<(), A::Error> {
        while seq
            .next_element_seed(MenuItemEntrySeed {
                feedback_token: self.feedback_token,
                flags: self.flags,
            })?
            .is_some()
        {}
        Ok(())
    }
}

struct MenuItemEntrySeed<'a> {
    feedback_token: &'a mut Option<String>,
    flags: &'a mut RowScanFlags,
}

impl<'de, 'a> DeserializeSeed<'de> for MenuItemEntrySeed<'a> {
    type Value = ();
    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<(), D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for MenuItemEntrySeed<'a> {
    type Value = ();
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("menu item entry")
    }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<(), E> { Ok(()) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<(), E> { Ok(()) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<(), E> { Ok(()) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<(), E> { Ok(()) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<(), E> { Ok(()) }
    fn visit_unit<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_none<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<(), A::Error> {
        while seq.next_element_seed(RowFlagScanSeed { flags: self.flags })?.is_some() {}
        Ok(())
    }
    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        while let Some(key) = map.next_key::<BorrowedStr<'de>>()? {
            match key.0.as_ref() {
                "menuServiceItemRenderer" if self.feedback_token.is_none() => {
                    let mut is_delete = false;
                    let mut token: Option<String> = None;
                    map.next_value_seed(MenuServiceItemSeed {
                        is_delete: &mut is_delete,
                        token: &mut token,
                        flags: self.flags,
                    })?;
                    if is_delete && token.is_some() {
                        *self.feedback_token = token;
                    }
                }
                "musicDeletePrivatelyOwnedEntityCommand" => {
                    self.flags.has_delete_private_cmd = true;
                    map.next_value_seed(RowFlagScanSeed { flags: self.flags })?;
                }
                _ => {
                    map.next_value_seed(RowFlagScanSeed { flags: self.flags })?;
                }
            }
        }
        Ok(())
    }
}

struct MenuServiceItemSeed<'a> {
    is_delete: &'a mut bool,
    token: &'a mut Option<String>,
    flags: &'a mut RowScanFlags,
}

impl<'de, 'a> DeserializeSeed<'de> for MenuServiceItemSeed<'a> {
    type Value = ();
    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<(), D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for MenuServiceItemSeed<'a> {
    type Value = ();
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("menuServiceItemRenderer")
    }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<(), E> { Ok(()) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<(), E> { Ok(()) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<(), E> { Ok(()) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<(), E> { Ok(()) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<(), E> { Ok(()) }
    fn visit_unit<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_none<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<(), A::Error> {
        while seq.next_element_seed(RowFlagScanSeed { flags: self.flags })?.is_some() {}
        Ok(())
    }
    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        #[derive(Default, Deserialize)]
        #[serde(default)]
        struct Icon<'a> {
            #[serde(borrow, rename = "iconType")]
            icon_type: OptStr<'a>,
        }
        while let Some(key) = map.next_key::<BorrowedStr<'de>>()? {
            match key.0.as_ref() {
                "icon" => {
                    let icon: Option<Icon<'_>> = map.next_value()?;
                    if icon
                        .as_ref()
                        .and_then(|i| i.icon_type.as_deref())
                        == Some("DELETE")
                    {
                        *self.is_delete = true;
                    }
                }
                "serviceEndpoint" => {
                    map.next_value_seed(ServiceEndpointSeed {
                        token: self.token,
                        flags: self.flags,
                    })?;
                }
                "musicDeletePrivatelyOwnedEntityCommand" => {
                    self.flags.has_delete_private_cmd = true;
                    map.next_value_seed(RowFlagScanSeed { flags: self.flags })?;
                }
                _ => {
                    map.next_value_seed(RowFlagScanSeed { flags: self.flags })?;
                }
            }
        }
        Ok(())
    }
}

struct ServiceEndpointSeed<'a> {
    token: &'a mut Option<String>,
    flags: &'a mut RowScanFlags,
}

impl<'de, 'a> DeserializeSeed<'de> for ServiceEndpointSeed<'a> {
    type Value = ();
    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<(), D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for ServiceEndpointSeed<'a> {
    type Value = ();
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("serviceEndpoint")
    }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<(), E> { Ok(()) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<(), E> { Ok(()) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<(), E> { Ok(()) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<(), E> { Ok(()) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<(), E> { Ok(()) }
    fn visit_unit<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_none<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<(), A::Error> {
        while seq.next_element_seed(RowFlagScanSeed { flags: self.flags })?.is_some() {}
        Ok(())
    }
    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        #[derive(Default, Deserialize)]
        #[serde(default)]
        struct FeedbackEndpoint<'a> {
            #[serde(borrow, rename = "feedbackToken")]
            feedback_token: OptStr<'a>,
        }
        while let Some(key) = map.next_key::<BorrowedStr<'de>>()? {
            match key.0.as_ref() {
                "feedbackEndpoint" => {
                    let fb: Option<FeedbackEndpoint<'_>> = map.next_value()?;
                    if let Some(t) = fb.and_then(|f| f.feedback_token.into_string()) {
                        *self.token = Some(t);
                    }
                }
                "musicDeletePrivatelyOwnedEntityCommand" => {
                    self.flags.has_delete_private_cmd = true;
                    map.next_value_seed(RowFlagScanSeed { flags: self.flags })?;
                }
                _ => {
                    map.next_value_seed(RowFlagScanSeed { flags: self.flags })?;
                }
            }
        }
        Ok(())
    }
}

/// Custom zero-DOM deserializer for `musicResponsiveListItemRenderer`.
struct ResponsiveRendererSeed;

impl<'de> DeserializeSeed<'de> for ResponsiveRendererSeed {
    type Value = Option<ParsedResponsiveRenderer>;

    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<Self::Value, D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de> Visitor<'de> for ResponsiveRendererSeed {
    type Value = Option<ParsedResponsiveRenderer>;

    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("musicResponsiveListItemRenderer object")
    }

    fn visit_unit<E: de::Error>(self) -> Result<Self::Value, E> { Ok(None) }
    fn visit_none<E: de::Error>(self) -> Result<Self::Value, E> { Ok(None) }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<Self::Value, E> { Ok(None) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<Self::Value, E> { Ok(None) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<Self::Value, E> { Ok(None) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<Self::Value, E> { Ok(None) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<Self::Value, E> { Ok(None) }
    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<Self::Value, A::Error> {
        while seq.next_element::<IgnoredAny>()?.is_some() {}
        Ok(None)
    }

    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<Self::Value, A::Error> {
        #[derive(Default, Deserialize)]
        #[serde(default)]
        struct PlaylistItemData<'a> {
            #[serde(borrow, rename = "videoId")]
            video_id: OptStr<'a>,
            #[serde(borrow, rename = "playlistSetVideoId")]
            playlist_set_video_id: OptStr<'a>,
        }

        #[derive(Default, Deserialize)]
        #[serde(default)]
        struct FlexColInner<'a> {
            #[serde(borrow)]
            text: RunsContainer<'a>,
        }

        #[derive(Default, Deserialize)]
        #[serde(default)]
        struct FlexColWrapper<'a> {
            #[serde(borrow, rename = "musicResponsiveListItemFlexColumnRenderer")]
            renderer: FlexColInner<'a>,
        }

        #[derive(Default, Deserialize)]
        #[serde(default)]
        struct FixedColWrapper<'a> {
            #[serde(borrow, rename = "musicResponsiveListItemFixedColumnRenderer")]
            renderer: FlexColInner<'a>,
        }

        let mut out = ParsedResponsiveRenderer::default();

        while let Some(key) = map.next_key::<BorrowedStr<'de>>()? {
            match key.0.as_ref() {
                "playlistItemData" => {
                    let data: Option<PlaylistItemData<'_>> = map.next_value()?;
                    if let Some(d) = data {
                        out.playlist_video_id = d.video_id.into_string();
                        out.playlist_set_video_id = d.playlist_set_video_id.into_string();
                    }
                }
                "overlay" => {
                    map.next_value_seed(OverlaySeed {
                        overlay_video_id: &mut out.overlay_video_id,
                        flags: &mut out.flags,
                        depth: 0,
                    })?;
                }
                "flexColumns" => {
                    let cols: Option<Vec<FlexColWrapper<'_>>> = map.next_value()?;
                    if let Some(cols) = cols {
                        out.flex_columns = cols
                            .into_iter()
                            .map(|c| {
                                c.renderer
                                    .text
                                    .runs
                                    .into_iter()
                                    .map(OwnedRun::from_borrowed)
                                    .collect()
                            })
                            .collect();
                    }
                }
                "fixedColumns" => {
                    let cols: Option<Vec<FixedColWrapper<'_>>> = map.next_value()?;
                    if let Some(cols) = cols {
                        out.fixed_columns = cols
                            .into_iter()
                            .map(|c| c.renderer.text.join_text())
                            .collect();
                    }
                }
                "thumbnail" => {
                    let thumb: Option<ThumbnailContainer<'_>> = map.next_value()?;
                    if let Some(t) = thumb {
                        let list = &t.music_thumbnail_renderer.thumbnail;
                        out.thumbnail_url = list.best();
                        out.thumbnails_not_square = list.is_not_square();
                    }
                }
                "navigationEndpoint" => {
                    let nav: Option<NavigationEndpoint<'_>> = map.next_value()?;
                    if let Some(n) = nav {
                        out.nav_page_type = n.browse_endpoint.page_type().to_owned();
                        out.nav_browse_id = n.browse_endpoint.browse_id.into_string();
                    }
                }
                "menu" => {
                    map.next_value_seed(MenuSeed {
                        feedback_token: &mut out.feedback_token,
                        flags: &mut out.flags,
                    })?;
                }
                "musicDeletePrivatelyOwnedEntityCommand" => {
                    out.flags.has_delete_private_cmd = true;
                    map.next_value_seed(RowFlagScanSeed {
                        flags: &mut out.flags,
                    })?;
                }
                "musicVideoType" if out.flags.first_music_video_type.is_none() => {
                    let val: OptStr<'de> = map.next_value()?;
                    if let Some(s) = val.into_string() {
                        out.flags.first_music_video_type = Some(s);
                    }
                }
                _ => {
                    map.next_value_seed(RowFlagScanSeed {
                        flags: &mut out.flags,
                    })?;
                }
            }
        }
        Ok(Some(out))
    }
}

/// Intermediate responsive row parsed without yet applying page-level fallback credit.
struct PendingResponsiveRow {
    video_id: String,
    title: String,
    credited_artists: Option<String>,
    credits: Credits,
    show: Option<String>,
    raw_artist_part: Option<String>,
    thumbnail_url: Option<String>,
    duration_text: Option<String>,
    set_video_id: Option<String>,
    is_video: bool,
    is_explicit: bool,
    feedback_token: Option<String>,
    is_private_upload: bool,
}

fn prepare_responsive_song(r: &ParsedResponsiveRenderer) -> Option<PendingResponsiveRow> {
    let video_id = r
        .playlist_video_id
        .as_deref()
        .or(r.overlay_video_id.as_deref())?
        .to_owned();

    let title = r
        .flex_columns
        .first()
        .map(|runs| join_owned_runs(runs))
        .unwrap_or_default();
    if title.trim().is_empty() {
        return None;
    }

    let empty_runs: &[OwnedRun] = &[];
    let subtitle_runs = r.flex_columns.get(1).map(Vec::as_slice).unwrap_or(empty_runs);
    let subtitle = join_owned_runs(subtitle_runs);
    let parts: Vec<&str> = subtitle
        .split(" • ")
        .filter(|p| !p.trim().is_empty())
        .collect();

    let duration_text = parts
        .last()
        .copied()
        .filter(|p| is_duration(p))
        .map(str::to_owned)
        .or_else(|| r.fixed_columns.iter().find(|s| is_duration(s)).cloned());

    let row_type = parts
        .iter()
        .copied()
        .find(|p| is_type_word(p))
        .map(|p| p.to_ascii_lowercase());

    let raw_artist_part = parts
        .iter()
        .copied()
        .find(|p| !is_duration(p) && !is_type_word(p) && !is_tally(p))
        .map(str::to_owned);

    let credits = credits_of(r.flex_columns.iter().flat_map(|col| col.iter()));
    let credited_artists = artist_names_from_runs(subtitle_runs);

    let is_podcast_episode = r.flags.first_music_video_type.as_deref()
        == Some("MUSIC_VIDEO_TYPE_PODCAST_EPISODE");
    let episode = row_type.as_deref() == Some("episode") || is_podcast_episode;
    let show = if episode {
        show_name_from_runs(subtitle_runs)
    } else {
        None
    };

    let is_private_upload = r.flags.has_delete_private_cmd
        || r.flags
            .first_music_video_type
            .as_deref()
            .is_some_and(|t| t.to_ascii_uppercase().contains("PRIVATELY_OWNED"));

    let is_video = !episode && (row_type.as_deref() == Some("video") || r.thumbnails_not_square);

    Some(PendingResponsiveRow {
        video_id,
        title,
        credited_artists,
        credits,
        show,
        raw_artist_part,
        thumbnail_url: r.thumbnail_url.clone(),
        duration_text,
        set_video_id: r.playlist_set_video_id.clone(),
        is_video,
        is_explicit: r.flags.has_explicit_badge,
        feedback_token: r.feedback_token.clone(),
        is_private_upload,
    })
}

fn finalize_responsive_song(row: PendingResponsiveRow, fallback: &Credits) -> SongRecord {
    let artist = row
        .credited_artists
        .or_else(|| {
            row.credits
                .artist_name
                .as_deref()
                .filter(|s| !s.trim().is_empty())
                .map(str::to_owned)
        })
        .or(row.show)
        .or_else(|| row.raw_artist_part.clone())
        .or_else(|| fallback.artist_name.clone())
        .unwrap_or_else(|| "Unknown artist".to_owned());

    let artists = if row.credits.artists.is_empty() {
        fallback.artists.clone()
    } else {
        row.credits.artists
    };

    SongRecord {
        video_id: row.video_id,
        title: row.title,
        artist,
        thumbnail_url: row.thumbnail_url,
        duration_text: row.duration_text,
        artist_id: row.credits.artist_id.or_else(|| fallback.artist_id.clone()),
        artists,
        album_id: row.credits.album_id.or_else(|| fallback.album_id.clone()),
        album_name: row.credits.album_name.or_else(|| fallback.album_name.clone()),
        set_video_id: row.set_video_id,
        is_video: row.is_video,
        is_explicit: row.is_explicit,
        feedback_token: row.feedback_token,
        is_private_upload: row.is_private_upload,
        raw_artist_segment: row.raw_artist_part.unwrap_or_default(),
    }
}

fn parse_responsive_as_shelf_item(r: &ParsedResponsiveRenderer) -> Option<ShelfItem> {
    let pending = prepare_responsive_song(r)?;
    let song = finalize_responsive_song(pending, &Credits::default());
    Some(ShelfItem {
        title: song.title,
        subtitle: song.artist,
        thumbnail_url: song.thumbnail_url,
        video_id: Some(song.video_id),
        browse_id: None,
        is_video: song.is_video,
    })
}

fn parse_artist_row(r: &ParsedResponsiveRenderer) -> Option<ShelfItem> {
    if !r.nav_page_type.contains("ARTIST") {
        return None;
    }
    let browse_id = r.nav_browse_id.as_deref()?.to_owned();
    let title = r
        .flex_columns
        .first()
        .map(|runs| join_owned_runs(runs))
        .unwrap_or_default();
    if title.trim().is_empty() {
        return None;
    }
    let subtitle = r
        .flex_columns
        .get(1)
        .map(|runs| join_owned_runs(runs))
        .unwrap_or_default();

    Some(ShelfItem {
        title,
        subtitle,
        thumbnail_url: r.thumbnail_url.clone(),
        video_id: None,
        browse_id: Some(browse_id),
        is_video: false,
    })
}

// ============================================================================
// Multi-Row List Item Renderer (Podcast Episodes)
// ============================================================================

struct MultiRowRendererSeed<'a> {
    show: Option<&'a str>,
}

impl<'de, 'a> DeserializeSeed<'de> for MultiRowRendererSeed<'a> {
    type Value = Option<SongRecord>;

    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<Self::Value, D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for MultiRowRendererSeed<'a> {
    type Value = Option<SongRecord>;

    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("musicMultiRowListItemRenderer")
    }

    fn visit_unit<E: de::Error>(self) -> Result<Self::Value, E> { Ok(None) }
    fn visit_none<E: de::Error>(self) -> Result<Self::Value, E> { Ok(None) }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<Self::Value, E> { Ok(None) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<Self::Value, E> { Ok(None) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<Self::Value, E> { Ok(None) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<Self::Value, E> { Ok(None) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<Self::Value, E> { Ok(None) }
    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<Self::Value, A::Error> {
        while seq.next_element::<IgnoredAny>()?.is_some() {}
        Ok(None)
    }

    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<Self::Value, A::Error> {
        #[derive(Default, Deserialize)]
        #[serde(default)]
        struct PlaybackProgressInner<'a> {
            #[serde(borrow, rename = "durationText")]
            duration_text: RunsContainer<'a>,
        }
        #[derive(Default, Deserialize)]
        #[serde(default)]
        struct PlaybackProgress<'a> {
            #[serde(borrow, rename = "musicPlaybackProgressRenderer")]
            renderer: PlaybackProgressInner<'a>,
        }

        let mut on_tap_video_id: Option<String> = None;
        let mut overlay_video_id: Option<String> = None;
        let mut title = String::new();
        let mut second_title = String::new();
        let mut thumbnail_url: Option<String> = None;
        let mut progress_text = String::new();
        let mut flags = RowScanFlags::default();

        while let Some(key) = map.next_key::<BorrowedStr<'de>>()? {
            match key.0.as_ref() {
                "onTap" => {
                    let nav: Option<NavigationEndpoint<'_>> = map.next_value()?;
                    if let Some(n) = nav {
                        on_tap_video_id = n.watch_endpoint.video_id.into_string();
                    }
                }
                "overlay" => {
                    map.next_value_seed(OverlaySeed {
                        overlay_video_id: &mut overlay_video_id,
                        flags: &mut flags,
                        depth: 0,
                    })?;
                }
                "title" => {
                    let t: Option<RunsContainer<'_>> = map.next_value()?;
                    if let Some(t) = t {
                        title = t.join_text();
                    }
                }
                "secondTitle" => {
                    let t: Option<RunsContainer<'_>> = map.next_value()?;
                    if let Some(t) = t {
                        second_title = t.join_text();
                    }
                }
                "thumbnail" => {
                    let t: Option<ThumbnailContainer<'_>> = map.next_value()?;
                    if let Some(t) = t {
                        thumbnail_url = t.music_thumbnail_renderer.thumbnail.best();
                    }
                }
                "playbackProgress" => {
                    let p: Option<PlaybackProgress<'_>> = map.next_value()?;
                    if let Some(p) = p {
                        progress_text = p.renderer.duration_text.join_text();
                    }
                }
                _ => {
                    map.next_value_seed(RowFlagScanSeed { flags: &mut flags })?;
                }
            }
        }

        let Some(video_id) = on_tap_video_id.or(overlay_video_id) else {
            return Ok(None);
        };
        if title.trim().is_empty() {
            return Ok(None);
        }
        let artist = if !second_title.trim().is_empty() {
            second_title
        } else if let Some(s) = self.show {
            s.to_owned()
        } else {
            "Unknown artist".to_owned()
        };

        Ok(Some(SongRecord {
            video_id,
            title,
            artist,
            thumbnail_url,
            duration_text: episode_runtime(&progress_text),
            artist_id: None,
            artists: Vec::new(),
            album_id: None,
            album_name: None,
            set_video_id: None,
            is_video: false,
            is_explicit: flags.has_explicit_badge,
            feedback_token: None,
            is_private_upload: false,
            raw_artist_segment: String::new(),
        }))
    }
}

// ============================================================================
// Shelf Renderers (`musicCarouselShelfRenderer` & `musicShelfRenderer`)
// ============================================================================

struct CarouselShelfSeed<'a> {
    cont: &'a mut ContinuationState,
}

impl<'de, 'a> DeserializeSeed<'de> for CarouselShelfSeed<'a> {
    type Value = Option<HomeShelf>;

    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<Self::Value, D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for CarouselShelfSeed<'a> {
    type Value = Option<HomeShelf>;

    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("musicCarouselShelfRenderer")
    }

    fn visit_unit<E: de::Error>(self) -> Result<Self::Value, E> { Ok(None) }
    fn visit_none<E: de::Error>(self) -> Result<Self::Value, E> { Ok(None) }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<Self::Value, E> { Ok(None) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<Self::Value, E> { Ok(None) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<Self::Value, E> { Ok(None) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<Self::Value, E> { Ok(None) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<Self::Value, E> { Ok(None) }
    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<Self::Value, A::Error> {
        while seq.next_element_seed(ContinuationScanSeed { cont: self.cont })?.is_some() {}
        Ok(None)
    }

    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<Self::Value, A::Error> {
        #[derive(Default, Deserialize)]
        #[serde(default)]
        struct CarouselBasicHeader<'a> {
            #[serde(borrow)]
            title: RunsContainer<'a>,
            #[serde(borrow)]
            strapline: RunsContainer<'a>,
        }
        #[derive(Default, Deserialize)]
        #[serde(default)]
        struct CarouselHeaderWrapper<'a> {
            #[serde(borrow, rename = "musicCarouselShelfBasicHeaderRenderer")]
            basic: CarouselBasicHeader<'a>,
        }

        let mut title = String::new();
        let mut strapline = String::new();
        let mut parsed_items: Vec<ShelfItem> = Vec::new();
        let mut first_was_responsive = false;

        while let Some(key) = map.next_key::<BorrowedStr<'de>>()? {
            match key.0.as_ref() {
                "header" => {
                    let hdr: Option<CarouselHeaderWrapper<'_>> = map.next_value()?;
                    if let Some(h) = hdr {
                        title = h.basic.title.join_text();
                        strapline = h.basic.strapline.join_text();
                    }
                }
                "contents" => {
                    map.next_value_seed(CarouselContentsSeed {
                        items: &mut parsed_items,
                        first_was_responsive: &mut first_was_responsive,
                        cont: self.cont,
                    })?;
                }
                _ => {
                    map.next_value_seed(ContinuationScanSeed { cont: self.cont })?;
                }
            }
        }

        let items: Vec<ShelfItem> = if contains_video_word(&title) {
            parsed_items
                .into_iter()
                .filter(|item| item.video_id.is_some())
                .collect()
        } else {
            parsed_items
        };

        if items.is_empty() {
            return Ok(None);
        }

        let shelf_title = if title.trim().is_empty() {
            "For you".to_owned()
        } else {
            title
        };
        let layout = shelf_layout_for(&shelf_title, &items, first_was_responsive);

        Ok(Some(HomeShelf {
            title: shelf_title,
            items,
            subtitle: strapline,
            more_browse_id: None,
            more_params: None,
            layout,
        }))
    }
}

struct CarouselContentsSeed<'a> {
    items: &'a mut Vec<ShelfItem>,
    first_was_responsive: &'a mut bool,
    cont: &'a mut ContinuationState,
}

impl<'de, 'a> DeserializeSeed<'de> for CarouselContentsSeed<'a> {
    type Value = ();
    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<(), D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for CarouselContentsSeed<'a> {
    type Value = ();
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("carousel contents array")
    }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<(), E> { Ok(()) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<(), E> { Ok(()) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<(), E> { Ok(()) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<(), E> { Ok(()) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<(), E> { Ok(()) }
    fn visit_unit<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_none<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        while map.next_entry::<IgnoredAny, IgnoredAny>()?.is_some() {}
        Ok(())
    }

    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<(), A::Error> {
        let mut idx = 0usize;
        while let Some((item, has_responsive)) =
            seq.next_element_seed(CarouselItemWrapperSeed { cont: self.cont })?
        {
            if idx == 0 {
                *self.first_was_responsive = has_responsive;
            }
            if let Some(it) = item {
                self.items.push(it);
            }
            idx += 1;
        }
        Ok(())
    }
}

struct CarouselItemWrapperSeed<'a> {
    cont: &'a mut ContinuationState,
}

impl<'de, 'a> DeserializeSeed<'de> for CarouselItemWrapperSeed<'a> {
    type Value = (Option<ShelfItem>, bool);
    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<Self::Value, D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for CarouselItemWrapperSeed<'a> {
    type Value = (Option<ShelfItem>, bool);
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("carousel item wrapper")
    }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<Self::Value, E> { Ok((None, false)) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<Self::Value, E> { Ok((None, false)) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<Self::Value, E> { Ok((None, false)) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<Self::Value, E> { Ok((None, false)) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<Self::Value, E> { Ok((None, false)) }
    fn visit_unit<E: de::Error>(self) -> Result<Self::Value, E> { Ok((None, false)) }
    fn visit_none<E: de::Error>(self) -> Result<Self::Value, E> { Ok((None, false)) }
    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<Self::Value, A::Error> {
        while seq.next_element_seed(ContinuationScanSeed { cont: self.cont })?.is_some() {}
        Ok((None, false))
    }

    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<Self::Value, A::Error> {
        let mut two_row: Option<ShelfItem> = None;
        let mut responsive_raw: Option<ParsedResponsiveRenderer> = None;

        while let Some(key) = map.next_key::<BorrowedStr<'de>>()? {
            match key.0.as_ref() {
                "musicTwoRowItemRenderer" => {
                    let r: Option<TwoRowItemRenderer<'_>> = map.next_value()?;
                    if let Some(r) = r {
                        two_row = parse_two_row_item(r);
                    }
                }
                "musicResponsiveListItemRenderer" => {
                    responsive_raw = map.next_value_seed(ResponsiveRendererSeed)?;
                }
                "continuationItemRenderer" if !self.cont.seen_item_renderer => {
                    let r: Option<ContinuationItemRenderer<'_>> = map.next_value()?;
                    if let Some(r) = r {
                        self.cont.record_item_renderer(&r);
                    }
                }
                "nextContinuationData" if self.cont.next_continuation.is_none() => {
                    let d: Option<NextContinuationData<'_>> = map.next_value()?;
                    if let Some(d) = d {
                        self.cont.record_next_continuation(&d);
                    }
                }
                _ => {
                    map.next_value_seed(ContinuationScanSeed { cont: self.cont })?;
                }
            }
        }

        let has_responsive = responsive_raw.is_some();
        let item = two_row.or_else(|| {
            responsive_raw.as_ref().and_then(|r| {
                parse_responsive_as_shelf_item(r).or_else(|| parse_artist_row(r))
            })
        });
        Ok((item, has_responsive))
    }
}

struct PlainShelfSeed<'a> {
    cont: &'a mut ContinuationState,
}

impl<'de, 'a> DeserializeSeed<'de> for PlainShelfSeed<'a> {
    type Value = Option<HomeShelf>;

    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<Self::Value, D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for PlainShelfSeed<'a> {
    type Value = Option<HomeShelf>;

    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("musicShelfRenderer")
    }

    fn visit_unit<E: de::Error>(self) -> Result<Self::Value, E> { Ok(None) }
    fn visit_none<E: de::Error>(self) -> Result<Self::Value, E> { Ok(None) }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<Self::Value, E> { Ok(None) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<Self::Value, E> { Ok(None) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<Self::Value, E> { Ok(None) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<Self::Value, E> { Ok(None) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<Self::Value, E> { Ok(None) }
    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<Self::Value, A::Error> {
        while seq.next_element_seed(ContinuationScanSeed { cont: self.cont })?.is_some() {}
        Ok(None)
    }

    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<Self::Value, A::Error> {
        let mut title = String::new();
        let mut items: Vec<ShelfItem> = Vec::new();

        while let Some(key) = map.next_key::<BorrowedStr<'de>>()? {
            match key.0.as_ref() {
                "title" => {
                    let t: Option<RunsContainer<'_>> = map.next_value()?;
                    if let Some(t) = t {
                        title = t.join_text();
                    }
                }
                "contents" => {
                    map.next_value_seed(PlainShelfContentsSeed {
                        items: &mut items,
                        cont: self.cont,
                    })?;
                }
                _ => {
                    map.next_value_seed(ContinuationScanSeed { cont: self.cont })?;
                }
            }
        }

        if items.is_empty() {
            return Ok(None);
        }
        let shelf_title = if title.trim().is_empty() {
            "For you".to_owned()
        } else {
            title
        };
        let layout = shelf_layout_for(&shelf_title, &items, true);
        Ok(Some(HomeShelf {
            title: shelf_title,
            items,
            subtitle: String::new(),
            more_browse_id: None,
            more_params: None,
            layout,
        }))
    }
}

struct PlainShelfContentsSeed<'a> {
    items: &'a mut Vec<ShelfItem>,
    cont: &'a mut ContinuationState,
}

impl<'de, 'a> DeserializeSeed<'de> for PlainShelfContentsSeed<'a> {
    type Value = ();
    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<(), D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for PlainShelfContentsSeed<'a> {
    type Value = ();
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("plain shelf contents array")
    }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<(), E> { Ok(()) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<(), E> { Ok(()) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<(), E> { Ok(()) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<(), E> { Ok(()) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<(), E> { Ok(()) }
    fn visit_unit<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_none<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        while map.next_entry::<IgnoredAny, IgnoredAny>()?.is_some() {}
        Ok(())
    }

    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<(), A::Error> {
        while let Some(item) = seq.next_element_seed(PlainShelfItemSeed { cont: self.cont })? {
            if let Some(it) = item {
                self.items.push(it);
            }
        }
        Ok(())
    }
}

struct PlainShelfItemSeed<'a> {
    cont: &'a mut ContinuationState,
}

impl<'de, 'a> DeserializeSeed<'de> for PlainShelfItemSeed<'a> {
    type Value = Option<ShelfItem>;
    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<Self::Value, D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for PlainShelfItemSeed<'a> {
    type Value = Option<ShelfItem>;
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("plain shelf item")
    }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<Self::Value, E> { Ok(None) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<Self::Value, E> { Ok(None) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<Self::Value, E> { Ok(None) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<Self::Value, E> { Ok(None) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<Self::Value, E> { Ok(None) }
    fn visit_unit<E: de::Error>(self) -> Result<Self::Value, E> { Ok(None) }
    fn visit_none<E: de::Error>(self) -> Result<Self::Value, E> { Ok(None) }
    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<Self::Value, A::Error> {
        while seq.next_element_seed(ContinuationScanSeed { cont: self.cont })?.is_some() {}
        Ok(None)
    }

    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<Self::Value, A::Error> {
        let mut item: Option<ShelfItem> = None;
        while let Some(key) = map.next_key::<BorrowedStr<'de>>()? {
            match key.0.as_ref() {
                "musicResponsiveListItemRenderer" => {
                    if let Some(r) = map.next_value_seed(ResponsiveRendererSeed)? {
                        item = parse_responsive_as_shelf_item(&r);
                    }
                }
                "continuationItemRenderer" if !self.cont.seen_item_renderer => {
                    let r: Option<ContinuationItemRenderer<'_>> = map.next_value()?;
                    if let Some(r) = r {
                        self.cont.record_item_renderer(&r);
                    }
                }
                "nextContinuationData" if self.cont.next_continuation.is_none() => {
                    let d: Option<NextContinuationData<'_>> = map.next_value()?;
                    if let Some(d) = d {
                        self.cont.record_next_continuation(&d);
                    }
                }
                _ => {
                    map.next_value_seed(ContinuationScanSeed { cont: self.cont })?;
                }
            }
        }
        Ok(item)
    }
}

// ============================================================================
// Streaming Home Path (`parseHome`)
// ============================================================================

#[derive(Default)]
struct HomeParseState {
    shelves: Vec<HomeShelf>,
    cont: ContinuationState,
}

/// Navigates `contents.singleColumnBrowseResultsRenderer.tabs[0].tabRenderer.content.sectionListRenderer.contents`
/// while scanning all other subtrees for continuation tokens in exact document order.
struct HomeRootSeed<'a> {
    state: &'a mut HomeParseState,
}

impl<'de, 'a> DeserializeSeed<'de> for HomeRootSeed<'a> {
    type Value = ();
    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<(), D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for HomeRootSeed<'a> {
    type Value = ();
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("Innertube home response object")
    }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<(), E> { Ok(()) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<(), E> { Ok(()) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<(), E> { Ok(()) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<(), E> { Ok(()) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<(), E> { Ok(()) }
    fn visit_unit<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_none<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<(), A::Error> {
        while seq.next_element_seed(ContinuationScanSeed { cont: &mut self.state.cont })?.is_some() {}
        Ok(())
    }

    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        while let Some(key) = map.next_key::<BorrowedStr<'de>>()? {
            match key.0.as_ref() {
                "contents" => {
                    map.next_value_seed(HomePathMapSeed {
                        state: self.state,
                        step: HomePathStep::SingleCol,
                    })?;
                }
                "continuationItemRenderer" if !self.state.cont.seen_item_renderer => {
                    let r: Option<ContinuationItemRenderer<'_>> = map.next_value()?;
                    if let Some(r) = r {
                        self.state.cont.record_item_renderer(&r);
                    }
                }
                "nextContinuationData" if self.state.cont.next_continuation.is_none() => {
                    let d: Option<NextContinuationData<'_>> = map.next_value()?;
                    if let Some(d) = d {
                        self.state.cont.record_next_continuation(&d);
                    }
                }
                _ => {
                    map.next_value_seed(ContinuationScanSeed {
                        cont: &mut self.state.cont,
                    })?;
                }
            }
        }
        Ok(())
    }
}

#[derive(Clone, Copy)]
enum HomePathStep {
    SingleCol,
    Tabs,
    TabRenderer,
    Content,
    SectionList,
    SectionContents,
}

struct HomePathMapSeed<'a> {
    state: &'a mut HomeParseState,
    step: HomePathStep,
}

impl<'de, 'a> DeserializeSeed<'de> for HomePathMapSeed<'a> {
    type Value = ();
    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<(), D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for HomePathMapSeed<'a> {
    type Value = ();
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("home browse path object")
    }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<(), E> { Ok(()) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<(), E> { Ok(()) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<(), E> { Ok(()) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<(), E> { Ok(()) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<(), E> { Ok(()) }
    fn visit_unit<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_none<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<(), A::Error> {
        while seq.next_element_seed(ContinuationScanSeed { cont: &mut self.state.cont })?.is_some() {}
        Ok(())
    }

    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        let target_key = match self.step {
            HomePathStep::SingleCol => "singleColumnBrowseResultsRenderer",
            HomePathStep::Tabs => "tabs",
            HomePathStep::TabRenderer => "tabRenderer",
            HomePathStep::Content => "content",
            HomePathStep::SectionList => "sectionListRenderer",
            HomePathStep::SectionContents => "contents",
        };

        while let Some(key) = map.next_key::<BorrowedStr<'de>>()? {
            let k = key.0.as_ref();
            if k == target_key {
                match self.step {
                    HomePathStep::SingleCol => {
                        map.next_value_seed(HomePathMapSeed {
                            state: self.state,
                            step: HomePathStep::Tabs,
                        })?;
                    }
                    HomePathStep::Tabs => {
                        map.next_value_seed(HomeTabsSeqSeed { state: self.state })?;
                    }
                    HomePathStep::TabRenderer => {
                        map.next_value_seed(HomePathMapSeed {
                            state: self.state,
                            step: HomePathStep::Content,
                        })?;
                    }
                    HomePathStep::Content => {
                        map.next_value_seed(HomePathMapSeed {
                            state: self.state,
                            step: HomePathStep::SectionList,
                        })?;
                    }
                    HomePathStep::SectionList => {
                        map.next_value_seed(HomePathMapSeed {
                            state: self.state,
                            step: HomePathStep::SectionContents,
                        })?;
                    }
                    HomePathStep::SectionContents => {
                        map.next_value_seed(HomeSectionListSeqSeed { state: self.state })?;
                    }
                }
            } else if k == "continuationItemRenderer" && !self.state.cont.seen_item_renderer {
                let r: Option<ContinuationItemRenderer<'_>> = map.next_value()?;
                if let Some(r) = r {
                    self.state.cont.record_item_renderer(&r);
                }
            } else if k == "nextContinuationData" && self.state.cont.next_continuation.is_none() {
                let d: Option<NextContinuationData<'_>> = map.next_value()?;
                if let Some(d) = d {
                    self.state.cont.record_next_continuation(&d);
                }
            } else {
                map.next_value_seed(ContinuationScanSeed {
                    cont: &mut self.state.cont,
                })?;
            }
        }
        Ok(())
    }
}

struct HomeTabsSeqSeed<'a> {
    state: &'a mut HomeParseState,
}

impl<'de, 'a> DeserializeSeed<'de> for HomeTabsSeqSeed<'a> {
    type Value = ();
    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<(), D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for HomeTabsSeqSeed<'a> {
    type Value = ();
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("tabs array")
    }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<(), E> { Ok(()) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<(), E> { Ok(()) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<(), E> { Ok(()) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<(), E> { Ok(()) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<(), E> { Ok(()) }
    fn visit_unit<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_none<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        while map.next_entry::<IgnoredAny, IgnoredAny>()?.is_some() {}
        Ok(())
    }

    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<(), A::Error> {
        let mut idx = 0usize;
        loop {
            let next = if idx == 0 {
                seq.next_element_seed(HomePathMapSeed {
                    state: self.state,
                    step: HomePathStep::TabRenderer,
                })?
            } else {
                seq.next_element_seed(ContinuationScanSeed {
                    cont: &mut self.state.cont,
                })?
            };
            if next.is_none() {
                break;
            }
            idx += 1;
        }
        Ok(())
    }
}

struct HomeSectionListSeqSeed<'a> {
    state: &'a mut HomeParseState,
}

impl<'de, 'a> DeserializeSeed<'de> for HomeSectionListSeqSeed<'a> {
    type Value = ();
    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<(), D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for HomeSectionListSeqSeed<'a> {
    type Value = ();
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("sectionListRenderer contents array")
    }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<(), E> { Ok(()) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<(), E> { Ok(()) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<(), E> { Ok(()) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<(), E> { Ok(()) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<(), E> { Ok(()) }
    fn visit_unit<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_none<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        while map.next_entry::<IgnoredAny, IgnoredAny>()?.is_some() {}
        Ok(())
    }

    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<(), A::Error> {
        while seq
            .next_element_seed(HomeSectionEntrySeed { state: self.state })?
            .is_some()
        {}
        Ok(())
    }
}

struct HomeSectionEntrySeed<'a> {
    state: &'a mut HomeParseState,
}

impl<'de, 'a> DeserializeSeed<'de> for HomeSectionEntrySeed<'a> {
    type Value = ();
    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<(), D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for HomeSectionEntrySeed<'a> {
    type Value = ();
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("home section entry")
    }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<(), E> { Ok(()) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<(), E> { Ok(()) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<(), E> { Ok(()) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<(), E> { Ok(()) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<(), E> { Ok(()) }
    fn visit_unit<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_none<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<(), A::Error> {
        while seq.next_element_seed(ContinuationScanSeed { cont: &mut self.state.cont })?.is_some() {}
        Ok(())
    }

    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        let mut carousel: Option<HomeShelf> = None;
        let mut plain: Option<HomeShelf> = None;

        while let Some(key) = map.next_key::<BorrowedStr<'de>>()? {
            match key.0.as_ref() {
                "musicCarouselShelfRenderer" => {
                    carousel = map.next_value_seed(CarouselShelfSeed {
                        cont: &mut self.state.cont,
                    })?;
                }
                "musicShelfRenderer" => {
                    plain = map.next_value_seed(PlainShelfSeed {
                        cont: &mut self.state.cont,
                    })?;
                }
                "continuationItemRenderer" if !self.state.cont.seen_item_renderer => {
                    let r: Option<ContinuationItemRenderer<'_>> = map.next_value()?;
                    if let Some(r) = r {
                        self.state.cont.record_item_renderer(&r);
                    }
                }
                "nextContinuationData" if self.state.cont.next_continuation.is_none() => {
                    let d: Option<NextContinuationData<'_>> = map.next_value()?;
                    if let Some(d) = d {
                        self.state.cont.record_next_continuation(&d);
                    }
                }
                _ => {
                    map.next_value_seed(ContinuationScanSeed {
                        cont: &mut self.state.cont,
                    })?;
                }
            }
        }

        if let Some(shelf) = carousel.or(plain) {
            self.state.shelves.push(shelf);
        }
        Ok(())
    }
}

// ============================================================================
// Streaming Deep Walk (`parseHomeContinuation`)
// ============================================================================

struct HomeContinuationSeed<'a> {
    state: &'a mut HomeParseState,
}

impl<'de, 'a> DeserializeSeed<'de> for HomeContinuationSeed<'a> {
    type Value = ();
    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<(), D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a> Visitor<'de> for HomeContinuationSeed<'a> {
    type Value = ();
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("Innertube continuation response")
    }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<(), E> { Ok(()) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<(), E> { Ok(()) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<(), E> { Ok(()) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<(), E> { Ok(()) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<(), E> { Ok(()) }
    fn visit_unit<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_none<E: de::Error>(self) -> Result<(), E> { Ok(()) }

    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<(), A::Error> {
        while seq
            .next_element_seed(HomeContinuationSeed { state: self.state })?
            .is_some()
        {}
        Ok(())
    }

    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        while let Some(key) = map.next_key::<BorrowedStr<'de>>()? {
            match key.0.as_ref() {
                "musicCarouselShelfRenderer" => {
                    if let Some(shelf) = map.next_value_seed(CarouselShelfSeed {
                        cont: &mut self.state.cont,
                    })? {
                        self.state.shelves.push(shelf);
                    }
                }
                "musicShelfRenderer" => {
                    if let Some(shelf) = map.next_value_seed(PlainShelfSeed {
                        cont: &mut self.state.cont,
                    })? {
                        self.state.shelves.push(shelf);
                    }
                }
                "continuationItemRenderer" if !self.state.cont.seen_item_renderer => {
                    let r: Option<ContinuationItemRenderer<'_>> = map.next_value()?;
                    if let Some(r) = r {
                        self.state.cont.record_item_renderer(&r);
                    }
                }
                "nextContinuationData" if self.state.cont.next_continuation.is_none() => {
                    let d: Option<NextContinuationData<'_>> = map.next_value()?;
                    if let Some(d) = d {
                        self.state.cont.record_next_continuation(&d);
                    }
                }
                _ => {
                    map.next_value_seed(HomeContinuationSeed { state: self.state })?;
                }
            }
        }
        Ok(())
    }
}

// ============================================================================
// Streaming Deep Song Collector (`collectSongsDeep`) + Page Credit Extraction
// ============================================================================

#[derive(Default)]
struct HeaderCreditData {
    strapline_runs: Vec<OwnedRun>,
    subtitle_runs: Vec<OwnedRun>,
}

fn extract_page_credit(header: &HeaderCreditData) -> Credits {
    let lines: [&[OwnedRun]; 2] = [&header.strapline_runs, &header.subtitle_runs];
    let joined: Vec<String> = lines.iter().map(|l| join_owned_runs(l)).collect();
    let parts: Vec<&str> = joined
        .iter()
        .flat_map(|line| line.split(" • ").flat_map(|s| s.split(" · ")).map(str::trim))
        .collect();

    if !parts.iter().any(|p| is_release_word(p)) {
        return Credits::default();
    }

    let mut credits = credits_of(lines.iter().flat_map(|l| l.iter()));
    if let Some(credited_artists) = lines.iter().find_map(|l| artist_names_from_runs(l)) {
        credits.artist_name = Some(credited_artists);
        return credits;
    }

    let name = parts
        .iter()
        .copied()
        .find(|p| {
            !p.is_empty() && !is_type_word(p) && !is_tally(p) && !is_year(p) && !is_duration(p)
        })
        .map(str::to_owned);
    credits.artist_name = name;
    credits
}

enum CollectedRow {
    Responsive(PendingResponsiveRow),
    MultiRow(SongRecord),
}

#[derive(Default)]
struct SongsDeepState<'s> {
    show: Option<&'s str>,
    rows: Vec<CollectedRow>,
    responsive_header: Option<HeaderCreditData>,
    detail_header: Option<HeaderCreditData>,
}

struct HeaderCreditSeed;

impl<'de> DeserializeSeed<'de> for HeaderCreditSeed {
    type Value = Option<HeaderCreditData>;
    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<Self::Value, D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de> Visitor<'de> for HeaderCreditSeed {
    type Value = Option<HeaderCreditData>;
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("header renderer")
    }
    fn visit_unit<E: de::Error>(self) -> Result<Self::Value, E> { Ok(None) }
    fn visit_none<E: de::Error>(self) -> Result<Self::Value, E> { Ok(None) }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<Self::Value, E> { Ok(None) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<Self::Value, E> { Ok(None) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<Self::Value, E> { Ok(None) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<Self::Value, E> { Ok(None) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<Self::Value, E> { Ok(None) }
    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<Self::Value, A::Error> {
        while seq.next_element::<IgnoredAny>()?.is_some() {}
        Ok(None)
    }
    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<Self::Value, A::Error> {
        let mut out = HeaderCreditData::default();
        while let Some(key) = map.next_key::<BorrowedStr<'de>>()? {
            match key.0.as_ref() {
                "straplineTextOne" => {
                    let r: Option<RunsContainer<'_>> = map.next_value()?;
                    if let Some(r) = r {
                        out.strapline_runs =
                            r.runs.into_iter().map(OwnedRun::from_borrowed).collect();
                    }
                }
                "subtitle" => {
                    let r: Option<RunsContainer<'_>> = map.next_value()?;
                    if let Some(r) = r {
                        out.subtitle_runs =
                            r.runs.into_iter().map(OwnedRun::from_borrowed).collect();
                    }
                }
                _ => {
                    map.next_value::<IgnoredAny>()?;
                }
            }
        }
        Ok(Some(out))
    }
}

struct SongsDeepSeed<'a, 's> {
    state: &'a mut SongsDeepState<'s>,
}

impl<'de, 'a, 's> DeserializeSeed<'de> for SongsDeepSeed<'a, 's> {
    type Value = ();
    fn deserialize<D: Deserializer<'de>>(self, deserializer: D) -> Result<(), D::Error> {
        deserializer.deserialize_any(self)
    }
}

impl<'de, 'a, 's> Visitor<'de> for SongsDeepSeed<'a, 's> {
    type Value = ();
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("Innertube songs response")
    }
    fn visit_bool<E: de::Error>(self, _: bool) -> Result<(), E> { Ok(()) }
    fn visit_i64<E: de::Error>(self, _: i64) -> Result<(), E> { Ok(()) }
    fn visit_u64<E: de::Error>(self, _: u64) -> Result<(), E> { Ok(()) }
    fn visit_f64<E: de::Error>(self, _: f64) -> Result<(), E> { Ok(()) }
    fn visit_str<E: de::Error>(self, _: &str) -> Result<(), E> { Ok(()) }
    fn visit_unit<E: de::Error>(self) -> Result<(), E> { Ok(()) }
    fn visit_none<E: de::Error>(self) -> Result<(), E> { Ok(()) }

    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<(), A::Error> {
        while seq
            .next_element_seed(SongsDeepSeed { state: self.state })?
            .is_some()
        {}
        Ok(())
    }

    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        while let Some(key) = map.next_key::<BorrowedStr<'de>>()? {
            match key.0.as_ref() {
                "musicResponsiveListItemRenderer" => {
                    if let Some(r) = map.next_value_seed(ResponsiveRendererSeed)? {
                        if let Some(pending) = prepare_responsive_song(&r) {
                            self.state.rows.push(CollectedRow::Responsive(pending));
                        }
                    }
                }
                "musicMultiRowListItemRenderer" => {
                    if let Some(song) =
                        map.next_value_seed(MultiRowRendererSeed { show: self.state.show })?
                    {
                        self.state.rows.push(CollectedRow::MultiRow(song));
                    }
                }
                "musicResponsiveHeaderRenderer" if self.state.responsive_header.is_none() => {
                    self.state.responsive_header = map.next_value_seed(HeaderCreditSeed)?;
                }
                "musicDetailHeaderRenderer" if self.state.detail_header.is_none() => {
                    self.state.detail_header = map.next_value_seed(HeaderCreditSeed)?;
                }
                _ => {
                    map.next_value_seed(SongsDeepSeed { state: self.state })?;
                }
            }
        }
        Ok(())
    }
}

// ============================================================================
// Unit Tests
// ============================================================================

#[cfg(test)]
mod tests {
    use super::*;

    fn decode_u32(buf: &[u8], pos: &mut usize) -> u32 {
        let v = u32::from_le_bytes(buf[*pos..*pos + 4].try_into().unwrap());
        *pos += 4;
        v
    }

    fn decode_str(buf: &[u8], pos: &mut usize) -> String {
        let len = decode_u32(buf, pos) as usize;
        let s = std::str::from_utf8(&buf[*pos..*pos + len]).unwrap().to_owned();
        *pos += len;
        s
    }

    fn decode_opt_str(buf: &[u8], pos: &mut usize) -> Option<String> {
        let len = decode_u32(buf, pos);
        if len == NULL_STR_SENTINEL {
            return None;
        }
        let len = len as usize;
        let s = std::str::from_utf8(&buf[*pos..*pos + len]).unwrap().to_owned();
        *pos += len;
        Some(s)
    }

    #[test]
    fn test_regex_parity_helpers() {
        assert!(contains_video_word("Daily Top Music Videos"));
        assert!(contains_video_word("50 videos"));
        assert!(contains_video_word("Official Video"));
        assert!(!contains_video_word("videogame"));
        assert!(!contains_video_word("myvideo"));

        assert!(is_duration("3:45"));
        assert!(is_duration("12:04"));
        assert!(!is_duration("1:02:03"));
        assert!(!is_duration("45"));

        assert!(is_tally("12.4M plays"));
        assert!(is_tally("13 songs"));
        assert!(is_tally("1 hour, 4 minutes"));
        assert!(is_tally("100 minutes"));
        assert!(is_tally("500K views"));
        assert!(!is_tally("21 Savage"));
        assert!(!is_tally("50 Cent"));

        assert_eq!(episode_runtime("2 hr 43 min").as_deref(), Some("2:43:00"));
        assert_eq!(episode_runtime("45 min 5 sec").as_deref(), Some("45:05"));
        assert_eq!(episode_runtime("no time"), None);
    }

    #[test]
    fn test_parse_home_shelves_rules_and_wire_roundtrip() {
        let sample = r#"{
          "responseContext": { "visitorData": "Cgtabcdef" },
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [{
                "tabRenderer": {
                  "content": {
                    "sectionListRenderer": {
                      "contents": [
                        {
                          "musicCarouselShelfRenderer": {
                            "header": {
                              "musicCarouselShelfBasicHeaderRenderer": {
                                "title": { "runs": [{ "text": "Listen again" }] },
                                "strapline": { "runs": [{ "text": "YOUR FAVORITES" }] }
                              }
                            },
                            "contents": [
                              {
                                "musicTwoRowItemRenderer": {
                                  "title": { "runs": [{ "text": "Midnight City" }] },
                                  "subtitle": { "runs": [{ "text": "Song" }, { "text": " \u2022 " }, { "text": "M83" }] },
                                  "navigationEndpoint": { "browseEndpoint": { "browseId": "MPEDabc12345" } },
                                  "thumbnailRenderer": {
                                    "musicThumbnailRenderer": {
                                      "thumbnail": {
                                        "thumbnails": [
                                          { "url": "https://img/small.jpg", "width": 120, "height": 120 },
                                          { "url": "https://img/large.jpg", "width": 544, "height": 544 }
                                        ]
                                      }
                                    }
                                  }
                                }
                              }
                            ]
                          }
                        },
                        {
                          "musicCarouselShelfRenderer": {
                            "header": {
                              "musicCarouselShelfBasicHeaderRenderer": {
                                "title": { "runs": [{ "text": "Recommended music videos" }] }
                              }
                            },
                            "contents": [
                              {
                                "musicTwoRowItemRenderer": {
                                  "title": { "runs": [{ "text": "Starboy (Official Video)" }] },
                                  "subtitle": { "runs": [{ "text": "The Weeknd" }] },
                                  "aspectRatio": "MUSIC_TWO_ROW_ITEM_THUMBNAIL_ASPECT_RATIO_RECTANGLE_16_9",
                                  "navigationEndpoint": { "watchEndpoint": { "videoId": "vid999" } },
                                  "thumbnailRenderer": {
                                    "musicThumbnailRenderer": {
                                      "thumbnail": {
                                        "thumbnails": [
                                          { "url": "https://img/vid.jpg", "width": 480, "height": 270 }
                                        ]
                                      }
                                    }
                                  }
                                }
                              },
                              {
                                "musicTwoRowItemRenderer": {
                                  "title": { "runs": [{ "text": "Video Compilation" }] },
                                  "subtitle": { "runs": [{ "text": "50 videos" }] },
                                  "navigationEndpoint": { "browseEndpoint": { "browseId": "VLPL12345" } },
                                  "thumbnailRenderer": {
                                    "musicThumbnailRenderer": {
                                      "thumbnail": { "thumbnails": [{ "url": "https://img/comp.jpg", "width": 226, "height": 226 }] }
                                    }
                                  }
                                }
                              }
                            ]
                          }
                        },
                        {
                          "musicCarouselShelfRenderer": {
                            "header": {
                              "musicCarouselShelfBasicHeaderRenderer": {
                                "title": { "runs": [{ "text": "   " }] }
                              }
                            },
                            "contents": [
                              {
                                "musicResponsiveListItemRenderer": {
                                  "navigationEndpoint": {
                                    "browseEndpoint": {
                                      "browseId": "UC_ARTIST_1",
                                      "browseEndpointContextSupportedConfigs": {
                                        "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
                                      }
                                    }
                                  },
                                  "flexColumns": [
                                    { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Daft Punk" }] } } },
                                    { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "4.2M subscribers" }] } } }
                                  ],
                                  "thumbnail": {
                                    "musicThumbnailRenderer": {
                                      "thumbnail": { "thumbnails": [{ "url": "https://img/daft.jpg", "width": 120, "height": 120 }] }
                                    }
                                  }
                                }
                              }
                            ]
                          }
                        },
                        {
                          "continuationItemRenderer": {
                            "continuationEndpoint": {
                              "commandExecutorCommand": {
                                "commands": [
                                  { "continuationCommand": { "token": "CONT_TOKEN_1" } }
                                ]
                              }
                            }
                          }
                        }
                      ]
                    }
                  }
                }
              }]
            }
          }
        }"#.as_bytes();

        assert_eq!(extract_visitor_data(sample).as_deref(), Some("Cgtabcdef"));

        let feed = parse_home(sample).unwrap();
        assert_eq!(feed.continuation.as_deref(), Some("CONT_TOKEN_1"));
        assert_eq!(feed.shelves.len(), 3);

        let s0 = &feed.shelves[0];
        assert_eq!(s0.title, "Listen again");
        assert_eq!(s0.subtitle, "YOUR FAVORITES");
        assert_eq!(s0.layout, ShelfLayout::List);
        assert_eq!(s0.items.len(), 1);
        assert_eq!(s0.items[0].video_id.as_deref(), Some("abc12345"));
        assert_eq!(s0.items[0].browse_id, None);
        assert_eq!(s0.items[0].thumbnail_url.as_deref(), Some("https://img/large.jpg"));
        assert!(!s0.items[0].is_video);

        let s1 = &feed.shelves[1];
        assert_eq!(s1.layout, ShelfLayout::Video);
        assert_eq!(s1.items.len(), 1);
        assert_eq!(s1.items[0].video_id.as_deref(), Some("vid999"));
        assert!(s1.items[0].is_video);

        let s2 = &feed.shelves[2];
        assert_eq!(s2.title, "For you");
        assert_eq!(s2.layout, ShelfLayout::Cards);
        assert_eq!(s2.items.len(), 1);
        assert_eq!(s2.items[0].browse_id.as_deref(), Some("UC_ARTIST_1"));
        assert_eq!(s2.items[0].video_id, None);

        let wire = encode_home_feed(&feed);
        let mut pos = 0;
        assert_eq!(decode_opt_str(&wire, &mut pos).as_deref(), Some("CONT_TOKEN_1"));
        assert_eq!(decode_u32(&wire, &mut pos), 3);
        assert_eq!(decode_str(&wire, &mut pos), "Listen again");
        assert_eq!(decode_str(&wire, &mut pos), "YOUR FAVORITES");
        assert_eq!(decode_opt_str(&wire, &mut pos), None);
        assert_eq!(decode_opt_str(&wire, &mut pos), None);
        assert_eq!(wire[pos], ShelfLayout::List as u8);
    }

    #[test]
    fn test_parse_home_continuation_and_next_continuation_data() {
        let sample = r#"{
          "continuationContents": {
            "sectionListContinuation": {
              "contents": [
                {
                  "musicShelfRenderer": {
                    "title": { "runs": [{ "text": "Quick picks" }] },
                    "contents": [
                      {
                        "musicResponsiveListItemRenderer": {
                          "playlistItemData": { "videoId": "track_1" },
                          "flexColumns": [
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Blinding Lights" }] } } },
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "The Weeknd" }, { "text": " • " }, { "text": "3:20" }] } } }
                          ],
                          "thumbnail": {
                            "musicThumbnailRenderer": {
                              "thumbnail": { "thumbnails": [{ "url": "https://img/bl.jpg", "width": 120, "height": 120 }] }
                            }
                          }
                        }
                      }
                    ]
                  }
                }
              ],
              "continuations": [
                { "nextContinuationData": { "continuation": "NEXT_CONT_2" } }
              ]
            }
          }
        }"#.as_bytes();

        let feed = parse_home_continuation(sample).unwrap();
        assert_eq!(feed.continuation.as_deref(), Some("NEXT_CONT_2"));
        assert_eq!(feed.shelves.len(), 1);
        assert_eq!(feed.shelves[0].title, "Quick picks");
        assert_eq!(feed.shelves[0].layout, ShelfLayout::List);
        assert_eq!(feed.shelves[0].items[0].video_id.as_deref(), Some("track_1"));
        assert_eq!(feed.shelves[0].items[0].subtitle, "The Weeknd");
    }

    #[test]
    fn test_collect_songs_deep_page_credit_history_and_podcast() {
        let sample = r#"{
          "header": {
            "musicResponsiveHeaderRenderer": {
              "straplineTextOne": {
                "runs": [
                  {
                    "text": "Daft Punk",
                    "navigationEndpoint": {
                      "browseEndpoint": {
                        "browseId": "UC_DP",
                        "browseEndpointContextSupportedConfigs": {
                          "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
                        }
                      }
                    }
                  }
                ]
              },
              "subtitle": { "runs": [{ "text": "Album • 2013" }] }
            }
          },
          "contents": {
            "items": [
              {
                "musicResponsiveListItemRenderer": {
                  "playlistItemData": { "videoId": "song_1", "playlistSetVideoId": "SET_1" },
                  "badges": [{ "musicInlineBadgeRenderer": { "icon": { "iconType": "MUSIC_EXPLICIT_BADGE" } } }],
                  "flexColumns": [
                    { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Instant Crush" }] } } },
                    { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "520M plays" }] } } }
                  ],
                  "fixedColumns": [
                    { "musicResponsiveListItemFixedColumnRenderer": { "text": { "runs": [{ "text": "5:37" }] } } }
                  ],
                  "menu": {
                    "menuRenderer": {
                      "items": [
                        {
                          "menuServiceItemRenderer": {
                            "icon": { "iconType": "DELETE" },
                            "serviceEndpoint": { "feedbackEndpoint": { "feedbackToken": "DEL_HIST_1" } }
                          }
                        }
                      ]
                    }
                  }
                }
              },
              {
                "musicMultiRowListItemRenderer": {
                  "onTap": { "watchEndpoint": { "videoId": "ep_1" } },
                  "title": { "runs": [{ "text": "Episode 1" }] },
                  "playbackProgress": {
                    "musicPlaybackProgressRenderer": {
                      "durationText": { "runs": [{ "text": "1 hr 12 min" }] }
                    }
                  }
                }
              }
            ]
          }
        }"#.as_bytes();

        let songs = collect_songs_deep(sample, Some("Lex Fridman Podcast")).unwrap();
        assert_eq!(songs.len(), 2);

        let s0 = &songs[0];
        assert_eq!(s0.video_id, "song_1");
        assert_eq!(s0.title, "Instant Crush");
        assert_eq!(s0.artist, "Daft Punk");
        assert_eq!(s0.artist_id.as_deref(), Some("UC_DP"));
        assert_eq!(s0.duration_text.as_deref(), Some("5:37"));
        assert_eq!(s0.set_video_id.as_deref(), Some("SET_1"));
        assert_eq!(s0.feedback_token.as_deref(), Some("DEL_HIST_1"));
        assert!(s0.is_explicit);
        assert!(!s0.is_video);

        let ep = &songs[1];
        assert_eq!(ep.video_id, "ep_1");
        assert_eq!(ep.artist, "Lex Fridman Podcast");
        assert_eq!(ep.duration_text.as_deref(), Some("1:12:00"));
        assert!(!ep.is_video);
    }
}
