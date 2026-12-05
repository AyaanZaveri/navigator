//! Keyframe previews outside the playback decoder, using AIOStreams/media.
use aiostreams_container::Options;
use aiostreams_thumbs::{Session, Settings, Thumbnail};
use base64::{Engine, engine::general_purpose::STANDARD};
use serde_json::{Value, json};
use std::{
    collections::BTreeMap,
    sync::{Arc, Condvar, Mutex, Weak},
    time::{Duration, Instant},
};

/// Keep the lightweight single-frame decoders warm across brief pauses and
/// control hides. A warm hint after this interval reopens them if they idled out.
const KEEP_DECODERS: Duration = Duration::from_secs(45);
const WARM_AFTER: Duration = Duration::from_secs(35);
/// Time without a new target before the pointer counts as resting. During a
/// scrub, targets arrive every 24 ms and in-flight reads must finish, so the
/// seek bar keeps showing frames along the way.
const REST: Duration = Duration::from_millis(80);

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
    /// Keyframe time of a warm-up render, published as a cached frame only.
    warm: Option<u64>,
    warm_cursor: usize,
    /// Speculative adjacent keyframe times cached silently in ImageServer.
    prefetched: Vec<u64>,
    last_index: Option<usize>,
    direction: isize,
    last_use: Instant,
    /// Keyframe time of the last frame sent to the seek bar.
    shown: Option<u64>,
    /// The newest request and when it came, until the rest check runs.
    armed: Option<(u64, Instant)>,
}
struct Shared {
    state: Mutex<State>,
    session: String,
    emit: Emit,
    images: Option<crate::thumbnail_images::ImageServer>,
    cancel: Option<crate::media_cache::PreviewCancel>,
    /// Wakes the rest check when a target arrives or the source closes.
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
                warm: None,
                warm_cursor: 0,
                prefetched: Vec::new(),
                last_index: None,
                direction: 0,
                last_use: Instant::now(),
                shown: None,
                armed: None,
            }),
        });
        if shared.cancel.is_some() {
            let resting = shared.clone();
            let _ = std::thread::Builder::new()
                .name("preview-rest".into())
                .spawn(move || supersede_after_rest(&resting));
        }
        let opened = shared.clone();
        let _ = std::thread::Builder::new()
            .name("preview-index".into())
            .spawn(move || {
                let options = Options {
                    headers: headers.into_iter().collect(),
                    timeout: Duration::from_secs(4),
                    connect_timeout: Duration::from_secs(3),
                    max_bytes: Some(256 << 20),
                    max_requests: Some(2048),
                    ..Options::default()
                };
                let workers = std::thread::available_parallelism()
                    .map_or(2, |count| count.get().clamp(2, 4));
                let settings = Settings {
                    width: 448,
                    quality: 72,
                    // The image server owns the 512-entry, 16 MiB cache. Keep
                    // a few working JPEGs in the decoder so late fetches cannot
                    // evict its current frame and trigger a duplicate download.
                    cache: if opened.images.is_some() { 4 } else { 96 },
                    workers,
                    keep_decoders: KEEP_DECODERS,
                    // Give the latest target a slot when two older range reads stall.
                    fetches: crate::media_cache::PREVIEW_READ_SLOTS,
                    ..Settings::default()
                };
                let weak = Arc::downgrade(&opened);
                let result = Session::open(&url, options, settings, move |thumbnail| {
                    publish(&weak, thumbnail)
                });
                let mut state = opened.state.lock().unwrap();
                if state.closed {
                    return;
                }
                match result {
                    Ok(decoder) => {
                        state.warm_cursor = decoder.keyframes().entries.len() / 2;
                        state.decoder = Some(decoder);
                    }
                    Err(_) => state.unavailable = true,
                }
                let result = answer(&mut state, &opened);
                // Render one keyframe now: the first hover then finds an open
                // connection, decoder, colour table and image server.
                if state.wanted.is_none() {
                    warm(&mut state);
                }
                drop(state);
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
            warm(&mut state);
        }
    }
    pub fn want(&self, request: u64, position: Option<f64>) {
        let mut state = self.shared.state.lock().unwrap();
        state.last_use = Instant::now();
        state.wanted = position.map(|seconds| Request {
            id: request,
            position: (seconds * 1000.0) as u64,
        });
        state.expected = None;
        // Restart the rest check. Reads for passed targets keep running, so
        // a scrub shows the frames they return.
        if self.shared.cancel.is_some() {
            state.armed = Some((request, Instant::now()));
            self.shared.moved.notify_all();
        }
        let result = answer(&mut state, &self.shared);
        drop(state);
        if let Some((request, image)) = result {
            send(&self.shared, Some(request), image);
        }
    }
}
/// When the pointer rests on a keyframe whose picture is not on screen yet,
/// supersede every other preview read. The target's own read keeps going and
/// gets the whole link, which matters while a high-bitrate title plays on a
/// slow connection. If no worker has the target yet, a freed worker takes it
/// at once. During a scrub, targets arrive every 24 ms, so reads for passed
/// targets keep running and the seek bar shows the frames they return.
fn supersede_after_rest(shared: &Shared) {
    let mut state = shared.state.lock().unwrap();
    loop {
        if state.closed {
            return;
        }
        let Some((request, at)) = state.armed else {
            state = shared.moved.wait(state).unwrap();
            continue;
        };
        let left = REST.saturating_sub(at.elapsed());
        if !left.is_zero() {
            state = shared.moved.wait_timeout(state, left).unwrap().0;
            continue;
        }
        state.armed = None;
        let keep = state.wanted.filter(|wanted| wanted.id == request)
            .zip(state.decoder.as_ref())
            .and_then(|(wanted, decoder)| {
                let keys = decoder.keyframes();
                let target = keys.entries.get(keys.at(wanted.position))?;
                if state.shown == Some(target.time_ms) {
                    return None;
                }
                // Matroska keyframes in one cluster share its offset and its reads.
                let end = keys.entries.iter().map(|key| key.offset).filter(|&offset| offset > target.offset)
                    .min().unwrap_or(u64::MAX);
                Some(target.offset..end)
            });
        if let (Some(keep), Some(cancel)) = (keep, &shared.cancel) {
            cancel.cancel_except(keep);
        }
    }
}
/// Renders a keyframe the session has not cached, spread across the title.
fn warm(state: &mut State) {
    let Some(decoder) = state.decoder.as_ref() else { return };
    let count = decoder.keyframes().entries.len();
    for _ in 0..3.min(count) {
        let index = state.warm_cursor % count;
        state.warm_cursor = index + count / 7 + 1;
        let time = decoder.keyframes().entries[index].time_ms;
        if decoder.want(time, None).is_none() {
            state.warm = Some(time);
            state.last_use = Instant::now();
            return;
        }
    }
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
/// Speculatively fetches one adjacent keyframe in the scrub direction into
/// ImageServer while the decoder is otherwise idle, without emitting events.
fn prefetch_adjacent(state: &mut State, shared: &Shared, current_index: usize) {
    if state.direction == 0 {
        return;
    }
    let Some(decoder) = state.decoder.as_ref() else {
        return;
    };
    let Some(next_index) = current_index.checked_add_signed(state.direction) else {
        return;
    };
    let Some(entry) = decoder.keyframes().entries.get(next_index) else {
        return;
    };
    let time = entry.time_ms;
    if state.prefetched.contains(&time)
        || shared
            .images
            .as_ref()
            .is_some_and(|images| images.cached(time).is_some())
    {
        return;
    }
    if let Some(image) = decoder.want(time, None) {
        let _ = picture(shared, &image);
    } else {
        if state.prefetched.len() >= 4 {
            state.prefetched.remove(0);
        }
        state.prefetched.push(time);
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
    let (wanted, current, warmed, prefetched, next_prefetch) = {
        let mut state = shared.state.lock().unwrap();
        if state.closed {
            return;
        }
        state.last_use = Instant::now();
        let warmed = state.warm.take_if(|time| *time == image.time_ms).is_some();
        let prefetched = state
            .prefetched
            .iter()
            .position(|time| *time == image.time_ms)
            .map(|idx| state.prefetched.remove(idx))
            .is_some();
        let current = state.expected == Some(image.time_ms);
        let next_prefetch = (current && state.wanted.is_some())
            .then(|| state.decoder.as_ref().map(|d| d.keyframes().at(image.time_ms)))
            .flatten();
        (state.wanted, current, warmed, prefetched, next_prefetch)
    };
    // Retain useful completed work even when the pointer has moved on.
    let pic = picture(&shared, &image);
    if let Some(idx) = next_prefetch {
        let mut state = shared.state.lock().unwrap();
        if !state.closed && state.expected == Some(image.time_ms) && state.wanted.is_some() {
            prefetch_adjacent(&mut state, &shared, idx);
        }
    }
    if prefetched && !current {
        return;
    }
    if let Some(wanted) = wanted {
        send(&shared, current.then_some(wanted), Some(pic));
    } else if warmed {
        // The frontend fetches and caches it, which warms its image path too.
        send(&shared, None, Some(pic));
    }
}
fn send(shared: &Shared, request: Option<Request>, image: Option<Picture>) {
    let range = image.as_ref().and_then(|(time, _)| {
        let mut state = shared.state.lock().unwrap();
        state.shown = Some(*time);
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
