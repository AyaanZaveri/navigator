//! Keyframe previews outside the playback decoder, using AIOStreams/media.
use aiostreams_container::Options;
use aiostreams_thumbs::{Session, Settings, Thumbnail};
use base64::{Engine, engine::general_purpose::STANDARD};
use serde_json::{Value, json};
use std::{
    collections::{BTreeMap, HashSet},
    sync::{Arc, Condvar, Mutex, Weak},
    time::{Duration, Instant},
};

/// Keep the lightweight single-frame decoders warm across brief pauses and
/// control hides. A warm hint after this interval reopens them if they idled out.
const KEEP_DECODERS: Duration = Duration::from_secs(45);
const WARM_AFTER: Duration = Duration::from_secs(35);
/// Keyframes on each side of the target whose reads a new target keeps.
const NEAR_KEYFRAMES: usize = 3;
/// After the pointer leaves the seek bar, the background grid waits this long,
/// because people often come back to the bar at once.
const HOVER_GRACE: Duration = Duration::from_millis(1500);
/// Background frames per title: about 320 MB, or 0.4% of a 90 GB 4K remux.
const GRID_LIMIT: usize = 320;
/// Playback must have this much buffered before the grid fetches a frame,
/// and much more while the playback reader still downloads.
const GRID_AHEAD: f64 = 10.0;
const GRID_AHEAD_BUSY: f64 = 30.0;
/// The background grid, as (radius around the playhead, spacing), in the order
/// to fetch. People most often look a little behind or ahead of the playhead,
/// so it is dense there first. Then it spreads across the title, coarse first,
/// so every part of the title soon has a frame nearby.
const GRID_TIERS: &[(Option<u64>, u64)] = &[
    (Some(120_000), 10_000),
    (None, 300_000),
    (Some(600_000), 30_000),
    (None, 120_000),
    (None, 60_000),
    (None, 30_000),
];

type Emit = Arc<dyn Fn(Value) + Send + Sync>;
#[derive(Clone, Copy)]
struct Request {
    id: u64,
    position: u64,
}
struct State {
    decoder: Option<Session>,
    wanted: Option<Request>,
    expected: Option<u64>,
    closed: bool,
    unavailable: bool,
    last_index: Option<usize>,
    direction: isize,
    last_use: Instant,
    /// The last time the pointer asked for a frame or left the bar.
    hovered: Instant,
    playhead_ms: u64,
    /// Playback has enough buffered for the grid to fetch.
    room: bool,
    /// One grid frame may fetch without room: at open and on a warm hint, so
    /// the first hover finds an open connection, decoder and image server.
    boost: bool,
    /// Keyframes the grid fetched or is fetching, and the one in flight.
    tried: HashSet<usize>,
    filling: Option<usize>,
}
struct Shared {
    state: Mutex<State>,
    session: String,
    emit: Emit,
    images: Option<crate::thumbnail_images::ImageServer>,
    cancel: Option<crate::media_cache::PreviewCancel>,
    /// Wakes the grid when a frame arrives, the pointer leaves, playback has
    /// room, or the source closes.
    moved: Condvar,
}

/// Dropping a source cancels publication, even if a bounded HTTP read is finishing.
pub struct Previews {
    shared: Arc<Shared>,
}
impl Previews {
    pub fn new(
        session: String,
        url: String,
        headers: BTreeMap<String, String>,
        emit: Emit,
        cancel: Option<crate::media_cache::PreviewCancel>,
    ) -> Self {
        let mut token = [0_u8; 16];
        let images = getrandom::getrandom(&mut token).ok().and_then(|_| {
            crate::thumbnail_images::ImageServer::start(
                token.iter().map(|b| format!("{b:02x}")).collect(),
            )
            .ok()
        });
        let now = Instant::now();
        let shared = Arc::new(Shared {
            session,
            emit,
            images,
            cancel,
            moved: Condvar::new(),
            state: Mutex::new(State {
                decoder: None,
                wanted: None,
                expected: None,
                closed: false,
                unavailable: false,
                last_index: None,
                direction: 0,
                last_use: now,
                hovered: now.checked_sub(HOVER_GRACE).unwrap_or(now),
                playhead_ms: 0,
                room: false,
                boost: true,
                tried: HashSet::new(),
                filling: None,
            }),
        });
        let grid = shared.clone();
        let _ = std::thread::Builder::new()
            .name("preview-grid".into())
            .spawn(move || fill_grid(&grid));
        let opened = shared.clone();
        let _ = std::thread::Builder::new()
            .name("preview-index".into())
            .spawn(move || {
                let options = Options {
                    headers: headers.into_iter().collect(),
                    timeout: Duration::from_secs(4),
                    connect_timeout: Duration::from_secs(3),
                    max_bytes: Some(512 << 20),
                    max_requests: Some(4096),
                    ..Options::default()
                };
                let workers = std::thread::available_parallelism()
                    .map_or(2, |count| count.get().clamp(2, 4));
                let settings = Settings {
                    width: 448,
                    quality: 72,
                    // The image server owns the frame cache. Keep a few
                    // working JPEGs in the decoder so late fetches cannot
                    // evict its current frame and trigger a duplicate download.
                    cache: if opened.images.is_some() { 4 } else { 96 },
                    workers,
                    keep_decoders: KEEP_DECODERS,
                    // Give the latest target a slot when older range reads stall.
                    fetches: crate::media_cache::PREVIEW_READ_SLOTS,
                    ..Settings::default()
                };
                let weak = Arc::downgrade(&opened);
                let result = Session::open(&url, options, settings, move |thumbnail, _| {
                    publish(&weak, thumbnail)
                });
                let mut state = opened.state.lock().unwrap();
                if state.closed {
                    return;
                }
                match result {
                    Ok(decoder) => state.decoder = Some(decoder),
                    Err(_) => state.unavailable = true,
                }
                let result = answer(&mut state, &opened);
                drop(state);
                opened.moved.notify_all();
                if let Some((request, image)) = result {
                    send(&opened, Some(request), image);
                }
            });
        Self { shared }
    }

    pub fn session(&self) -> &str {
        &self.shared.session
    }
    /// Reopens decoders that idled out, without disturbing a hover.
    pub fn warm(&self) {
        let mut state = self.shared.state.lock().unwrap();
        if state.wanted.is_none() && state.last_use.elapsed() >= WARM_AFTER {
            state.boost = true;
            self.shared.moved.notify_all();
        }
    }
    /// The playhead, the seconds buffered ahead of it, whether the playback
    /// reader is idle because its cache is full, and whether playback stalled.
    pub fn playback(&self, position: f64, ahead: f64, idle: bool, stalled: bool) {
        let room = !stalled && ahead >= GRID_AHEAD && (idle || ahead >= GRID_AHEAD_BUSY);
        let mut state = self.shared.state.lock().unwrap();
        if position.is_finite() && position >= 0.0 {
            state.playhead_ms = (position * 1000.0) as u64;
        }
        if std::mem::replace(&mut state.room, room) != room {
            if trace() {
                eprintln!("PREVIEW_TRACE grid room={room} ahead={ahead:.1} idle={idle} stalled={stalled}");
            }
            if room {
                self.shared.moved.notify_all();
            }
        }
    }
    pub fn want(&self, request: u64, position: Option<f64>) {
        let mut state = self.shared.state.lock().unwrap();
        let now = Instant::now();
        state.last_use = now;
        state.hovered = now;
        state.wanted = position.map(|seconds| Request {
            id: request,
            position: (seconds * 1000.0) as u64,
        });
        state.expected = None;
        if state.wanted.is_some() {
            // The pointer has the link now. A grid frame not started yet waits,
            // and one in flight is tried again later if a new target supersedes it.
            if let Some(index) = state.filling.take() {
                state.tried.remove(&index);
            }
            if let Some(decoder) = &state.decoder {
                decoder.fill(None);
            }
        }
        let result = answer(&mut state, &self.shared);
        drop(state);
        self.shared.moved.notify_all();
        if let Some((request, image)) = result {
            send(&self.shared, Some(request), image);
        }
    }
}
/// Fetches the background grid, one keyframe at a time, while nobody hovers
/// and playback has room. A frame fetched before the hover is the only kind
/// that can appear at once: on a slow link, a 4K keyframe takes about half a
/// second to arrive.
fn fill_grid(shared: &Shared) {
    let mut state = shared.state.lock().unwrap();
    loop {
        if state.closed {
            return;
        }
        let next = grid_next(&mut state, shared);
        let wait = match next {
            Some(time) => {
                if trace() {
                    eprintln!("PREVIEW_TRACE grid fetch key={time}ms frames={} room={} boost={}", state.tried.len(), state.room, state.boost);
                }
                state.boost = false;
                state.last_use = Instant::now();
                if let Some(decoder) = &state.decoder {
                    decoder.fill(Some(time));
                }
                Duration::from_millis(250)
            }
            None => Duration::from_millis(500),
        };
        state = shared.moved.wait_timeout(state, wait).unwrap().0;
    }
}
fn trace() -> bool {
    std::env::var_os("NAVIGATOR_PREVIEW_TRACE").is_some_and(|value| value == "1")
}
/// The next grid keyframe to fetch, if the grid may fetch now.
fn grid_next(state: &mut State, shared: &Shared) -> Option<u64> {
    let decoder = state.decoder.as_ref()?;
    if decoder.filling() {
        return None;
    }
    // The last grid frame finished or failed.
    state.filling = None;
    let resting = state.wanted.is_none() && state.hovered.elapsed() >= HOVER_GRACE;
    if !resting || !(state.room || state.boost) || state.tried.len() >= GRID_LIMIT {
        return None;
    }
    let keys = decoder.keyframes();
    let cached = |time: u64| shared.images.as_ref().is_some_and(|images| images.cached(time).is_some());
    let index = grid_order(keys.duration_ms, state.playhead_ms, |ms| keys.at(ms))
        .into_iter()
        .find(|index| !state.tried.contains(index) && keys.entries.get(*index).is_some_and(|key| !cached(key.time_ms)))?;
    state.tried.insert(index);
    state.filling = Some(index);
    Some(keys.entries[index].time_ms)
}
/// Keyframe indices of the background grid, in the order to fetch them.
fn grid_order(duration_ms: u64, playhead_ms: u64, at: impl Fn(u64) -> usize) -> Vec<usize> {
    let last = duration_ms.saturating_sub(1);
    let playhead = playhead_ms.min(last);
    let mut seen = HashSet::new();
    let mut order = Vec::new();
    for &(radius, step) in GRID_TIERS {
        let (low, high) = match radius {
            Some(radius) => (playhead.saturating_sub(radius), playhead.saturating_add(radius).min(last)),
            None => (0, last),
        };
        let mut times: Vec<u64> = (low.div_ceil(step)..=high / step).map(|k| k * step).collect();
        // Nearest first; ahead of the playhead before behind it at equal distance.
        times.sort_by_key(|&time| (time.abs_diff(playhead), time < playhead));
        for time in times {
            let index = at(time);
            if seen.insert(index) {
                order.push(index);
            }
        }
    }
    order
}
type Picture = (u64, String);
fn picture(shared: &Shared, image: &Thumbnail) -> Picture {
    let src = shared
        .images
        .as_ref()
        .and_then(|images| {
            images
                .cached(image.time_ms)
                .or_else(|| images.insert(image.time_ms, &image.jpeg))
        })
        .unwrap_or_else(|| format!("data:image/jpeg;base64,{}", STANDARD.encode(&image.jpeg)));
    (image.time_ms, src)
}
/// Fetches the next keyframe in the scrub direction once the link is idle.
fn prefetch_adjacent(state: &State, shared: &Shared, current_index: usize) {
    if state.direction == 0 {
        return;
    }
    let Some(decoder) = state.decoder.as_ref() else {
        return;
    };
    let Some(entry) = current_index
        .checked_add_signed(state.direction)
        .and_then(|next| decoder.keyframes().entries.get(next))
    else {
        return;
    };
    if !shared.images.as_ref().is_some_and(|images| images.cached(entry.time_ms).is_some()) {
        decoder.fill(Some(entry.time_ms));
    }
}
fn answer(state: &mut State, shared: &Shared) -> Option<(Request, Option<Picture>)> {
    let wanted = state.wanted?;
    if state.unavailable {
        return Some((wanted, None));
    }
    let decoder = state.decoder.as_ref()?;
    let index = decoder.keyframes().at(wanted.position);
    let time = decoder.keyframes().entries.get(index)?.time_ms;
    let moved = state.last_index != Some(index);
    if let Some(prev) = state.last_index
        && prev != index
    {
        // Only engage directional lookahead during contiguous scrubbing
        // (1 to 3 keyframes apart), not on random jumps across the timeline.
        if index.abs_diff(prev) <= 3 {
            state.direction = if index > prev { 1 } else { -1 };
        } else {
            state.direction = 0;
        }
    }
    state.last_index = Some(index);
    state.expected = Some(time);
    if let Some(src) = shared
        .images
        .as_ref()
        .and_then(|images| images.cached(time))
    {
        prefetch_adjacent(state, shared, index);
        return Some((wanted, Some((time, src))));
    }
    // The newest target takes the link from reads less than half done.
    // Reads more than half done finish soon, and their frames show on the
    // way. Reads within a few keyframes of the target keep going: a person
    // scrubbing slowly through one scene looks at each of those frames.
    if moved && let Some(cancel) = &shared.cancel {
        let keys = &decoder.keyframes().entries;
        let low = keys[index.saturating_sub(NEAR_KEYFRAMES)].offset;
        let last = keys[(index + NEAR_KEYFRAMES).min(keys.len() - 1)].offset;
        // Matroska keyframes in one cluster share its offset.
        let high = keys.iter().map(|key| key.offset).filter(|&offset| offset > last).min().unwrap_or(u64::MAX);
        cancel.supersede(low..high);
    }
    let decoder = state.decoder.as_ref()?;
    decoder.want(wanted.position, None).map(|image| {
        let pic = picture(shared, &image);
        prefetch_adjacent(state, shared, index);
        (wanted, Some(pic))
    })
}
fn publish(weak: &Weak<Shared>, image: Arc<Thumbnail>) {
    let Some(shared) = weak.upgrade() else {
        return;
    };
    // Keep every frame: a grid frame, a passed target and a neighbour all
    // answer a later hover at once.
    let pic = picture(&shared, &image);
    let wanted = {
        let mut state = shared.state.lock().unwrap();
        if state.closed {
            return;
        }
        state.last_use = Instant::now();
        let current = state.expected == Some(image.time_ms);
        let wanted = state.wanted.filter(|_| current);
        if wanted.is_some()
            && let Some(index) = state.decoder.as_ref().map(|decoder| decoder.keyframes().at(image.time_ms))
        {
            prefetch_adjacent(&state, &shared, index);
        }
        wanted
    };
    shared.moved.notify_all();
    // The frontend caches every frame. During a hover, it shows a frame that
    // is closer to the pointer than the one on screen.
    send(&shared, wanted, Some(pic));
}
fn send(shared: &Shared, request: Option<Request>, image: Option<Picture>) {
    let range = image.as_ref().and_then(|(time, _)| {
        let state = shared.state.lock().unwrap();
        let keys = state.decoder.as_ref()?.keyframes();
        let index = keys.at(*time);
        let start = keys.entries.get(index)?.time_ms;
        let end = keys
            .entries
            .get(index + 1)
            .map_or(keys.duration_ms, |entry| entry.time_ms);
        (*time == start && end > start)
            .then(|| json!({"start": start as f64 / 1000.0, "end": end as f64 / 1000.0}))
    });
    let (at, src) = image.map_or((None, None), |(time, src)| {
        (Some(time as f64 / 1000.0), Some(src))
    });
    if let Some(request) = request {
        (shared.emit)(
            json!({"type":"thumbnail", "session":shared.session, "request":request.id, "src":src, "position":at, "range":range}),
        );
    } else {
        (shared.emit)(
            json!({"type":"thumbnail-frame", "session":shared.session, "src":src, "position":at, "range":range}),
        );
    }
}
impl Drop for Previews {
    fn drop(&mut self) {
        let mut state = self.shared.state.lock().unwrap();
        state.closed = true;
        state.wanted = None;
        state.decoder = None;
        self.shared.moved.notify_all();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{path::PathBuf, sync::mpsc, time::Instant};

    #[test]
    fn grid_fills_near_the_playhead_first_then_the_whole_title() {
        // A two-hour title with a keyframe every 5 seconds.
        let duration = 7_200_000;
        let at = |ms: u64| (ms.min(duration - 1) / 5_000) as usize;
        let order = grid_order(duration, 1_800_000, at);
        let seconds: Vec<u64> = order.iter().map(|&index| index as u64 * 5).collect();
        assert_eq!(&seconds[..5], [1800, 1810, 1790, 1820, 1780], "Nearest first, ahead before behind");
        assert!(seconds[..25].iter().all(|second| second.abs_diff(1800) <= 120), "Two minutes either side come first");
        assert!(seconds[25..48].iter().all(|second| second % 300 == 0), "Then the whole title every five minutes");
        assert_eq!(seconds[25..48].len(), 23);
        let unique: HashSet<_> = order.iter().collect();
        assert_eq!(unique.len(), order.len(), "Each keyframe once");
        assert!(order.len() <= GRID_LIMIT, "The grid fits its limit: {}", order.len());
        assert!(seconds.iter().all(|second| *second < 7_200));
        // Every point of the title has a grid frame within 15 seconds.
        let mut sorted = seconds.clone();
        sorted.sort_unstable();
        assert!(sorted.windows(2).all(|pair| pair[1] - pair[0] <= 30));
        // At the start of a title, the grid still begins at the playhead.
        assert_eq!(grid_order(duration, 0, at)[..3], [0, 2, 4]);
    }

    #[test]
    #[ignore = "generated synthetic MKV fixture and pinned libmpv required"]
    fn headless_slow_index_keeps_keyframe_previews() {
        let library = PathBuf::from(std::env::var("NAVIGATOR_TEST_LIBMPV").unwrap());
        let _mpv = crate::mpv::Mpv::new(&library, &[("config", "no"), ("vo", "null"), ("ao", "null"), ("idle", "yes"), ("terminal", "no")]).unwrap();
        aiostreams_thumbs::library_dirs(vec![library.parent().unwrap().to_path_buf()]);
        let directory = PathBuf::from(std::env::var("NAVIGATOR_TEST_PREVIEW_DIR").unwrap());
        let origin = crate::media_cache::tests::Origin::new_typed(std::fs::read(directory.join("avc-stereo.mkv")).unwrap(), "video/x-matroska");
        // Delay the first body read beyond the removed 1.5-second deadline,
        // but within the original decoder's network timeout.
        origin.mode.store(6, std::sync::atomic::Ordering::SeqCst);
        let (send, inbox) = mpsc::channel();
        let previews = Previews::new("slow-index".into(), origin.url.replace("/video.mp4", "/video.mkv"), BTreeMap::new(), Arc::new(move |value| { let _ = send.send(value); }), None);
        let started = Instant::now();
        for (request, target) in [(1, 18.0), (2, 5.0)] {
            previews.want(request, Some(target));
            let reply = inbox.recv_timeout(Duration::from_secs(6)).expect("A slow index read must not disable keyframe extraction");
            assert_eq!(reply["request"], request);
            assert!(reply["src"].is_string());
            assert_eq!(reply["range"]["start"], reply["position"]);
            assert!(reply["range"]["end"].as_f64().is_some_and(|end| end > target));
            if request == 1 { assert!(started.elapsed() >= Duration::from_millis(1500)); }
        }
    }

    #[test]
    #[ignore = "set NAVIGATOR_TEST_LIBMPV and NAVIGATOR_TEST_HDR_DIR"]
    fn hdr_keyframe_preview_cache_and_cancellation() {
        let library = PathBuf::from(std::env::var("NAVIGATOR_TEST_LIBMPV").unwrap());
        aiostreams_thumbs::library_dirs(vec![library.parent().unwrap().to_path_buf()]);
        let directory = PathBuf::from(std::env::var("NAVIGATOR_TEST_HDR_DIR").unwrap());
        for file in ["pq", "hlg", "sdr"] {
            let (send, inbox) = mpsc::channel();
            let started = Instant::now();
            let previews = Previews::new(
                "preview-test".into(),
                directory
                    .join(format!("{file}.mkv"))
                    .to_string_lossy()
                    .into_owned(),
                BTreeMap::new(),
                Arc::new(move |value| {
                    let _ = send.send(value);
                }),
                None,
            );
            previews.want(1, Some(0.5));
            previews.want(2, Some(1.0));
            let first = loop {
                let value = inbox
                    .recv_timeout(Duration::from_secs(8))
                    .expect("A real HDR/SDR keyframe must decode");
                if value["request"] == 2 {
                    break value;
                }
            };
            let src = first["src"].as_str().expect("Preview must contain a JPEG");
            let bytes = if let Some(data) = src.strip_prefix("data:image/jpeg;base64,") {
                STANDARD.decode(data).unwrap()
            } else {
                ureq::get(src)
                    .call()
                    .unwrap()
                    .body_mut()
                    .read_to_vec()
                    .unwrap()
            };
            assert!(
                bytes.starts_with(&[0xff, 0xd8, 0xff]),
                "Native preview must be a real encoded JPEG"
            );
            println!(
                "{file} first preview: {:?}, {} bytes",
                started.elapsed(),
                bytes.len()
            );
            let cached = Instant::now();
            previews.want(3, Some(1.0));
            let repeat = inbox.recv_timeout(Duration::from_secs(1)).unwrap();
            assert_eq!(repeat["src"], first["src"]);
            assert_eq!(repeat["request"], 3);
            println!("{file} cached preview: {:?}", cached.elapsed());
            previews.want(4, None);
            assert!(
                inbox.recv_timeout(Duration::from_millis(40)).is_err(),
                "Cancelled previews must not publish"
            );
        }
    }
}
