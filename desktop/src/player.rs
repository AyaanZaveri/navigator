use crate::mpv::{Event, Kind, Mpv};
use crate::protocol::{Command, TrackKind};
use serde_json::{Value, json};
use std::collections::{BTreeMap, HashMap};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, mpsc};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

const PROPERTIES: &[(&str, Kind)] = &[
    ("time-pos", Kind::Double),
    ("duration", Kind::Double),
    ("pause", Kind::Flag),
    ("volume", Kind::Double),
    ("mute", Kind::Flag),
    ("speed", Kind::Double),
    ("paused-for-cache", Kind::Flag),
    ("seeking", Kind::Flag),
    ("demuxer-cache-time", Kind::Double),
    ("demuxer-cache-state", Kind::Json),
    ("track-list", Kind::Json),
    ("chapter-list", Kind::Json),
    ("sub-text", Kind::String),
    ("video-params/w", Kind::Double),
    ("video-params/h", Kind::Double),
    ("video-params/gamma", Kind::String),
    ("video-params/primaries", Kind::String),
    ("frame-drop-count", Kind::Double),
    ("decoder-frame-drop-count", Kind::Double),
];

/// mpv inserts scaletempo2 when speed leaves 1x and removes it on return. Each
/// change reopens the audio output and stalls playback for ~85ms, so hold-to-2x
/// stuttered on press and release. Keeping the filter in place makes speed
/// changes seamless; it is a bit-exact passthrough at 1x. The format stage keeps
/// its planar float output packed, which CoreAudio rejects otherwise, and
/// preserves the source channel layout.
pub(crate) const AUDIO_FILTERS: &str = "scaletempo2,format=format=float";

// Bitmap codecs have no `sub-text`: let mpv composite their original images.
// Text codecs keep using the shared React subtitle renderer.
fn bitmap_subtitles_selected(tracks: &Value) -> bool {
    tracks.as_array().is_some_and(|tracks| tracks.iter().any(|track| {
        track["type"] == "sub" && track["selected"] == true
            && matches!(track["codec"].as_str(), Some("hdmv_pgs_subtitle" | "dvd_subtitle" | "dvb_subtitle" | "xsub"))
    }))
}

fn sync_subtitle_visibility(mpv: &Mpv, delay: f64) -> Result<Value, String> {
    let tracks = mpv.get_property("track-list", Kind::Json).unwrap_or(json!([]));
    mpv.set_property("sub-visibility", if bitmap_subtitles_selected(&tracks) { "yes" } else { "no" })?;
    let applied_delay = if bitmap_subtitles_selected(&tracks) { 0.0 } else { delay };
    mpv.set_property("sub-delay", &applied_delay.to_string())?;
    Ok(tracks)
}

fn video_colour(mpv: &Mpv) -> (Option<String>, Option<String>) {
    let text = |name| {
        mpv.get_property(name, Kind::String)
            .and_then(|value| value.as_str().map(str::to_owned))
    };
    (text("video-params/gamma"), text("video-params/primaries"))
}

/// Every sender wakes the native event wait, including direct IPC/smoke senders.
#[derive(Clone)]
pub struct PlayerRequests {
    sender: mpsc::Sender<Command>,
    mpv: Arc<Mpv>,
}
impl PlayerRequests {
    pub fn send(&self, command: Command) -> Result<(), mpsc::SendError<Command>> {
        let result = self.sender.send(command);
        if result.is_ok() { self.mpv.wakeup(); }
        result
    }
}

fn event_wait(dirty: bool, elapsed: Duration, batch: usize) -> f64 {
    if batch == 32 { return 0.0; } // More queued commands may outlive a coalesced wakeup.
    if dirty {
        let remaining = Duration::from_millis(250).saturating_sub(elapsed);
        // Windows may truncate fractional milliseconds in the native wait.
        // Round up with one guard millisecond: native timers can return
        // just before the deadline. State delivery remains within 2 ms of it.
        if remaining.is_zero() { 0.0 } else { ((remaining.as_secs_f64() * 1000.0).ceil() + 1.0) / 1000.0 }
    }
    else { -1.0 } // mpv events, requests and shutdown explicitly wake this wait.
}

/// All blocking client calls run here, away from the render API's UI thread.
pub struct Player {
    pub mpv: Arc<Mpv>,
    requests: PlayerRequests,
    quit: Arc<AtomicBool>,
    worker: Option<JoinHandle<()>>,
    #[cfg(test)]
    idle_wakes: Arc<std::sync::atomic::AtomicU64>,
    #[cfg(windows)]
    glass: crate::glass::Sampler,
}

impl Player {
    pub fn start(
        mpv: Arc<Mpv>,
        emit: impl Fn(Value) + Send + Sync + 'static,
        colour: impl Fn(Option<String>, Option<String>) + Send + 'static,
    ) -> Result<Self, String> {
        // Read once per player. Direct mode keeps the original URL and headers
        // for both mpv and the separate preview decoder, without a local relay.
        let source_setting = std::env::var("NAVIGATOR_PLAYBACK_SOURCE").ok();
        let source_mode = crate::media_cache::PlaybackSourceMode::from_setting(source_setting.as_deref());
        log::debug!("playback source mode: {source_mode:?}");
        // Text cues are drawn by React. Bitmap track selection enables native drawing.
        mpv.set_property("sub-visibility", "no")?;
        let emit = Arc::new(emit);
        for (id, (name, kind)) in PROPERTIES.iter().enumerate() {
            mpv.observe(name, *kind, id as u64)?;
        }
        mpv.request_log_messages("warn")?;
        let (sender, inbox) = mpsc::channel();
        let requests = PlayerRequests { sender, mpv: mpv.clone() };
        let quit = Arc::new(AtomicBool::new(false));
        #[cfg(windows)]
        let glass = crate::glass::Sampler::start(emit.clone(), quit.clone())?;
        #[cfg(windows)]
        let glass_control = glass.control.clone();
        let (client, stopped) = (mpv.clone(), quit.clone());
        #[cfg(test)]
        let idle_wakes = Arc::new(std::sync::atomic::AtomicU64::new(0));
        #[cfg(test)]
        let worker_idle_wakes = idle_wakes.clone();
        let worker = std::thread::Builder::new().name("navigator-mpv".into()).spawn(move || {
            let mut wake_lock = crate::wake_lock::WakeLock::default();
            let mut wake_file_open = false;
            let mut session = String::new();
            let mut desired = String::new();
            let mut subtitle_delay = 0.0;
            let mut audio_delay = 0.0;
            let mut entries = HashMap::<i64, String>::new();
            let mut playing_id = -1;
            let mut last_colour = (None, None);
            let mut previews: Option<crate::thumbnails::Previews> = None;
            let mut preview_source = None;
            let mut media_source: Option<crate::media_cache::MediaSource> = None;
            let mut retired_media = Vec::new();
            let mut direct_source: Option<(String, String, BTreeMap<String, String>, f64)> = None;
            let mut pending_preview = None;
            let mut load_started = None;
            let mut first_ready_logged = false;
            let mut state = json!({"position":0.0,"duration":0.0,"paused":true,"volume":1.0,"muted":false,"rate":1.0,"buffering":false,"seeking":false,"buffered":0.0,"bufferedRanges":[],"width":0,"height":0});
            let mut dirty = false;
            let mut last = Instant::now();
            while !stopped.load(Ordering::Relaxed) {
                let mut batch = 0;
                for command in inbox.try_iter().take(32) {
                    batch += 1;
                    // Prepares a later load's relay off this thread. A shared-cache
                    // load of the same URL adopts it; direct mode has no relay.
                    if let Command::StreamWarm { url, headers, bytes, start_position } = command {
                        if source_mode == crate::media_cache::PlaybackSourceMode::SharedCache {
                            let _ = std::thread::Builder::new().name("media-warm-start".into())
                                .spawn(move || crate::media_cache::MediaSource::warm(&url, &headers, bytes, start_position));
                        }
                        continue;
                    }
                    let target = match &command {
                        Command::Load { session, .. } | Command::Play { session } | Command::Pause { session }
                        | Command::Seek { session, .. } | Command::Volume { session, .. } | Command::Muted { session, .. }
                        | Command::SubtitleDelay { session, .. } | Command::AudioDelay { session, .. } | Command::Rate { session, .. } | Command::Track { session, .. } | Command::Stop { session } | Command::Thumbnail { session, .. } | Command::PreviewWarm { session } | Command::VideoFit { session, .. } | Command::Glass { session, .. } => session,
                        Command::MediaMetadata { .. } | Command::UpdateStatus {} | Command::UpdateCheck { .. } | Command::UpdateAutomatic { .. } | Command::WindowControlsVisible { .. } | Command::Fullscreen { .. } | Command::WindowDrag { .. } | Command::WindowControl { .. } | Command::AppReady { .. } | Command::ClientStage { .. } | Command::GlassConsumed { .. } | Command::NativeHdrPeak { .. } | Command::NativeEngine { .. } | Command::StreamWarm { .. } | Command::OpenExternal { .. } => continue,
                    };
                    if !matches!(command, Command::Load { .. }) && target != &desired { continue; }
                    let target = target.clone();
                    let result = match command {
                        Command::Load { session: next, url, headers, start_position } => {
                            subtitle_delay = 0.0;
                            let _ = client.set_property("sub-delay", "0");
                            audio_delay = 0.0;
                            let _ = client.set_property("audio-delay", "0");
                            wake_file_open = false;
                            load_started = Some(Instant::now());
                            first_ready_logged = false;
                            log::debug!("playback load received");
                            desired = next.clone();
                            #[cfg(windows)]
                            glass_control.source(next.clone());
                            previews = None;
                            pending_preview = None;
                            // Each load gets a new random local source; credentials and bytes
                            // are never shared across titles/accounts or exposed to the page.
                            // Keep the previous reader alive until mpv has stopped that
                            // file; closing it before loadfile can truncate a packet.
                            if let Some(previous) = media_source.take() { retired_media.push(previous); }
                            media_source = crate::media_cache::MediaSource::for_playback(&url, &headers, source_mode);
                            let playback_url = media_source.as_ref().map_or_else(|| url.clone(), |source| source.playback_url());
                            let preview_url = media_source.as_ref().map_or_else(|| url.clone(), |source| source.preview_url());
                            let preview_headers = if media_source.is_some() { BTreeMap::new() } else { headers.clone() };
                            preview_source = Some((next.clone(), preview_url, preview_headers));
                            // mpv's %length% syntax quotes commas and arbitrary header values.
                            let fields = headers.iter().map(|(name, value)| {
                                let field = format!("{name}: {value}");
                                format!("%{}%{field}", field.len())
                            }).collect::<Vec<_>>().join(",");
                            // Per-file options are applied before the initial decode, not
                            // via a second seek after FILE_LOADED. The -1 index precedes
                            // options since mpv 0.38. `none` resets a fresh load without
                            // asking the demuxer for an unnecessary seek to zero.
                            let options = if start_position > 0.0 {
                                format!("start=+{start_position},hr-seek=yes")
                            } else {
                                "start=none".into()
                            };
                            direct_source = media_source.as_ref().map(|_| (url.clone(), fields.clone(), headers.clone(), start_position));
                            // Credentials/Origin belong on the upstream request, not the
                            // private loopback endpoint. The source already owns them.
                            let native_fields = if media_source.is_some() { "" } else { &fields };
                            let result = client.set_property("http-header-fields", native_fields)
                                .and_then(|_| client.set_property("pause", "no"))
                                .and_then(|_| client.set_property("sub-visibility", "no"))
                                .and_then(|_| client.set_property("sid", "no"))
                                .and_then(|_| client.command(&["loadfile", &playback_url, "replace", "-1", &options]));
                            if result.is_ok() {
                                if let Some(id) = client.get_property("playlist/0/id", Kind::Double).and_then(|v| v.as_f64()) {
                                    entries.insert(id as i64, next);
                                }
                            }
                            result
                        }
                        Command::Play { .. } => client.set_property("pause", "no"),
                        Command::Pause { .. } => client.set_property("pause", "yes"),
                        Command::Seek { position, .. } => client.command(&["seek", &position.to_string(), "absolute+exact"]),
                        Command::Volume { volume, .. } => client.set_property("volume", &(volume * 100.0).to_string()),
                        Command::Muted { muted, .. } => client.set_property("mute", if muted { "yes" } else { "no" }),
                        Command::Rate { rate, .. } => client.set_property("speed", &rate.to_string()),
                        Command::VideoFit { mode, .. } => {
                            use crate::protocol::VideoFitMode;
                            let result = client.set_property("keepaspect", if matches!(mode, VideoFitMode::Stretch) { "no" } else { "yes" })
                                .and_then(|_| client.set_property("panscan", if matches!(mode, VideoFitMode::Crop) { "1" } else { "0" }));
                            #[cfg(windows)]
                            glass_control.invalidate();
                            result
                        }
                        Command::Track { kind: TrackKind::Audio, id, .. } => client.set_property("aid", &id),
                        Command::Track { kind: TrackKind::Subtitle, id, .. } => client.set_property("sid", &id)
                            .and_then(|_| sync_subtitle_visibility(&client, subtitle_delay).map(|_| ())),
                        Command::Stop { .. } => {
                            wake_file_open = false;
                            #[cfg(windows)]
                            glass_control.source(String::new());
                            let result = client.command(&["stop"]);
                            desired.clear(); previews = None; preview_source = None; pending_preview = None;
                            if let Some(previous) = media_source.take() { retired_media.push(previous); }
                            direct_source = None; result },
                        Command::Glass { session, active } => {
                            #[cfg(windows)]
                            glass_control.demand(&session, active);
                            #[cfg(not(windows))]
                            let _ = (session, active);
                            Ok(())
                        }
                        Command::AudioDelay { seconds, .. } => {
                            audio_delay = seconds;
                            client.set_property("audio-delay", &audio_delay.to_string())
                        }
                        Command::SubtitleDelay { seconds, .. } => {
                            subtitle_delay = seconds;
                            sync_subtitle_visibility(&client, subtitle_delay).map(|_| ())
                        }
                        Command::Thumbnail { request, position, .. } => {
                            if let Some(previews) = &previews { previews.want(request, position); }
                            else { pending_preview = position.map(|at| (request, at)); }
                            Ok(())
                        },
                        // Before the index opens there is nothing to warm. Opening warms itself.
                        Command::PreviewWarm { .. } => {
                            if let Some(previews) = &previews { previews.warm(); }
                            Ok(())
                        },
                        Command::MediaMetadata { .. } | Command::UpdateStatus {} | Command::UpdateCheck { .. } | Command::UpdateAutomatic { .. } | Command::WindowControlsVisible { .. } | Command::Fullscreen { .. } | Command::WindowDrag { .. } | Command::WindowControl { .. } | Command::AppReady { .. } | Command::ClientStage { .. } | Command::GlassConsumed { .. } | Command::NativeHdrPeak { .. } | Command::NativeEngine { .. } | Command::StreamWarm { .. } | Command::OpenExternal { .. } => unreachable!(),
                    };
                    if let Err(message) = result { emit(json!({"type":"error","session":target,"message":message})); }
                }
                let awake = crate::wake_lock::playback_active(wake_file_open, !desired.is_empty() && session == desired, state["paused"].as_bool().unwrap_or(true));
                if let Err(message) = wake_lock.set_active(awake) { log::warn!("{message}"); }
                let wait = event_wait(dirty && !session.is_empty(), last.elapsed(), batch);
                let event = client.wait_event(wait, |id| PROPERTIES.get(id as usize).is_some_and(|(_, k)| *k == Kind::Json));
                #[cfg(test)]
                if event.is_none() { worker_idle_wakes.fetch_add(1, Ordering::Relaxed); }
                if matches!(&event, Some(Event::FileLoaded)) || matches!(&event, Some(Event::Property { name, .. }) if matches!(name.as_str(), "video-params/gamma" | "video-params/primaries")) {
                    // Read both together, including when a property becomes unavailable.
                    // Never synchronously query mpv from the main/render thread.
                    let now = video_colour(&client);
                    if now != last_colour {
                        last_colour = now.clone();
                        colour(now.0, now.1);
                    }
                }
                match event {
                    Some(Event::StartFile { playlist_id }) => {
                        playing_id = playlist_id;
                        session = entries.remove(&playlist_id).unwrap_or_default();
                        wake_file_open = session == desired;
                        if session == desired { retired_media.clear(); }
                        state["position"] = json!(0.0); state["duration"] = json!(0.0); state["buffered"] = json!(0.0);
                        state["bufferedRanges"] = json!([]);
                        emit(json!({"type":"subtitle","session":session,"text":""}));
                        emit(json!({"type":"chapters","session":session,"chapters":[]}));
                        emit(json!({"type":"loading","session":session}));
                    }
                    Some(Event::FileLoaded) => {
                        if session == desired {
                            let _ = client.set_property("audio-delay", &audio_delay.to_string());
                            if let Some(started) = load_started { log::debug!("playback metadata ready after {} ms", started.elapsed().as_millis()); }
                        }
                        // Publish the complete track snapshot before loadedmetadata so an
                        // external subtitle default cannot win a delayed embedded-track event.
                        if let Ok(tracks) = sync_subtitle_visibility(&client, subtitle_delay) {
                            emit(json!({"type":"tracks","session":session,"tracks":tracks}));
                        }
                        let chapters = client.get_property("chapter-list", Kind::Json).unwrap_or(json!([]));
                        emit(json!({"type":"chapters","session":session,"chapters":chapters}));
                        // Metadata must precede loadedmetadata: the React handler resumes here.
                        for (name, key, kind) in [("duration", "duration", Kind::Double), ("time-pos", "position", Kind::Double), ("video-params/w", "width", Kind::Double), ("video-params/h", "height", Kind::Double)] {
                            if let Some(value) = client.get_property(name, kind) { state[key] = value; }
                        }
                        emit(json!({"type":"state","session":session,"state":state}));
                        emit(json!({"type":"loaded","session":session}));
                    }
                    Some(Event::PlaybackRestart) => {
                        if session == desired && !first_ready_logged {
                            first_ready_logged = true;
                            if log::log_enabled!(log::Level::Debug) {
                                let hwdec = client.get_property("hwdec-current", Kind::String).unwrap_or(json!("unknown"));
                                let codec = client.get_property("video-codec", Kind::String).unwrap_or(json!("unknown"));
                                log::debug!("playback first-ready after {} ms; hwdec={hwdec}; codec={codec}", load_started.map_or(0, |started| started.elapsed().as_millis()));
                            }
                        }
                        #[cfg(windows)]
                        glass_control.invalidate();
                        state["seeking"] = json!(false);
                        emit(json!({"type":"state","session":session,"state":state}));
                        emit(json!({"type":"ready","session":session}));
                        // Indexing opens a second reader. Let the initial decoder finish
                        // before competing for network/CPU, and retain an early hover.
                        if session == desired {
                            if let Some((named, url, headers)) = preview_source.take() {
                                if named == session {
                                    // Direct fallback sources have no relay reads to supersede.
                                    let cancel = media_source.as_ref().filter(|source| source.preview_url() == url).map(|source| source.preview_cancel());
                                    let opened = crate::thumbnails::Previews::new(named, url, headers, emit.clone(), cancel);
                                    // The grid starts at the playhead, before mpv reports its cache.
                                    opened.playback(state["position"].as_f64().unwrap_or(0.0), 0.0, false, true);
                                    previews = Some(opened);
                                }
                            }
                            if let (Some(previews), Some((request, position))) = (&previews, pending_preview.take()) {
                                previews.want(request, Some(position));
                            }
                        }
                    }
                    Some(Event::Seek) => { state["seeking"] = json!(true); dirty = true; }
                    Some(Event::EndFile { playlist_id, reason, error }) => {
                        if playlist_id != playing_id { entries.remove(&playlist_id); continue; }
                        wake_file_open = false;
                        if desired.is_empty() { retired_media.clear(); }
                        // A provider/TLS/proxy incompatibility must not prevent playback.
                        // Retry once on the original source, retaining resume and pause.
                        if reason == "error" && session == desired && media_source.is_some() {
                            media_source = None;
                            if let Some((url, fields, headers, initial)) = direct_source.take() {
                                previews = None;
                                preview_source = Some((session.clone(), url.clone(), headers));
                                let at = state["position"].as_f64().filter(|at| at.is_finite() && *at > 0.0).unwrap_or(initial);
                                let options = if at > 0.0 { format!("start=+{at},hr-seek=yes") } else { "start=none".into() };
                                if client.set_property("http-header-fields", &fields).and_then(|_| client.command(&["loadfile", &url, "replace", "-1", &options])).is_ok() {
                                    if let Some(id) = client.get_property("playlist/0/id", Kind::Double).and_then(|v| v.as_f64()) { entries.insert(id as i64, session.clone()); }
                                    continue;
                                }
                            }
                        }
                        if session == desired { media_source = None; direct_source = None; }
                        #[cfg(windows)]
                        glass_control.demand(&session, false);
                        if previews.as_ref().is_some_and(|p| p.session() == session) { previews = None; }
                        if preview_source.as_ref().is_some_and(|(named, _, _)| named == &session) { preview_source = None; }
                        pending_preview = None;
                        last_colour = (None, None);
                        colour(None, None);
                        emit(json!({"type":"subtitle","session":session,"text":""}));
                        if let Some(message) = error { emit(json!({"type":"error","session":session,"message":message})); }
                        else if reason == "eof" { emit(json!({"type":"ended","session":session})); }
                    }
                    Some(Event::Property { name, value, .. }) if name == "chapter-list" => {
                        emit(json!({"type":"chapters","session":session,"chapters":if value.is_array() { value } else { json!([]) }}));
                    }
                    Some(Event::Property { name, value, .. }) if name == "demuxer-cache-state" => {
                        state["bufferedRanges"] = value.get("seekable-ranges").filter(|ranges| ranges.is_array()).cloned().unwrap_or(json!([]));
                        dirty = true;
                        // The preview grid fetches only while playback has room:
                        // enough buffered, and the reader idle with a full cache.
                        if let Some(previews) = previews.as_ref().filter(|p| p.session() == session) {
                            let ahead = value["cache-duration"].as_f64().unwrap_or(0.0);
                            let stalled = value["underrun"].as_bool().unwrap_or(false) || state["buffering"].as_bool().unwrap_or(false);
                            previews.playback(state["position"].as_f64().unwrap_or(0.0), ahead, value["idle"].as_bool().unwrap_or(false), stalled);
                        }
                    }
                    Some(Event::Property { name, value, .. }) if name == "sub-text" => {
                        // An unavailable property also clears the previous cue.
                        emit(json!({"type":"subtitle","session":session,"text":value.as_str().unwrap_or("")}));
                    }
                    Some(Event::Property { name, value, .. }) if !value.is_null() => {
                        if name == "track-list" {
                            // Query current selection: queued observations can predate Off
                            // or a newer selection and must not re-enable a bitmap overlay.
                            if let Ok(tracks) = sync_subtitle_visibility(&client, subtitle_delay) {
                                emit(json!({"type":"tracks","session":session,"tracks":tracks}));
                            }
                            continue;
                        }
                        let key = match name.as_str() {
                            "time-pos" => "position", "duration" => "duration", "pause" => "paused", "volume" => "volume",
                            "mute" => "muted", "speed" => "rate", "paused-for-cache" => "buffering", "seeking" => "seeking",
                            "demuxer-cache-time" => "buffered", "video-params/w" => "width", "video-params/h" => "height",
                            "frame-drop-count" => "droppedFrames", "decoder-frame-drop-count" => "decoderDroppedFrames", _ => continue,
                        };
                        state[key] = if key == "volume" { json!(value.as_f64().unwrap_or(100.0) / 100.0) } else { value };
                        #[cfg(windows)]
                        if matches!(key,"width"|"height") {glass_control.invalidate();}
                        dirty = true;
                        if matches!(key, "paused" | "volume" | "muted" | "rate" | "buffering" | "seeking") && !session.is_empty() {
                            emit(json!({"type":"state","session":session,"state":state}));
                            last = Instant::now(); dirty = false;
                        }
                        if !matches!(key, "position" | "buffered") { last = Instant::now() - Duration::from_secs(1); }
                    }
                    Some(Event::Log { prefix, text, .. }) => log::warn!("mpv {prefix}: {}", text.trim()),
                    Some(Event::Shutdown) => break,
                    _ => {}
                }
                if dirty && last.elapsed() >= Duration::from_millis(250) && !session.is_empty() {
                    emit(json!({"type":"state","session":session,"state":state}));
                    last = Instant::now(); dirty = false;
                }
            }
            // The UI must keep pumping while mpv finishes a render-dependent stop.
            drop(wake_lock);
            let _ = client.command(&["stop"]);
            colour(None, None);
        }).map_err(|e| e.to_string())?;
        Ok(Self {
            mpv,
            requests,
            quit,
            worker: Some(worker),
            #[cfg(test)]
            idle_wakes,
            #[cfg(windows)]
            glass,
        })
    }

    pub fn send(&self, command: Command) {
        let _ = self.requests.send(command);
    }
    pub fn sender(&self) -> PlayerRequests {
        self.requests.clone()
    }
    pub fn begin_shutdown(&self) {
        self.quit.store(true, Ordering::Relaxed);
        #[cfg(windows)]
        self.glass.wake();
        self.mpv.wakeup();
    }
    #[cfg(windows)]
    pub fn glass_control(&self) -> crate::glass::Control { self.glass.control.clone() }
    #[cfg(windows)]
    pub fn glass_visible(&self, visible: bool) { self.glass.control.visible(visible); }
    #[cfg(windows)]
    pub fn glass_resized(&self) { self.glass.control.invalidate(); }
    pub fn finished(&self) -> bool {
        #[cfg(windows)]
        if !self.glass.finished() { return false; }
        self.worker.as_ref().is_none_or(|w| w.is_finished())
    }
    pub fn join(&mut self) {
        #[cfg(windows)]
        self.glass.join();
        if let Some(w) = self.worker.take() {
            let _ = w.join();
        }
    }
}

#[cfg(test)]
#[path = "track_switch_probe.rs"]
mod track_switch_probe;

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::BTreeMap;

    #[test]
    fn event_wait_preserves_flush_and_burst_deadlines() {
        assert_eq!(event_wait(false, Duration::ZERO, 0), -1.0);
        assert_eq!(event_wait(true, Duration::from_millis(50), 0), 0.201);
        assert_eq!(event_wait(true, Duration::from_secs(1), 0), 0.0);
        assert_eq!(event_wait(true, Duration::from_micros(249_900), 0), 0.002);
        assert_eq!(event_wait(false, Duration::ZERO, 32), 0.0);
    }

    #[test]
    #[ignore = "requires the pinned NAVIGATOR_TEST_LIBMPV library"]
    fn audio_delay_libmpv_property() {
        let library = std::path::absolute(std::env::var("NAVIGATOR_TEST_LIBMPV").unwrap()).unwrap();
        assert!(library.is_file(), "Missing pinned library: {}", library.display());
        #[cfg(windows)]
        crate::platform::prepare_library(&library);
        let mpv = Mpv::new(&library, &[
            ("config", "no"), ("vo", "null"), ("ao", "null"), ("idle", "yes"), ("terminal", "no"),
        ]).unwrap();
        for seconds in [-30.0_f64, -0.3, 0.0, 0.3, 30.0, 0.0] {
            mpv.set_property("audio-delay", &seconds.to_string()).unwrap();
            let actual = mpv.get_property("audio-delay", Kind::Double).unwrap().as_f64().unwrap();
            assert!((actual - seconds).abs() < 1e-6);
        }
    }

    #[test]
    #[ignore = "requires the pinned libmpv and bundled A/V fixture"]
    fn audio_delay_loaded_session_commands() {
        let library = std::path::absolute(std::env::var("NAVIGATOR_TEST_LIBMPV").unwrap()).unwrap();
        #[cfg(windows)]
        crate::platform::prepare_library(&library);
        let fixture = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../public/images/subtitle-timing-demo.mp4");
        assert!(fixture.is_file());
        let mpv = Arc::new(Mpv::new(&library, &[
            ("config", "no"), ("vo", "null"), ("ao", "null"), ("idle", "yes"), ("terminal", "no"),
        ]).unwrap());
        let (send, inbox) = mpsc::channel();
        let mut player = Player::start(mpv.clone(), move |value| { let _ = send.send(value); }, |_, _| {}).unwrap();
        let load = |session: &str| Command::Load {
            session: session.into(), url: fixture.to_string_lossy().into_owned(),
            headers: BTreeMap::new(), start_position: 0.0,
        };
        let property = |name, wanted: f64| {
            let deadline = Instant::now() + Duration::from_secs(5);
            loop {
                let actual = mpv.get_property(name, Kind::Double).and_then(|value| value.as_f64());
                if actual.is_some_and(|value| (value - wanted).abs() < 1e-6) { return; }
                assert!(Instant::now() < deadline, "Expected {name}={wanted}, got {actual:?}");
                std::thread::sleep(Duration::from_millis(10));
            }
        };
        player.send(load("first"));
        wait_for(&inbox, |v| v["type"] == "loaded" && v["session"] == "first");
        wait_for(&inbox, |v| v["type"] == "ready" && v["session"] == "first");
        let tracks = mpv.get_property("track-list", Kind::Json).unwrap();
        for kind in ["audio", "video"] {
            assert!(tracks.as_array().unwrap().iter().any(|t| t["type"] == kind && t["selected"] == true), "Missing active {kind} track");
        }
        wait_for(&inbox, |v| v["type"] == "state" && v["session"] == "first" && v["state"]["position"].as_f64().is_some_and(|position| position > 0.1));
        for seconds in [0.3_f64, -0.4, 0.0, 0.7] {
            player.send(crate::protocol::parse(&format!(r#"{{"type":"audio-delay","session":"first","seconds":{seconds}}}"#)).unwrap());
            property("audio-delay", seconds);
        }
        player.send(Command::AudioDelay { session: "stale".into(), seconds: -5.0 });
        player.send(Command::Volume { session: "first".into(), volume: 0.427 });
        property("volume", 42.7);
        property("audio-delay", 0.7);
        player.send(load("second"));
        wait_for(&inbox, |v| v["type"] == "loaded" && v["session"] == "second");
        property("audio-delay", 0.0);
        player.begin_shutdown(); player.join();
        println!("Actual native command dispatch, positive/negative adjustment, reset, stale-session rejection, and replacement reset passed with an A/V file loaded.");
    }

    #[derive(Default)]
    struct SpeedWatch {
        opens: usize,
        restarted: bool,
        recording: bool,
        log: Vec<String>,
    }

    /// Pumps mpv events until `until` and returns the longest wall-clock gap, in
    /// milliseconds, in which time-pos did not move. A long gap is a visible stutter.
    fn watch_clock(mpv: &Mpv, until: Instant, state: &mut SpeedWatch) -> f64 {
        let position = || mpv.get_property("time-pos", Kind::Double).and_then(|v| v.as_f64());
        let (mut last, mut moved, mut longest) = (position(), Instant::now(), Duration::ZERO);
        while Instant::now() < until {
            match mpv.wait_event(0.002, |_| false) {
                Some(Event::Log { prefix, text, .. }) => {
                    // mpv logs "AO: [driver] <format>" each time it opens the audio output.
                    if text.starts_with("AO: [") {
                        state.opens += 1;
                    }
                    if state.recording && state.log.len() < 120 && !prefix.starts_with("demux") && !prefix.starts_with("ffmpeg") {
                        state.log.push(format!("[{prefix}] {}", text.trim_end()));
                    }
                }
                Some(Event::PlaybackRestart) => state.restarted = true,
                Some(Event::EndFile { reason, error, .. }) => panic!("Playback ended early: {reason} {error:?}"),
                _ => {}
            }
            let now = position();
            if now != last {
                longest = longest.max(moved.elapsed());
                (last, moved) = (now, Instant::now());
            }
        }
        longest.max(moved.elapsed()).as_secs_f64() * 1000.0
    }

    struct SpeedRun {
        steady_ms: f64,
        press_ms: f64,
        release_ms: f64,
        reopens: usize,
        log: Vec<String>,
    }

    /// Plays a tone at 1x, then 2x, then 1x again, like hold-to-2x, and measures
    /// the longest playback clock freeze after each switch.
    fn speed_change_run(library: &std::path::Path, filters: Option<&str>, file: &std::path::Path) -> SpeedRun {
        let mut options = vec![("config", "no"), ("vo", "null"), ("ao", "null"), ("idle", "yes"), ("terminal", "no")];
        if let Some(filters) = filters {
            options.push(("af", filters));
        }
        let mpv = Mpv::new(library, &options).unwrap();
        mpv.request_log_messages("v").unwrap();
        mpv.command(&["loadfile", &file.to_string_lossy()]).unwrap();
        let after = |ms| Instant::now() + Duration::from_millis(ms);
        let mut state = SpeedWatch::default();
        let deadline = after(10_000);
        while !state.restarted {
            assert!(Instant::now() < deadline, "Playback did not start");
            watch_clock(&mpv, after(100), &mut state);
        }
        // let the first audio output settle, then measure the normal update step at 1x.
        watch_clock(&mpv, after(500), &mut state);
        let steady_ms = watch_clock(&mpv, after(700), &mut state);
        assert!(state.opens > 0, "mpv opened audio without logging it, so reopens cannot be counted");
        let opens = state.opens;
        let start = mpv.get_property("time-pos", Kind::Double).and_then(|v| v.as_f64()).unwrap();
        state.recording = true;
        state.log.push("--- speed 2".into());
        mpv.set_property("speed", "2").unwrap();
        let press_ms = watch_clock(&mpv, after(700), &mut state);
        state.log.push("--- speed 1".into());
        mpv.set_property("speed", "1").unwrap();
        let release_ms = watch_clock(&mpv, after(700), &mut state);
        let end = mpv.get_property("time-pos", Kind::Double).and_then(|v| v.as_f64()).unwrap();
        // 0.7s at 2x plus 0.7s at 1x is about 2.1s of media.
        assert!(end - start > 1.5, "Playback did not advance at the requested speeds: {start} -> {end}");
        let channels = mpv.get_property("audio-out-params/channel-count", Kind::Double).and_then(|v| v.as_f64());
        assert_eq!(channels, Some(2.0), "The audio filters changed the channel layout");
        SpeedRun { steady_ms, press_ms, release_ms, reopens: state.opens - opens, log: state.log }
    }

    #[test]
    #[ignore = "requires the pinned NAVIGATOR_TEST_LIBMPV library"]
    fn speed_change_does_not_freeze_playback() {
        let library = std::path::absolute(std::env::var("NAVIGATOR_TEST_LIBMPV").unwrap()).unwrap();
        assert!(library.is_file(), "Missing pinned library: {}", library.display());
        #[cfg(windows)]
        crate::platform::prepare_library(&library);
        // eight seconds of a 440 Hz 48 kHz stereo tone, so the audio chain has real samples.
        let file = std::env::temp_dir().join(format!("navigator-speed-{}.wav", std::process::id()));
        let (rate, seconds) = (48_000u32, 8u32);
        let length = rate * seconds * 4;
        let mut wave = Vec::with_capacity(44 + length as usize);
        wave.extend(b"RIFF");
        wave.extend((36 + length).to_le_bytes());
        wave.extend(b"WAVEfmt ");
        wave.extend(16u32.to_le_bytes());
        wave.extend(1u16.to_le_bytes());
        wave.extend(2u16.to_le_bytes());
        wave.extend(rate.to_le_bytes());
        wave.extend((rate * 4).to_le_bytes());
        wave.extend(4u16.to_le_bytes());
        wave.extend(16u16.to_le_bytes());
        wave.extend(b"data");
        wave.extend(length.to_le_bytes());
        for n in 0..rate * seconds {
            let sample = ((n as f64 * 440.0 * std::f64::consts::TAU / rate as f64).sin() * 8000.0) as i16;
            wave.extend(sample.to_le_bytes());
            wave.extend(sample.to_le_bytes());
        }
        std::fs::write(&file, wave).unwrap();
        // the default run is a control: it proves the check can see the stutter.
        let runs = [("default", speed_change_run(&library, None, &file)), ("AUDIO_FILTERS", speed_change_run(&library, Some(AUDIO_FILTERS), &file))];
        let _ = std::fs::remove_file(&file);
        for (name, run) in &runs {
            println!("{name}: steady {:.1}ms, press {:.1}ms, release {:.1}ms, audio output reopens {}", run.steady_ms, run.press_ms, run.release_ms, run.reopens);
            for line in &run.log {
                println!("  {line}");
            }
        }
        let worst = |run: &SpeedRun| run.press_ms.max(run.release_ms) - run.steady_ms;
        let (control, fixed) = (&runs[0].1, &runs[1].1);
        assert!(worst(control) > 40.0, "The default speed change did not freeze playback here, so this check cannot detect a regression");
        assert!(worst(fixed) < 25.0, "Changing speed froze playback for {:.1}ms beyond the normal step", worst(fixed));
    }

    fn wait_for(inbox: &mpsc::Receiver<Value>, predicate: impl Fn(&Value) -> bool) -> Value {
        let until = Instant::now() + Duration::from_secs(8);
        while Instant::now() < until {
            if let Ok(value) = inbox.recv_timeout(Duration::from_millis(100)) {
                if predicate(&value) {
                    return value;
                }
            }
        }
        panic!("Timed out waiting for an actual libmpv playback event");
    }

    #[test]
    #[ignore = "set NAVIGATOR_TEST_LIBMPV and run with --include-ignored"]
    fn headless_library_playback_and_session_replacement() {
        let library =
            std::env::var("NAVIGATOR_TEST_LIBMPV").expect("Provide an actual libmpv path");
        let file = std::env::temp_dir().join(format!("navigator-mpv-{}.wav", std::process::id()));
        // Four seconds of 8 kHz mono PCM: no network, browser, or additional server.
        let length: u32 = 4 * 8000 * 2;
        let mut wave = Vec::new();
        wave.extend(b"RIFF");
        wave.extend((36 + length).to_le_bytes());
        wave.extend(b"WAVEfmt ");
        wave.extend(16u32.to_le_bytes());
        wave.extend(1u16.to_le_bytes());
        wave.extend(1u16.to_le_bytes());
        wave.extend(8000u32.to_le_bytes());
        wave.extend(16000u32.to_le_bytes());
        wave.extend(2u16.to_le_bytes());
        wave.extend(16u16.to_le_bytes());
        wave.extend(b"data");
        wave.extend(length.to_le_bytes());
        wave.resize(44 + length as usize, 0);
        std::fs::write(&file, wave).unwrap();
        let mpv = Arc::new(
            Mpv::new(
                std::path::Path::new(&library),
                &[
                    ("config", "no"),
                    ("vo", "null"),
                    ("ao", "null"),
                    ("idle", "yes"),
                    ("terminal", "no"),
                ],
            )
            .unwrap(),
        );
        let (send, inbox) = mpsc::channel();
        let mut player = Player::start(
            mpv,
            move |value| {
                let _ = send.send(value);
            },
            |_, _| {},
        )
        .unwrap();
        let load = |session: &str, start_position: f64| Command::Load {
            session: session.into(),
            url: file.to_string_lossy().into_owned(),
            headers: BTreeMap::new(),
            start_position,
        };
        player.send(load("first", 2.0));
        wait_for(&inbox, |v| v["type"] == "loaded" && v["session"] == "first");
        let ready_position = std::cell::Cell::new(0.0);
        wait_for(&inbox, |v| {
            if v["type"] == "state" && v["session"] == "first" {
                ready_position.set(v["state"]["position"].as_f64().unwrap_or(0.0));
            }
            v["type"] == "ready" && v["session"] == "first"
        });
        assert!((1.99..2.2).contains(&ready_position.get()), "First ready must already be at the resume position, got {}", ready_position.get());
        player.send(Command::Pause {
            session: "first".into(),
        });
        let paused = wait_for(&inbox, |v| {
            v["type"] == "state" && v["session"] == "first" && v["state"]["paused"] == true
        });
        assert!(paused["state"]["duration"].as_f64().unwrap() > 3.9);
        player.send(Command::Seek {
            session: "first".into(),
            position: 1.0,
        });
        wait_for(&inbox, |v| {
            v["type"] == "state" && (v["state"]["position"].as_f64().unwrap_or(0.0) - 1.0).abs() < 0.1
        });
        // The position observation can precede the pending 250 ms state flush.
        // Require quiescence first; a continuously polling worker still fails.
        let settle_deadline = Instant::now() + Duration::from_secs(3);
        let mut quiet_since = Instant::now();
        let mut observed = player.idle_wakes.load(Ordering::Relaxed);
        let settling_started = observed;
        while quiet_since.elapsed() < Duration::from_millis(300) {
            std::thread::sleep(Duration::from_millis(20));
            let now = player.idle_wakes.load(Ordering::Relaxed);
            if now != observed { observed = now; quiet_since = Instant::now(); }
            assert!(Instant::now() < settle_deadline, "Paused worker never became idle after seek");
        }
        println!("Post-seek settling wakeups: {}", observed - settling_started);
        let before = player.idle_wakes.load(Ordering::Relaxed);
        std::thread::sleep(Duration::from_millis(220));
        let idle_wakes = player.idle_wakes.load(Ordering::Relaxed) - before;
        println!("Paused event-loop wakeups over 220 ms: {idle_wakes}");
        assert!(idle_wakes <= 1, "Paused worker woke {idle_wakes} times without an event or command");
        // Both loads can reach mpv before either START_FILE is drained.
        player.send(load("second", 1.5));
        player.send(load("third", 0.0));
        wait_for(&inbox, |v| v["type"] == "loaded" && v["session"] == "third");
        wait_for(&inbox, |v| {
            if v["type"] == "state" && v["session"] == "third" {
                ready_position.set(v["state"]["position"].as_f64().unwrap_or(0.0));
            }
            v["type"] == "ready" && v["session"] == "third"
        });
        assert!(ready_position.get() < 0.5, "A zero-start replacement must not inherit the previous file's start option");
        let requests = player.sender();
        for step in 0..80 {
            requests.send(Command::Volume { session: "third".into(), volume: step as f64 / 100.0 }).unwrap();
        }
        requests.send(Command::Volume {
            session: "third".into(),
            volume: 0.427,
        }).unwrap();
        wait_for(&inbox, |v| {
            v["type"] == "state"
                && v["session"] == "third"
                && (v["state"]["volume"].as_f64().unwrap_or(0.0) - 0.427).abs() < 0.001
        });
        player.send(Command::Stop {
            session: "third".into(),
        });
        player.begin_shutdown();
        player.join();
        std::fs::remove_file(file).unwrap();
    }

    #[test]
    #[ignore = "set NAVIGATOR_TEST_LIBMPV and NAVIGATOR_TEST_VIDEO to a seekable video"]
    fn headless_preview_waits_for_playback_and_preserves_position() {
        let library = std::path::PathBuf::from(std::env::var("NAVIGATOR_TEST_LIBMPV").unwrap());
        aiostreams_thumbs::library_dirs(vec![library.parent().unwrap().to_path_buf()]);
        let mpv = Arc::new(Mpv::new(&library, &[("config", "no"), ("vo", "null"), ("ao", "null"), ("idle", "yes"), ("terminal", "no")]).unwrap());
        let (send, inbox) = mpsc::channel();
        let mut player = Player::start(mpv.clone(), move |value| { let _ = send.send(value); }, |_, _| {}).unwrap();
        player.send(Command::Load { session: "preview".into(), url: std::env::var("NAVIGATOR_TEST_VIDEO").unwrap(), headers: BTreeMap::new(), start_position: 3.2 });
        player.send(Command::Pause { session: "preview".into() });
        player.send(Command::Thumbnail { session: "preview".into(), request: 1, position: Some(0.5) });
        let ready = std::cell::Cell::new(false);
        let first = wait_for(&inbox, |v| {
            if v["type"] == "ready" { ready.set(true); }
            if v["type"] == "thumbnail" { assert!(ready.get(), "Indexing must not precede the first ready frame"); }
            v["type"] == "thumbnail" && v["request"] == 1
        });
        assert!(first["src"].as_str().is_some_and(|src| src.starts_with("http://127.0.0.1:") || src.starts_with("data:image/jpeg;base64,")));
        assert_eq!(first["range"]["start"], first["position"]);
        assert!(first["range"]["end"].as_f64().unwrap() > 0.5);
        player.send(Command::Thumbnail { session: "preview".into(), request: 2, position: Some(0.7) });
        let cached = wait_for(&inbox, |v| v["type"] == "thumbnail" && v["request"] == 2);
        assert_eq!(cached["src"], first["src"]);
        assert!(mpv.get_property("time-pos", Kind::Double).unwrap().as_f64().unwrap() >= 3.19, "Preview decoding cannot seek the playing decoder");
        player.begin_shutdown();
        player.join();
    }

    #[test]
    #[ignore = "set NAVIGATOR_TEST_LIBMPV and NAVIGATOR_TEST_VIDEO to the benchmark HTTP fixture"]
    fn headless_thumbnail_speed_comparison() {
        use base64::Engine as _;
        let library = std::path::absolute(std::env::var("NAVIGATOR_TEST_LIBMPV").unwrap()).unwrap();
        aiostreams_thumbs::library_dirs(vec![library.parent().unwrap().to_path_buf()]);
        let mpv = Arc::new(Mpv::new(&library, &[("config", "no"), ("vo", "null"), ("ao", "null"), ("idle", "yes"), ("terminal", "no")]).unwrap());
        let (send, inbox) = mpsc::channel();
        let mut player = Player::start(mpv.clone(), move |value| { let _ = send.send(value); }, |_, _| {}).unwrap();
        player.send(Command::Load { session: "benchmark".into(), url: std::env::var("NAVIGATOR_TEST_VIDEO").unwrap(), headers: BTreeMap::new(), start_position: 2.0 });
        wait_for(&inbox, |v| v["type"] == "ready" && v["session"] == "benchmark");
        std::thread::sleep(Duration::from_secs(4));
        player.send(Command::Pause { session: "benchmark".into() });
        wait_for(&inbox, |v| v["type"] == "state" && v["state"]["paused"] == true);
        let clock = mpv.get_property("time-pos", Kind::Double).unwrap().as_f64().unwrap();
        // Same targets and order as the Aether Swift bridge benchmark.
        let targets = [("first-distant", 147.0), ("distant", 121.0), ("resident", 8.0), ("resident", 12.0), ("resident", 16.0), ("resident", 20.0), ("distant", 83.0), ("distant", 103.0), ("distant", 129.0), ("distant", 155.0), ("distant", 167.0)];
        for (index, (group, target)) in targets.into_iter().chain(targets.into_iter().map(|(_, target)| ("revisit", target))).enumerate() {
            let request = index as u64 + 1;
            let started = Instant::now();
            player.send(Command::Thumbnail { session: "benchmark".into(), request, position: Some(target) });
            let reply = wait_for(&inbox, |v| v["type"] == "thumbnail" && v["request"] == request);
            let src = reply["src"].as_str().expect("Preview must contain a JPEG");
            let bytes = if let Some(data) = src.strip_prefix("data:image/jpeg;base64,") {
                base64::engine::general_purpose::STANDARD.decode(data).unwrap()
            } else {
                ureq::get(src).call().unwrap().body_mut().read_to_vec().unwrap()
            };
            let elapsed = started.elapsed().as_secs_f64() * 1000.0;
            assert!(bytes.starts_with(&[0xff, 0xd8, 0xff]));
            println!("THUMBNAIL_BENCHMARK {}", json!({"engine":"libmpv", "group":group, "target":target, "ms":elapsed, "bytes":bytes.len(), "actual":reply["position"], "path":"indexed-keyframe"}));
        }
        assert!((mpv.get_property("time-pos", Kind::Double).unwrap().as_f64().unwrap() - clock).abs() < 0.5);
        player.begin_shutdown();
        player.join();
    }

    fn preview_warm(session: String) -> Command { Command::PreviewWarm { session } }

    /// Same hover scenarios as the Aether bridge's previewLatency test.
    #[test]
    #[ignore = "set NAVIGATOR_TEST_LIBMPV and NAVIGATOR_PREVIEW_LATENCY_FIXTURE"]
    fn headless_preview_latency() {
        let library = std::path::absolute(std::env::var("NAVIGATOR_TEST_LIBMPV").unwrap()).unwrap();
        #[cfg(windows)]
        crate::platform::prepare_library(&library);
        aiostreams_thumbs::library_dirs(vec![library.parent().unwrap().to_path_buf()]);
        let strict = std::env::var("NAVIGATOR_PREVIEW_STRICT").as_deref() == Ok("1");
        let mpv = Arc::new(Mpv::new(&library, &[("config", "no"), ("vo", "null"), ("ao", "null"), ("idle", "yes"), ("terminal", "no")]).unwrap());
        let (send, inbox) = mpsc::channel::<Value>();
        let mut player = Player::start(mpv.clone(), move |value| { let _ = send.send(value); }, |_, _| {}).unwrap();
        let session = || "latency".to_string();
        let engine = match std::env::var("NAVIGATOR_PREVIEW_PROFILE") {
            Ok(profile) if !profile.is_empty() => format!("libmpv-{}/{profile}", std::env::consts::OS),
            _ => format!("libmpv-{}", std::env::consts::OS),
        };
        let row = |scenario: &str, mut value: Value| {
            value["engine"] = json!(engine);
            value["scenario"] = json!(scenario);
            println!("PREVIEW_LATENCY {value}");
        };
        // Collects every message, so pictures shown during motion can be counted.
        let seen = std::cell::RefCell::new(Vec::<Value>::new());
        let wait = |request: u64, limit: Duration| -> Option<(Value, Instant)> {
            let deadline = Instant::now() + limit;
            loop {
                let left = deadline.checked_duration_since(Instant::now())?;
                let value = inbox.recv_timeout(left).ok()?;
                seen.borrow_mut().push(value.clone());
                if value["type"] == "thumbnail" && value["request"] == request { return Some((value, Instant::now())); }
            }
        };
        let mut request = 0;
        let mut failures = Vec::<String>::new();
        let mut hover = |position: f64, failures: &mut Vec<String>, scenario: &str, limit: f64| -> (f64, bool) {
            request += 1;
            let started = Instant::now();
            player.send(Command::Thumbnail { session: session(), request, position: Some(position) });
            let (ms, image) = match wait(request, Duration::from_secs(6)) {
                Some((value, at)) => ((at - started).as_secs_f64() * 1000.0, value["src"].is_string()),
                None => (6000.0, false),
            };
            if !image || ms > limit { failures.push(format!("{scenario}: image={image} ms={ms:.0} limit={limit}")); }
            (ms, image)
        };
        player.send(Command::Load { session: session(), url: std::env::var("NAVIGATOR_PREVIEW_LATENCY_FIXTURE").unwrap(), headers: BTreeMap::new(), start_position: 30.0 });
        let deadline = Instant::now() + Duration::from_secs(60);
        loop {
            let value = inbox.recv_timeout(deadline - Instant::now()).expect("Playback must become ready");
            if value["type"] == "ready" { break; }
        }
        std::thread::sleep(Duration::from_secs(2));
        let first = hover(200.0, &mut failures, "first-hover", 1500.0);
        row("first-hover", json!({"ms": first.0, "image": first.1}));
        // Same 5-second keyframe interval as 200 s: must hit the native cache instantly.
        let intra_gop = hover(204.0, &mut failures, "cached-intra-gop", 50.0);
        row("cached-intra-gop", json!({"ms": intra_gop.0, "image": intra_gop.1}));
        let mut later = Vec::new();
        for target in [240.0, 90.0, 300.0, 150.0, 270.0, 120.0] {
            let result = hover(target, &mut failures, &format!("later-hover {target}"), 1500.0);
            later.push(result.0);
            row("later-hover", json!({"ms": result.0, "image": result.1, "target": target}));
        }
        drop(hover);
        let mut request = request;
        // Jump: flick across one area, then scrub a far area at once. Reads
        // still in flight for the first area must not delay the second.
        // Five-second keyframes; every area here is new to this session.
        let mut arrivals = Vec::<(Instant, Value)>::new();
        let collect = |until: Instant, arrivals: &mut Vec<(Instant, Value)>| {
            while let Some(left) = until.checked_duration_since(Instant::now()) {
                match inbox.recv_timeout(left.min(Duration::from_millis(5))) {
                    Ok(value) => {
                        seen.borrow_mut().push(value.clone());
                        arrivals.push((Instant::now(), value));
                    }
                    Err(mpsc::RecvTimeoutError::Timeout) => {}
                    Err(_) => break,
                }
            }
        };
        let rounds: [([f64; 7], [f64; 6], std::ops::Range<f64>); 3] = [
            ([155.0, 160.0, 165.0, 170.0, 175.0, 180.0, 185.0], [306.0, 308.0, 311.0, 313.0, 316.0, 318.0], 305.0..320.0),
            ([205.0, 210.0, 215.0, 220.0, 225.0, 230.0, 235.0], [126.0, 128.0, 131.0, 133.0, 136.0, 138.0], 125.0..140.0),
            ([245.0, 250.0, 255.0, 260.0, 265.0, 280.0, 285.0], [96.0, 98.0, 101.0, 103.0, 106.0, 108.0], 95.0..110.0),
        ];
        let (mut jump_firsts, mut jump_settles) = (Vec::new(), Vec::new());
        for (round, (flick, scrub, area)) in rounds.into_iter().enumerate() {
            for target in flick {
                request += 1;
                player.send(Command::Thumbnail { session: session(), request, position: Some(target) });
                collect(Instant::now() + Duration::from_millis(30), &mut arrivals);
            }
            let jumped = Instant::now();
            let jumped_at = arrivals.len();
            for target in scrub {
                request += 1;
                player.send(Command::Thumbnail { session: session(), request, position: Some(target) });
                collect(Instant::now() + Duration::from_millis(50), &mut arrivals);
            }
            let jump_last = request;
            let jump_stopped = Instant::now();
            let answered = |arrivals: &[(Instant, Value)]| arrivals.iter().any(|(_, v)| v["type"] == "thumbnail" && v["request"] == jump_last);
            while !answered(&arrivals) && jump_stopped.elapsed() < Duration::from_secs(6) {
                collect(Instant::now() + Duration::from_millis(20), &mut arrivals);
            }
            let new_area = |value: &Value| (value["type"] == "thumbnail" || value["type"] == "thumbnail-frame")
                && value["src"].is_string() && value["position"].as_f64().is_some_and(|at| area.contains(&at));
            let first_new = arrivals[jumped_at..].iter().find(|(_, v)| new_area(v))
                .map_or(6000.0, |(at, _)| (*at - jumped).as_secs_f64() * 1000.0);
            let new_during_motion = arrivals[jumped_at..].iter().filter(|(at, v)| new_area(v) && *at <= jump_stopped).count();
            let reply = arrivals.iter().find(|(_, v)| v["type"] == "thumbnail" && v["request"] == jump_last);
            let jump_settle = reply.map_or(6000.0, |(at, _)| at.saturating_duration_since(jump_stopped).as_secs_f64() * 1000.0);
            let jump_image = reply.is_some_and(|(_, v)| v["src"].is_string());
            jump_firsts.push(first_new);
            jump_settles.push(jump_settle);
            row("jump-scrub", json!({"round": round + 1, "firstMs": first_new, "settleMs": jump_settle, "image": jump_image, "picturesInNewArea": new_during_motion}));
            if !jump_image || first_new > 1500.0 || jump_settle > 1500.0 {
                failures.push(format!("jump-scrub {}: image={jump_image} first={first_new:.0} settle={jump_settle:.0}", round + 1));
            }
            // A short pause before the next gesture, as a person makes.
            collect(Instant::now() + Duration::from_millis(1500), &mut arrivals);
        }
        jump_firsts.sort_by(f64::total_cmp);
        jump_settles.sort_by(f64::total_cmp);
        // Continuous motion: a request every 70 ms, as the pointer slides.
        let motion = seen.borrow().len();
        for step in 0..30 {
            request += 1;
            player.send(Command::Thumbnail { session: session(), request, position: Some(62.0 + step as f64 * 9.1) });
            std::thread::sleep(Duration::from_millis(70));
            while let Ok(value) = inbox.try_recv() { seen.borrow_mut().push(value); }
        }
        let stopped = Instant::now();
        let early = seen.borrow().iter().find(|v| v["type"] == "thumbnail" && v["request"] == request).cloned();
        let last = early.map(|value| (value, stopped)).or_else(|| wait(request, Duration::from_secs(6)));
        let settle = last.as_ref().map_or(6000.0, |(_, at)| (*at - stopped).as_secs_f64() * 1000.0);
        let motion_image = last.as_ref().is_some_and(|(value, _)| value["src"].is_string());
        let shown = seen.borrow()[motion..].iter()
            .filter(|v| (v["type"] == "thumbnail" || v["type"] == "thumbnail-frame") && v["src"].is_string()).count();
        row("continuous-scrub", json!({"settleMs": settle, "image": motion_image, "picturesDuringMotion": shown}));
        if !motion_image || settle > 1500.0 { failures.push(format!("continuous-scrub: image={motion_image} ms={settle:.0}")); }
        if shown < 3 { failures.push(format!("continuous-scrub: only {shown} pictures during motion")); }
        let mut hover = |position: f64, failures: &mut Vec<String>, scenario: &str, limit: f64| -> (f64, bool) {
            request += 1;
            let started = Instant::now();
            player.send(Command::Thumbnail { session: session(), request, position: Some(position) });
            let (ms, image) = match wait(request, Duration::from_secs(6)) {
                Some((value, at)) => ((at - started).as_secs_f64() * 1000.0, value["src"].is_string()),
                None => (6000.0, false),
            };
            if !image || ms > limit { failures.push(format!("{scenario}: image={image} ms={ms:.0} limit={limit}")); }
            (ms, image)
        };
        // Hover straight after a seek, while the new position buffers.
        // (The seek goes through a second sender; `hover` holds the player.)
        let commands = player.sender();
        commands.send(Command::Seek { session: session(), position: 250.0 }).unwrap();
        std::thread::sleep(Duration::from_millis(200));
        let after_seek = hover(100.0, &mut failures, "after-seek", 2500.0);
        row("after-seek", json!({"ms": after_seek.0, "image": after_seek.1}));
        // Controls hide while watching. Then the pointer comes back.
        std::thread::sleep(Duration::from_secs(14));
        if std::env::var("NAVIGATOR_PREVIEW_WARM").as_deref() == Ok("1") {
            commands.send(preview_warm(session())).unwrap();
            std::thread::sleep(Duration::from_millis(800));
        }
        let after_idle = hover(180.0, &mut failures, "after-idle", 1500.0);
        row("after-idle", json!({"ms": after_idle.0, "image": after_idle.1}));
        let after_idle_uncached = hover(45.0, &mut failures, "after-idle-uncached", 1500.0);
        row("after-idle-uncached", json!({"ms": after_idle_uncached.0, "image": after_idle_uncached.1}));
        drop(hover);
        // Fast scrub: one sweep across the title at the seek bar's 24 ms request
        // interval, each target more than three keyframes past the one before.
        // Reads for passed targets must finish and show before the final
        // target does; a scrub that shows nothing until the pointer stops fails.
        // A new session gives fresh caches, so every picture here is a new read.
        let fast = || "fast-scrub".to_string();
        player.send(Command::Load { session: fast(), url: std::env::var("NAVIGATOR_PREVIEW_LATENCY_FIXTURE").unwrap(), headers: BTreeMap::new(), start_position: 30.0 });
        let deadline = Instant::now() + Duration::from_secs(60);
        loop {
            let value = inbox.recv_timeout(deadline - Instant::now()).expect("Playback must become ready again");
            if value["type"] == "ready" && value["session"] == "fast-scrub" { break; }
        }
        std::thread::sleep(Duration::from_secs(2));
        let position = |value: &Value| value["src"].is_string().then(|| value["position"].as_f64()).flatten()
            .filter(|_| value["type"] == "thumbnail" || value["type"] == "thumbnail-frame")
            .map(|at| (at * 1000.0).round() as i64);
        let known: std::collections::HashSet<i64> = std::iter::from_fn(|| inbox.try_recv().ok())
            .filter_map(|value| position(&value)).collect();
        let mut sweep = Vec::<(Instant, Value)>::new();
        for step in 0..16 {
            request += 1;
            player.send(Command::Thumbnail { session: fast(), request, position: Some(12.0 + step as f64 * 20.0) });
            let until = Instant::now() + Duration::from_millis(24);
            while let Some(left) = until.checked_duration_since(Instant::now()) {
                if let Ok(value) = inbox.recv_timeout(left) { sweep.push((Instant::now(), value)); }
            }
        }
        let stopped = Instant::now();
        let final_reply = |sweep: &[(Instant, Value)]| sweep.iter().position(|(_, v)| v["type"] == "thumbnail" && v["request"] == request);
        while final_reply(&sweep).is_none() && stopped.elapsed() < Duration::from_secs(6) {
            if let Ok(value) = inbox.recv_timeout(Duration::from_millis(20)) { sweep.push((Instant::now(), value)); }
        }
        let reply = final_reply(&sweep);
        let settle = reply.map_or(6000.0, |at| sweep[at].0.saturating_duration_since(stopped).as_secs_f64() * 1000.0);
        let fast_image = reply.is_some_and(|at| sweep[at].1["src"].is_string());
        let target = reply.and_then(|at| position(&sweep[at].1));
        let passed: std::collections::HashSet<i64> = sweep[..reply.unwrap_or(sweep.len())].iter()
            .filter_map(|(_, value)| position(value)).filter(|at| !known.contains(at) && Some(*at) != target).collect();
        row("fast-scrub", json!({"settleMs": settle, "image": fast_image, "passedKeyframesShown": passed.len()}));
        if !fast_image || settle > 1500.0 { failures.push(format!("fast-scrub: image={fast_image} ms={settle:.0}")); }
        if passed.len() < 6 { failures.push(format!("fast-scrub: only {} passed keyframes shown", passed.len())); }
        later.sort_by(f64::total_cmp);
        row("summary", json!({"firstMs": first.0, "laterMedianMs": later[later.len() / 2],
            "jumpFirstMedianMs": jump_firsts[1], "jumpSettleMedianMs": jump_settles[1], "failures": failures}));
        player.begin_shutdown();
        player.join();
        if strict { assert!(failures.is_empty(), "{failures:?}"); }
    }

    #[test]
    #[ignore = "generated synthetic MKV fixtures and pinned libmpv required"]
    fn headless_webdl_preview_formats() {
        use base64::Engine as _;
        use aiostreams_thumbs::{Source, Settings};
        use aiostreams_container::Options;
        let _ = env_logger::try_init();
        let library = std::path::PathBuf::from(std::env::var("NAVIGATOR_TEST_LIBMPV").unwrap());
        aiostreams_thumbs::library_dirs(vec![library.parent().unwrap().to_path_buf()]);
        let directory = std::path::PathBuf::from(std::env::var("NAVIGATOR_TEST_PREVIEW_DIR").unwrap());
        let selected = std::env::var("NAVIGATOR_TEST_PREVIEW_FILE").ok();
        let mut failures = Vec::new();
        // The original indexed decoder does not promise previews for missing
        // or damaged cue tables, or fragmented MP4 without a static index.
        let indexed_formats = ["avc-stereo.mkv", "avc-surround-open-gop.mkv", "avc-bluray-remux.mkv", "avc-front-cues.mkv", "hevc-control.mkv", "avc-tail.mp4", "avc-front.mp4", "avc.mov", "vp9.webm", "avc-long-webdl.mkv"];
        assert!(selected.as_deref().is_none_or(|name| indexed_formats.contains(&name)), "Unknown indexed preview fixture");
        for filename in indexed_formats {
            if selected.as_deref().is_some_and(|name| name != filename) { continue; }
            let long = filename == "avc-long-webdl.mkv";
            if long && selected.is_none() { continue; }
            let fixture = directory.join(filename);
            println!("FORMAT {filename}: {} bytes", std::fs::metadata(&fixture).unwrap().len());
            // Production loads libmpv before opening the sparse decoder.
            // Keep it alive across both diagnostic and real playback reads.
            let mpv = Arc::new(Mpv::new(&library, &[("config", "no"), ("vo", "null"), ("ao", "null"), ("idle", "yes"), ("terminal", "no")]).unwrap());
            // Isolate the container parser and standalone keyframe decoder
            // from the native HTTP relay and video playback.
            match Source::open(fixture.to_str().unwrap(), Options::default()) {
                Ok(mut source) => {
                    println!("INDEX {filename}: {} entries", source.keyframes().entries.len());
                    let mut renderer = source.renderer(Settings { width: 448, quality: 72, ..Settings::default() });
                    for second in [5_u64, 11, 18, 25] {
                        let index = source.keyframes().at(second * 1000);
                        let at = source.keyframes().entries[index].time_ms;
                        match source.packet(index).and_then(|packet| renderer.render(&packet)) {
                            Ok(jpeg) => println!("PACKET {filename} target={second} keyframe={at} jpeg={}", jpeg.len()),
                            Err(error) => panic!("PACKET_ERROR {filename} target={second} keyframe={at}: {error}"),
                        }
                    }
                }
                Err(error) => {
                    panic!("INDEX_ERROR {filename}: {error}");
                }
            }
            // Use the actual Player, including its internal byte relay,
            // readiness gate, preview workers, and published JPEG delivery.
            let extension = filename.rsplit('.').next().unwrap();
            let mime = match extension { "mkv" => "video/x-matroska", "mov" => "video/quicktime", "webm" => "video/webm", _ => "video/mp4" };
            let origin = (!long).then(|| crate::media_cache::tests::Origin::new_typed(std::fs::read(&fixture).unwrap(), mime));
            let url = origin.as_ref().map(|origin| origin.url.replace("/video.mp4", &format!("/video.{extension}")))
                .unwrap_or_else(|| std::env::var("NAVIGATOR_TEST_LONG_PREVIEW_URL").unwrap());
            let (send, inbox) = mpsc::channel();
            let mut player = Player::start(mpv.clone(), move |value| { let _ = send.send(value); }, |_, _| {}).unwrap();
            player.send(Command::Load { session: "webdl-preview".into(), url, headers: BTreeMap::new(), start_position: 0.0 });
            wait_for(&inbox, |v| v["type"] == "ready" && v["session"] == "webdl-preview");
            let ready_at = Instant::now();
            let targets = if long { [1158.0, 5.0, 600.0, 1200.0, 1158.0] } else { [18.0, 5.0, 11.0, 25.0, 18.0] };
            for (index, target) in targets.into_iter().enumerate() {
                let request = index as u64 + 1;
                let started = Instant::now();
                player.send(Command::Thumbnail { session: "webdl-preview".into(), request, position: Some(target) });
                let mut result = None;
                while started.elapsed() < Duration::from_secs(6) {
                    if let Ok(value) = inbox.recv_timeout(Duration::from_millis(100)) {
                        if value["type"] == "thumbnail" && value["request"] == request {
                            result = Some(value);
                            break;
                        }
                    }
                }
                let picture = result.as_ref().and_then(|value| value["src"].as_str());
                let bytes = picture.and_then(|src| {
                    if let Some(data) = src.strip_prefix("data:image/jpeg;base64,") {
                        base64::engine::general_purpose::STANDARD.decode(data).ok()
                    } else {
                        ureq::get(src).call().ok()?.body_mut().read_to_vec().ok()
                    }
                });
                let ok = bytes.as_ref().is_some_and(|bytes| bytes.starts_with(&[0xff, 0xd8, 0xff]));
                println!("PREVIEW {filename} target={target} ok={ok} elapsed_ms={} actual={:?} result={}",
                    started.elapsed().as_millis(), result.as_ref().and_then(|v| v["position"].as_f64()),
                    if result.is_none() { "timeout" } else if picture.is_none() { "unavailable" } else { "image" });
                if ok {
                    let reply = result.as_ref().unwrap();
                    assert_eq!(reply["range"]["start"], reply["position"], "Use the indexed keyframe rather than a secondary decoder");
                    assert!(reply["range"]["end"].as_f64().is_some_and(|end| end > target));
                } else {
                    failures.push(format!("{filename} at {target}s"));
                }
            }
            let position = mpv.get_property("time-pos", Kind::Double).and_then(|value| value.as_f64()).unwrap_or(0.0);
            assert!(position <= ready_at.elapsed().as_secs_f64() + 3.0, "Preview generation must not seek the main playback clock");
            player.begin_shutdown();
            player.join();
            if let Some(origin) = origin {
                println!("ORIGIN {filename}: {} requests, {} bytes", origin.requests.load(Ordering::SeqCst), origin.transferred.load(Ordering::SeqCst));
            }
        }
        assert!(failures.is_empty(), "Native indexed previews failed: {failures:?}");
    }

    #[test]
    #[ignore = "set NAVIGATOR_TEST_LIBMPV and NAVIGATOR_TEST_VIDEO; local HTTP fixture"]
    fn headless_shared_playback_bytes_generate_new_previews_without_refetch() {
        let library = std::path::PathBuf::from(std::env::var("NAVIGATOR_TEST_LIBMPV").unwrap());
        aiostreams_thumbs::library_dirs(vec![library.parent().unwrap().to_path_buf()]);
        let data = std::fs::read(std::env::var("NAVIGATOR_TEST_VIDEO").unwrap()).unwrap();
        let size = data.len();
        let origin = crate::media_cache::tests::Origin::new(data);
        origin.mode.store(5, Ordering::SeqCst);
        let mpv = Arc::new(Mpv::new(&library, &[("config", "no"), ("vo", "null"), ("ao", "null"), ("idle", "yes"), ("terminal", "no")]).unwrap());
        let (send, inbox) = mpsc::channel();
        let mut player = Player::start(mpv.clone(), move |value| { let _ = send.send(value); }, |_, _| {}).unwrap();
        player.send(Command::Load { session: "shared".into(), url: origin.url.clone(), headers: BTreeMap::from([("Authorization".into(), "Bearer private-fixture".into()), ("Origin".into(), "https://provider.example".into())]), start_position: 3.2 });
        player.send(Command::Pause { session: "shared".into() });
        wait_for(&inbox, |v| v["type"] == "ready" && v["session"] == "shared");
        player.send(Command::Thumbnail { session: "shared".into(), request: 1, position: Some(0.5) });
        let first = wait_for(&inbox, |v| v["type"] == "thumbnail" && v["request"] == 1);
        assert!(first["src"].as_str().is_some_and(|src| src.starts_with("http://127.0.0.1:") || src.starts_with("data:image/jpeg;base64,")));
        player.send(Command::Thumbnail { session: "shared".into(), request: 2, position: Some(4.5) });
        let second = wait_for(&inbox, |v| v["type"] == "thumbnail" && v["request"] == 2);
        assert!(second["src"].as_str().is_some_and(|src| src.starts_with("http://127.0.0.1:") || src.starts_with("data:image/jpeg;base64,")));
        assert_ne!(second["position"], first["position"], "Exercise a new keyframe, not JPEG reuse");
        println!("Shared cache: {} origin requests, {} bytes for {} byte video", origin.requests.load(Ordering::SeqCst), origin.transferred.load(Ordering::SeqCst), size);
        assert_eq!(origin.transferred.load(Ordering::SeqCst), size as u64, "Playback, indexing and two NEW preview frames must share a single download");
        assert!(mpv.get_property("time-pos", Kind::Double).unwrap().as_f64().unwrap() >= 3.19);
        player.begin_shutdown(); player.join();
    }

    #[test]
    #[ignore = "set NAVIGATOR_TEST_LIBMPV and NAVIGATOR_TEST_VIDEO; local HTTP fixture"]
    fn headless_shared_source_failure_falls_back_once_at_resume_position() {
        let library = std::path::PathBuf::from(std::env::var("NAVIGATOR_TEST_LIBMPV").unwrap());
        let origin = crate::media_cache::tests::Origin::new(std::fs::read(std::env::var("NAVIGATOR_TEST_VIDEO").unwrap()).unwrap());
        origin.mode.store(3, Ordering::SeqCst);
        let mpv = Arc::new(Mpv::new(&library, &[("config", "no"), ("vo", "null"), ("ao", "null"), ("idle", "yes"), ("terminal", "no")]).unwrap());
        let (send, inbox) = mpsc::channel();
        let mut player = Player::start(mpv.clone(), move |value| { let _ = send.send(value); }, |_, _| {}).unwrap();
        player.send(Command::Load { session: "fallback".into(), url: origin.url.clone(), headers: BTreeMap::new(), start_position: 3.2 });
        player.send(Command::Pause { session: "fallback".into() });
        wait_for(&inbox, |v| {
            assert_ne!(v["type"], "error", "A recoverable local-source failure must not escape to the UI: {v}");
            v["type"] == "ready" && v["session"] == "fallback"
        });
        assert!(mpv.get_property("time-pos", Kind::Double).unwrap().as_f64().unwrap() >= 3.19);
        assert_eq!(mpv.get_property("pause", Kind::Flag), Some(json!(true)));
        assert_eq!(mpv.get_property("path", Kind::String).and_then(|value| value.as_str().map(str::to_owned)), Some(origin.url.clone()));
        player.begin_shutdown(); player.join();
    }

    #[test]
    #[ignore = "set NAVIGATOR_TEST_LIBMPV and NAVIGATOR_TEST_HDR_DIR (pq.mkv, hlg.mkv, sdr.mkv)"]
    fn headless_hdr_metadata_and_sdr_transition() {
        let library = std::env::var("NAVIGATOR_TEST_LIBMPV").unwrap();
        let directory = std::path::PathBuf::from(std::env::var("NAVIGATOR_TEST_HDR_DIR").unwrap());
        let mpv = Arc::new(
            Mpv::new(
                std::path::Path::new(&library),
                &[
                    ("config", "no"),
                    ("vo", "null"),
                    ("ao", "null"),
                    ("idle", "yes"),
                    ("terminal", "no"),
                ],
            )
            .unwrap(),
        );
        let (send, inbox) = mpsc::channel();
        let events = send.clone();
        let mut player = Player::start(
            mpv.clone(),
            move |value| {
                let _ = events.send(value);
            },
            move |gamma, primaries| {
                let _ = send.send(json!({"type":"colour", "gamma":gamma, "primaries":primaries}));
            },
        )
        .unwrap();
        for (file, gamma, primaries) in [
            ("pq", "pq", "bt.2020"),
            ("hlg", "hlg", "bt.2020"),
            ("sdr", "bt.1886", "bt.709"),
        ] {
            player.send(Command::Load {
                session: file.into(),
                url: directory
                    .join(format!("{file}.mkv"))
                    .to_string_lossy()
                    .into_owned(),
                headers: BTreeMap::new(),
                start_position: 0.0,
            });
            wait_for(&inbox, |v| {
                v["type"] == "colour" && v["gamma"] == gamma && v["primaries"] == primaries
            });
        }
        // Exercise the same nonblocking writes used by the main/render thread.
        for (name, value) in [
            ("target-prim", "bt.2020"),
            ("target-trc", "pq"),
            ("target-peak", "812"),
            ("icc-profile", ""),
        ] {
            mpv.set_property_async(name, value).unwrap();
        }
        let until = Instant::now() + Duration::from_secs(3);
        while mpv
            .get_property("target-trc", Kind::String)
            .and_then(|v| v.as_str().map(str::to_owned))
            .as_deref()
            != Some("pq")
        {
            assert!(
                Instant::now() < until,
                "Asynchronous HDR output properties were not applied"
            );
            std::thread::sleep(Duration::from_millis(10));
        }
        for &(name, value) in crate::hdr::SDR_OUTPUT_OPTIONS {
            mpv.set_property_async(name, value).unwrap();
        }
        let until = Instant::now() + Duration::from_secs(3);
        while mpv
            .get_property("target-trc", Kind::String)
            .as_ref()
            .and_then(Value::as_str)
            != Some("srgb")
        {
            assert!(
                Instant::now() < until,
                "SDR transfer was not restored after HDR"
            );
            std::thread::sleep(Duration::from_millis(10));
        }
        assert_eq!(
            mpv.get_property("target-prim", Kind::String)
                .as_ref()
                .and_then(Value::as_str),
            Some("bt.709")
        );
        player.send(Command::Stop {
            session: "sdr".into(),
        });
        wait_for(&inbox, |v| v["type"] == "colour" && v["gamma"].is_null());
        player.begin_shutdown();
        player.join();
    }

    #[test]
    fn bitmap_track_visibility_policy() {
        for codec in ["hdmv_pgs_subtitle", "dvd_subtitle", "dvb_subtitle", "xsub"] {
            assert!(bitmap_subtitles_selected(&json!([{"type":"sub","selected":true,"codec":codec}])));
            assert!(!bitmap_subtitles_selected(&json!([{"type":"sub","selected":false,"codec":codec}])));
        }
        for codec in ["subrip", "ass", "webvtt", "mov_text", "unknown"] {
            assert!(!bitmap_subtitles_selected(&json!([{"type":"sub","selected":true,"codec":codec}])));
        }
        assert!(!bitmap_subtitles_selected(&json!([])));
        assert!(!bitmap_subtitles_selected(&json!([{"type":"audio","selected":true,"codec":"hdmv_pgs_subtitle"}])));
    }

    #[test]
    #[ignore = "set NAVIGATOR_TEST_LIBMPV and NAVIGATOR_TEST_HDR_DIR"]
    fn headless_bitmap_and_text_subtitle_routing() {
        let library = std::env::var("NAVIGATOR_TEST_LIBMPV").unwrap();
        let directory = std::path::PathBuf::from(std::env::var("NAVIGATOR_TEST_HDR_DIR").unwrap());
        let subtitle =
            std::env::temp_dir().join(format!("navigator-subtitles-{}.srt", std::process::id()));
        std::fs::write(
            &subtitle,
            "1\n00:00:00,000 --> 00:00:03,900\nOverlay first line\nOverlay second line\n",
        )
        .unwrap();
        let mpv = Arc::new(
            Mpv::new(
                std::path::Path::new(&library),
                &[
                    ("config", "no"),
                    ("vo", "null"),
                    ("ao", "null"),
                    ("idle", "yes"),
                    ("terminal", "no"),
                ],
            )
            .unwrap(),
        );
        let (send, inbox) = mpsc::channel();
        let mut player = Player::start(
            mpv.clone(),
            move |value| {
                let _ = send.send(value);
            },
            |_, _| {},
        )
        .unwrap();
        assert_eq!(
            mpv.get_property("sub-visibility", Kind::Flag),
            Some(json!(false))
        );
        player.send(Command::Load {
            session: "captions".into(),
            url: directory.join("sdr.mkv").to_string_lossy().into_owned(),
            headers: BTreeMap::new(),
            start_position: 0.0,
        });
        wait_for(&inbox, |v| {
            v["type"] == "loaded" && v["session"] == "captions"
        });
        // A tiny authored PGS display set: opaque white 40x10 bitmap at (20,20).
        // This exercises the actual bundled pgssub decoder without private media.
        let bitmap = std::env::temp_dir().join(format!("navigator-subtitles-{}.sup", std::process::id()));
        let mut sup = Vec::new();
        let mut segment = |kind: u8, data: &[u8]| {
            sup.extend_from_slice(b"PG");
            sup.extend_from_slice(&0u32.to_be_bytes()); // PTS
            sup.extend_from_slice(&0u32.to_be_bytes()); // DTS
            sup.push(kind);
            sup.extend_from_slice(&(data.len() as u16).to_be_bytes());
            sup.extend_from_slice(data);
        };
        segment(0x16, &[0x07,0x80,0x04,0x38,0x10,0,0,0x80,0,0,1,0,0,0,0,0,20,0,20]);
        segment(0x17, &[1,0,0,20,0,20,0,40,0,10]);
        segment(0x14, &[0,0,0,16,128,128,0,1,235,128,128,255]);
        let mut object = vec![0,0,0,0xc0,0,1,0xa8,0,40,0,10]; // 424 bytes: dimensions + RLE
        for _ in 0..10 { object.extend_from_slice(&[1;40]); object.extend_from_slice(&[0,0]); }
        segment(0x15, &object);
        segment(0x80, &[]);
        std::fs::write(&bitmap, sup).unwrap();
        mpv.command(&["sub-add", &bitmap.to_string_lossy(), "select"]).unwrap();
        wait_for(&inbox, |v| v["type"] == "tracks" && bitmap_subtitles_selected(&v["tracks"]));
        assert_eq!(mpv.get_property("sub-visibility", Kind::Flag), Some(json!(true)));
        assert_eq!(mpv.get_property("sub-text", Kind::String).and_then(|v| v.as_str().map(str::to_owned)).unwrap_or_default(), "");
        mpv.command(&["sub-add", &subtitle.to_string_lossy(), "select"])
            .unwrap();
        wait_for(&inbox, |v| v["type"] == "tracks" && v["tracks"].as_array().is_some_and(|tracks| tracks.iter().any(|t| t["selected"] == true && t["codec"] == "subrip")));
        assert_eq!(mpv.get_property("sub-visibility", Kind::Flag), Some(json!(false)));
        wait_for(&inbox, |v| {
            v["type"] == "subtitle"
                && v["text"].as_str().is_some_and(|text| {
                    text.contains("Overlay first line") && text.contains("Overlay second line")
                })
        });
        mpv.set_property("sid", "no").unwrap();
        wait_for(&inbox, |v| v["type"] == "subtitle" && v["text"] == "");
        player.begin_shutdown();
        player.join();
        std::fs::remove_file(subtitle).unwrap();
        std::fs::remove_file(bitmap).unwrap();
    }

    /// Seconds buffered after the clock, read as `videoPreloadAllowed` reads the
    /// native handle: reported ranges replace the single buffered position.
    fn buffered_ahead(state: &Value) -> f64 {
        let position = state["position"].as_f64().unwrap_or(0.0);
        let mut ranges: Vec<(f64, f64)> = match state["bufferedRanges"].as_array() {
            Some(list) => list.iter().filter_map(|range| {
                let (start, end) = (range["start"].as_f64()?, range["end"].as_f64()?);
                (end > start.max(0.0)).then_some((start.max(0.0), end))
            }).collect(),
            None => vec![(0.0, position.max(state["buffered"].as_f64().unwrap_or(0.0)))],
        };
        ranges.sort_by(|a, b| a.0.total_cmp(&b.0));
        let mut merged: Vec<(f64, f64)> = Vec::new();
        for (start, end) in ranges {
            match merged.last_mut() {
                Some(last) if last.1 >= start => last.1 = last.1.max(end),
                _ => merged.push((start, end)),
            }
        }
        merged.iter().find(|range| range.0 <= position && range.1 > position).map_or(0.0, |range| range.1 - position)
    }

    /// Time to the first picture from a slow origin, directly and through
    /// Navigator's real preload cache, plus the buffered-ahead seconds that the
    /// next-episode preload gate reads. Same scenarios as the Aether bridge's
    /// streamPreload test.
    #[test]
    #[ignore = "set NAVIGATOR_TEST_LIBMPV, NAVIGATOR_STREAM_PRELOAD_ORIGIN and NAVIGATOR_STREAM_PRELOAD_SERVER"]
    fn headless_stream_preload() {
        let library = std::path::absolute(std::env::var("NAVIGATOR_TEST_LIBMPV").unwrap()).unwrap();
        #[cfg(windows)]
        crate::platform::prepare_library(&library);
        aiostreams_thumbs::library_dirs(vec![library.parent().unwrap().to_path_buf()]);
        let origin = std::env::var("NAVIGATOR_STREAM_PRELOAD_ORIGIN").unwrap();
        let server = std::env::var("NAVIGATOR_STREAM_PRELOAD_SERVER").unwrap();
        let rounds: u32 = std::env::var("NAVIGATOR_STREAM_PRELOAD_ROUNDS").ok().and_then(|v| v.parse().ok()).unwrap_or(3);
        let bytes: u64 = std::env::var("NAVIGATOR_STREAM_PRELOAD_BYTES").ok().and_then(|v| v.parse().ok()).unwrap_or(8 << 20);
        let engine = match std::env::var("NAVIGATOR_STREAM_PRELOAD_PROFILE") {
            Ok(profile) if !profile.is_empty() => format!("libmpv-{}/{profile}", std::env::consts::OS),
            _ => format!("libmpv-{}", std::env::consts::OS),
        };
        let row = |scenario: &str, mut value: Value| {
            value["engine"] = json!(engine);
            value["scenario"] = json!(scenario);
            println!("STREAM_PRELOAD {value}");
        };
        let prepare = |source: &str| -> (Option<String>, f64) {
            let text = ureq::get(format!("{server}/prepare")).query("url", source).query("bytes", bytes.to_string())
                .call().unwrap().body_mut().read_to_string().unwrap();
            let reply: Value = serde_json::from_str(&text).unwrap();
            let url = reply["token"].as_str().map(|token| format!("{server}/preload?token={token}"));
            (url, reply["ms"].as_f64().unwrap_or(0.0))
        };
        // A fresh player per load, so no relay or demuxer cache carries over.
        let play = |url: &str, start: f64, sample: u32, warm_during: Option<&str>| -> Value {
            let mpv = Arc::new(Mpv::new(&library, &[("config", "no"), ("vo", "null"), ("ao", "null"), ("idle", "yes"), ("terminal", "no")]).unwrap());
            let (send, inbox) = mpsc::channel::<Value>();
            let mut player = Player::start(mpv, move |value| { let _ = send.send(value); }, |_, _| {}).unwrap();
            let began = Instant::now();
            let ms = || began.elapsed().as_secs_f64() * 1000.0;
            player.send(Command::Load { session: "preload".into(), url: url.into(), headers: BTreeMap::new(), start_position: start });
            let (mut loaded, mut ready, mut playing, mut error) = (None, None, None, false);
            let mut state = json!({});
            let deadline = began + Duration::from_secs(90);
            while playing.is_none() && !error {
                let Some(left) = deadline.checked_duration_since(Instant::now()) else { break };
                let Ok(value) = inbox.recv_timeout(left) else { break };
                match value["type"].as_str() {
                    Some("loaded") if loaded.is_none() => loaded = Some(ms()),
                    Some("ready") if ready.is_none() => ready = Some(ms()),
                    Some("error") => error = true,
                    Some("state") => {
                        state = value["state"].clone();
                        if state["position"].as_f64().unwrap_or(0.0) > start + 0.3 { playing = Some(ms()); }
                    }
                    _ => {}
                }
            }
            let mut result = json!({"error": error, "start": start, "loadedMs": loaded, "readyMs": ready, "playingMs": playing});
            if sample > 0 {
                let mut ahead = Vec::new();
                for second in 0..sample {
                    // The next episode warms while this one plays, from the same origin.
                    if second == 4 && let Some(next) = warm_during {
                        player.send(Command::StreamWarm { url: next.into(), headers: BTreeMap::new(), bytes: Some(bytes), start_position: 0.0 });
                    }
                    let until = Instant::now() + Duration::from_secs(1);
                    while let Some(left) = until.checked_duration_since(Instant::now()) {
                        match inbox.recv_timeout(left) {
                            Ok(value) if value["type"] == "state" => state = value["state"].clone(),
                            Ok(_) => {}
                            Err(_) => break,
                        }
                    }
                    ahead.push(buffered_ahead(&state));
                }
                result["ahead"] = json!(ahead);
                result["bufferedRanges"] = state["bufferedRanges"].clone();
                result["buffered"] = state["buffered"].clone();
                result["position"] = state["position"].clone();
            }
            player.begin_shutdown();
            player.join();
            result
        };
        let mut run = 0;
        for round in 1..=rounds {
            for start in [0.0, 200.0] {
                let label = if start > 0.0 { "resume" } else { "start" };
                run += 1;
                let mut direct = play(&format!("{origin}?run={run}"), start, 0, None);
                direct["round"] = json!(round);
                row(&format!("direct-{label}"), direct);
                run += 1;
                let (url, prepare_ms) = prepare(&format!("{origin}?run={run}"));
                let Some(url) = url else {
                    row(&format!("preload-{label}"), json!({"round": round, "prepared": false, "prepareMs": prepare_ms}));
                    continue;
                };
                let mut cached = play(&url, start, 0, None);
                cached["round"] = json!(round);
                cached["prepared"] = json!(true);
                cached["prepareMs"] = json!(prepare_ms);
                cached["bytes"] = json!(bytes);
                row(&format!("preload-{label}"), cached);
                // The relay's own standby source, as a stream-warm command prepares it.
                run += 1;
                let source = format!("{origin}?run={run}");
                let started = Instant::now();
                crate::media_cache::MediaSource::warm(&source, &BTreeMap::new(), Some(bytes), start);
                while !crate::media_cache::MediaSource::warmed(&source) && started.elapsed() < Duration::from_secs(60) {
                    std::thread::sleep(Duration::from_millis(20));
                }
                let (prepared, prepare_ms) = (crate::media_cache::MediaSource::warmed(&source), started.elapsed().as_secs_f64() * 1000.0);
                let mut warmed = play(&source, start, 0, None);
                warmed["round"] = json!(round);
                warmed["prepared"] = json!(prepared);
                warmed["prepareMs"] = json!(prepare_ms);
                warmed["bytes"] = json!(bytes);
                row(&format!("prewarm-{label}"), warmed);
            }
        }
        // The next-episode preload starts only with 20 s buffered after the clock.
        run += 1;
        let next = format!("{origin}?run={}", run + 1);
        let mut buffer = play(&format!("{origin}?run={run}"), 30.0, 25, Some(&next));
        buffer["nextWarmed"] = json!(crate::media_cache::MediaSource::warmed(&next));
        row("buffer-ahead", buffer);
        // The prewarmed next episode, loaded after the current one stops.
        let mut following = play(&next, 0.0, 0, None);
        following["warmedDuringPlayback"] = json!(true);
        row("next-after-prewarm", following);
    }
}
