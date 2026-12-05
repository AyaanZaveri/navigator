//! Preview A/B harness. CI copies this file into a release checkout of
//! `desktop/src` and declares it from `main.rs`, so the same scenarios run on
//! every release. `ab_navigator_latency` drives Navigator's own player and
//! preview pipeline. `ab_aiostreams_direct_latency` drives the upstream
//! AIOStreams `Session` straight against the origin, as AIOStreams' desktop
//! app does, while libmpv plays the same URL directly.
#![allow(dead_code, unused_imports, unused_variables, unused_mut)]
use crate::mpv::{Kind, Mpv};
use crate::player::Player;
use crate::protocol::Command;
use serde_json::{Value, json};
use std::collections::BTreeMap;
use std::sync::{Arc, Mutex, mpsc};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

fn preview_warm(session: String) -> Command { Command::PreviewWarm { session } }

#[test]
#[ignore = "set NAVIGATOR_TEST_LIBMPV and NAVIGATOR_PREVIEW_LATENCY_FIXTURE"]
fn ab_navigator_latency() {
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
    // Watch, pause, then hunt. A person watches for a while, pauses, and
    // then looks for a scene: near the playhead first, then farther away.
    // CI runners cannot play this 4K HEVC title in real time, so playback
    // never buffers ahead while it plays there; paused, the cache fills as on
    // a person's computer. A fresh session, so only frames fetched while watching
    // are cached. "Useful" is the first picture within 20 seconds of the
    // pointer, which the seek bar shows at once; "exact" is the keyframe.
    let watched = || "watched".to_string();
    player.send(Command::Load { session: watched(), url: std::env::var("NAVIGATOR_PREVIEW_LATENCY_FIXTURE").unwrap(), headers: BTreeMap::new(), start_position: 60.0 });
    let deadline = Instant::now() + Duration::from_secs(60);
    loop {
        let value = inbox.recv_timeout(deadline - Instant::now()).expect("Playback must become ready for the watch");
        if value["type"] == "ready" && value["session"] == "watched" { break; }
    }
    let mut watch = Watch::default();
    watch.drain(&inbox, Instant::now() + Duration::from_secs(20));
    player.send(Command::Pause { session: watched() });
    watch.drain(&inbox, Instant::now() + Duration::from_secs(WATCH_SECONDS - 20));
    let grid_frames = watch.frames.len();
    row("watched-grid", json!({"frames": grid_frames, "stalls": watch.stalls, "seconds": WATCH_SECONDS, "aheadAtEnd": watch.ahead}));
    let (mut useful_all, mut exact_all, mut instant_count) = (Vec::new(), Vec::new(), 0);
    for target in HUNT {
        request += 1;
        let near = |at: f64| (at - target).abs() <= 20.0;
        let instant = watch.frames.iter().any(|(_, at)| near(*at));
        let asked = Instant::now();
        let from = watch.frames.len();
        player.send(Command::Thumbnail { session: watched(), request, position: Some(target) });
        let reply = watch.until_reply(&inbox, request, asked + Duration::from_secs(6));
        let useful = if instant { 0.0 } else {
            watch.frames[from..].iter().find(|(_, at)| near(*at)).map_or(6000.0, |(at, _)| (*at - asked).as_secs_f64() * 1000.0)
        };
        let (exact, image) = reply.map_or((6000.0, false), |(at, image)| ((at - asked).as_secs_f64() * 1000.0, image));
        instant_count += instant as usize;
        useful_all.push(useful);
        exact_all.push(exact);
        row("watched-hover", json!({"target": target, "instant": instant, "usefulMs": useful, "exactMs": exact, "image": image}));
        // The person looks at the picture before moving on.
        watch.drain(&inbox, Instant::now() + Duration::from_millis(400));
    }
    useful_all.sort_by(f64::total_cmp);
    exact_all.sort_by(f64::total_cmp);
    row("watched-summary", json!({"instantShare": instant_count as f64 / HUNT.len() as f64,
        "usefulMedianMs": useful_all[useful_all.len() / 2], "exactMedianMs": exact_all[exact_all.len() / 2],
        "gridFrames": grid_frames, "stalls": watch.stalls}));
    // Slow local scrub: a person looks for one shot in a scene, moving one
    // keyframe every 300 ms through 50 seconds. Each frame on the way counts.
    let scene = 270.0..320.0;
    let mut shown_keys = std::collections::HashSet::<i64>::new();
    let mut last_request = request;
    for step in 0..10 {
        request += 1;
        last_request = request;
        player.send(Command::Thumbnail { session: watched(), request, position: Some(272.0 + step as f64 * 5.0) });
        let from = watch.frames.len();
        watch.drain(&inbox, Instant::now() + Duration::from_millis(300));
        shown_keys.extend(watch.frames[from..].iter().filter(|(_, at)| scene.contains(at)).map(|(_, at)| (*at * 1000.0) as i64));
    }
    let stopped = Instant::now();
    let local = watch.until_reply(&inbox, last_request, stopped + Duration::from_secs(6));
    let local_settle = local.map_or(6000.0, |(at, _)| (at - stopped).as_secs_f64() * 1000.0);
    row("local-scrub", json!({"keyframesShownWhileMoving": shown_keys.len(), "settleMs": local_settle, "image": local.is_some_and(|(_, image)| image)}));
    later.sort_by(f64::total_cmp);
    row("summary", json!({"firstMs": first.0, "laterMedianMs": later[later.len() / 2],
        "jumpFirstMedianMs": jump_firsts[1], "jumpSettleMedianMs": jump_settles[1], "failures": failures}));
    player.begin_shutdown();
    player.join();
    if strict { assert!(failures.is_empty(), "{failures:?}"); }
}

const WATCH_SECONDS: u64 = 90;
/// Where a person hunting for a scene points, in order. Playback pauses
/// near 80 s.
const HUNT: [f64; 12] = [70.0, 100.0, 50.0, 130.0, 20.0, 190.0, 160.0, 5.0, 250.0, 110.0, 300.0, 40.0];

/// Frames and playback stalls of the watched session, as they arrive.
#[derive(Default)]
struct Watch {
    frames: Vec<(Instant, f64)>,
    stalls: usize,
    buffering: bool,
    /// Seconds buffered ahead of the playhead in the last state.
    ahead: f64,
}
impl Watch {
    fn note(&mut self, value: &Value) -> Option<(u64, bool)> {
        if value["session"] != "watched" { return None; }
        if (value["type"] == "thumbnail" || value["type"] == "thumbnail-frame") && value["src"].is_string() {
            if let Some(at) = value["position"].as_f64() { self.frames.push((Instant::now(), at)); }
        }
        if value["type"] == "state" {
            let now = value["state"]["buffering"].as_bool().unwrap_or(false);
            if now && !self.buffering { self.stalls += 1; }
            self.buffering = now;
            if let (Some(end), Some(at)) = (value["state"]["buffered"].as_f64(), value["state"]["position"].as_f64()) { self.ahead = end - at; }
        }
        (value["type"] == "thumbnail").then(|| value["request"].as_u64().map(|id| (id, value["src"].is_string()))).flatten()
    }
    fn drain(&mut self, inbox: &mpsc::Receiver<Value>, until: Instant) {
        while let Some(left) = until.checked_duration_since(Instant::now()) {
            match inbox.recv_timeout(left) {
                Ok(value) => { self.note(&value); }
                Err(mpsc::RecvTimeoutError::Timeout) => {}
                Err(_) => return,
            }
        }
    }
    /// Waits for the reply to `request`: when it came, and whether it had a picture.
    fn until_reply(&mut self, inbox: &mpsc::Receiver<Value>, request: u64, until: Instant) -> Option<(Instant, bool)> {
        loop {
            let left = until.checked_duration_since(Instant::now())?;
            let value = inbox.recv_timeout(left).ok()?;
            if let Some((id, image)) = self.note(&value) {
                if id == request { return Some((Instant::now(), image)); }
            }
        }
    }
}

/// Upstream AIOStreams thumbnails with no relay: one `Session` with its default
/// settings reads keyframes from the origin over its own connections.
struct Direct {
    session: aiostreams_thumbs::Session,
    inbox: mpsc::Receiver<(Instant, u64)>,
    shown: Option<u64>,
    seen: Vec<(Instant, u64)>,
}
impl Direct {
    fn open(url: &str) -> Direct {
        let (send, inbox) = mpsc::channel();
        let send = Mutex::new(send);
        let session = aiostreams_thumbs::Session::open(
            url,
            aiostreams_container::Options::default(),
            aiostreams_thumbs::Settings::default(),
            move |thumbnail| { let _ = send.lock().unwrap().send((Instant::now(), thumbnail.time_ms)); },
        ).expect("The direct session must open the fixture");
        Direct { session, inbox, shown: None, seen: Vec::new() }
    }
    fn key(&self, seconds: f64) -> u64 {
        let keys = self.session.keyframes();
        keys.entries[keys.at((seconds * 1000.0) as u64)].time_ms
    }
    /// Asks for a position as a seek bar does. True when its keyframe is on screen at once.
    fn ask(&mut self, seconds: f64) -> (u64, bool) {
        let key = self.key(seconds);
        if self.shown == Some(key) { return (key, true); }
        if let Some(thumbnail) = self.session.want((seconds * 1000.0) as u64, self.shown) {
            self.shown = Some(thumbnail.time_ms);
            self.seen.push((Instant::now(), thumbnail.time_ms));
            return (key, true);
        }
        (key, false)
    }
    fn pump(&mut self, until: Instant) {
        while let Some(left) = until.checked_duration_since(Instant::now()) {
            match self.inbox.recv_timeout(left) {
                Ok((at, key)) => { self.shown = Some(key); self.seen.push((at, key)); }
                Err(_) => break,
            }
        }
    }
    /// Waits up to `limit` for `key` to arrive after `from` in `seen`.
    fn wait_key(&mut self, key: u64, from: usize, limit: Duration) -> Option<Instant> {
        let deadline = Instant::now() + limit;
        loop {
            if let Some((at, _)) = self.seen[from..].iter().find(|(_, k)| *k == key) { return Some(*at); }
            let left = deadline.checked_duration_since(Instant::now())?;
            match self.inbox.recv_timeout(left) {
                Ok((at, k)) => { self.shown = Some(k); self.seen.push((at, k)); }
                Err(_) => return None,
            }
        }
    }
    fn hover(&mut self, seconds: f64) -> (f64, bool) {
        let started = Instant::now();
        let from = self.seen.len();
        let (key, now) = self.ask(seconds);
        if now { return (started.elapsed().as_secs_f64() * 1000.0, true); }
        match self.wait_key(key, from, Duration::from_secs(6)) {
            Some(at) => ((at - started).as_secs_f64() * 1000.0, true),
            None => (6000.0, false),
        }
    }
}

#[test]
#[ignore = "set NAVIGATOR_TEST_LIBMPV and NAVIGATOR_PREVIEW_LATENCY_FIXTURE"]
fn ab_aiostreams_direct_latency() {
    let library = std::path::absolute(std::env::var("NAVIGATOR_TEST_LIBMPV").unwrap()).unwrap();
    aiostreams_thumbs::library_dirs(vec![library.parent().unwrap().to_path_buf()]);
    let url = std::env::var("NAVIGATOR_PREVIEW_LATENCY_FIXTURE").unwrap();
    let engine = match std::env::var("NAVIGATOR_PREVIEW_PROFILE") {
        Ok(profile) if !profile.is_empty() => format!("aiostreams-direct-{}/{profile}", std::env::consts::OS),
        _ => format!("aiostreams-direct-{}", std::env::consts::OS),
    };
    let row = |scenario: &str, mut value: Value| {
        value["engine"] = json!(engine);
        value["scenario"] = json!(scenario);
        println!("PREVIEW_LATENCY {value}");
    };
    // Playback reads the same origin directly, so previews share its bandwidth.
    let mpv = Arc::new(Mpv::new(&library, &[("config", "no"), ("vo", "null"), ("ao", "null"), ("idle", "yes"), ("terminal", "no"), ("start", "30")]).unwrap());
    let stop = Arc::new(AtomicBool::new(false));
    let drain = {
        let (mpv, stop) = (mpv.clone(), stop.clone());
        std::thread::spawn(move || while !stop.load(Ordering::Relaxed) { let _ = mpv.wait_event(0.2, |_| false); })
    };
    let playing = |mpv: &Mpv| {
        let deadline = Instant::now() + Duration::from_secs(60);
        while Instant::now() < deadline {
            if mpv.get_property("time-pos", Kind::Double).and_then(|v| v.as_f64()).is_some_and(|at| at > 30.0) { return; }
            std::thread::sleep(Duration::from_millis(50));
        }
        panic!("Direct playback must start");
    };
    mpv.command(&["loadfile", url.as_str()]).unwrap();
    // The index opens while playback starts, as Navigator's previews do.
    let opening = { let url = url.clone(); std::thread::spawn(move || Direct::open(&url)) };
    playing(&mpv);
    let mut direct = opening.join().unwrap();
    std::thread::sleep(Duration::from_secs(2));
    let mut failures = Vec::<String>::new();
    let mut check = |scenario: &str, (ms, image): (f64, bool), limit: f64, failures: &mut Vec<String>| {
        if !image || ms > limit { failures.push(format!("{scenario}: image={image} ms={ms:.0} limit={limit}")); }
    };
    let first = direct.hover(200.0);
    row("first-hover", json!({"ms": first.0, "image": first.1}));
    check("first-hover", first, 1500.0, &mut failures);
    let intra = direct.hover(204.0);
    row("cached-intra-gop", json!({"ms": intra.0, "image": intra.1}));
    let mut later = Vec::new();
    for target in [240.0, 90.0, 300.0, 150.0, 270.0, 120.0] {
        let result = direct.hover(target);
        later.push(result.0);
        row("later-hover", json!({"ms": result.0, "image": result.1, "target": target}));
        check("later-hover", result, 1500.0, &mut failures);
    }
    let rounds: [([f64; 7], [f64; 6], std::ops::Range<f64>); 3] = [
        ([155.0, 160.0, 165.0, 170.0, 175.0, 180.0, 185.0], [306.0, 308.0, 311.0, 313.0, 316.0, 318.0], 305.0..320.0),
        ([205.0, 210.0, 215.0, 220.0, 225.0, 230.0, 235.0], [126.0, 128.0, 131.0, 133.0, 136.0, 138.0], 125.0..140.0),
        ([245.0, 250.0, 255.0, 260.0, 265.0, 280.0, 285.0], [96.0, 98.0, 101.0, 103.0, 106.0, 108.0], 95.0..110.0),
    ];
    let (mut jump_firsts, mut jump_settles) = (Vec::new(), Vec::new());
    for (round, (flick, scrub, area)) in rounds.into_iter().enumerate() {
        for target in flick { direct.ask(target); direct.pump(Instant::now() + Duration::from_millis(30)); }
        let jumped = Instant::now();
        let from = direct.seen.len();
        let mut last = (0, false);
        let mut asked_at = from;
        for target in scrub {
            asked_at = direct.seen.len();
            last = direct.ask(target);
            direct.pump(Instant::now() + Duration::from_millis(50));
        }
        let stopped = Instant::now();
        let settled = if last.1 { Some(stopped) } else { direct.wait_key(last.0, asked_at, Duration::from_secs(6)) };
        let in_area = |key: u64| area.contains(&(key as f64 / 1000.0));
        let first_new = direct.seen[from..].iter().find(|(_, k)| in_area(*k)).map_or(6000.0, |(at, _)| (*at - jumped).as_secs_f64() * 1000.0);
        let during = direct.seen[from..].iter().filter(|(at, k)| in_area(*k) && *at <= stopped).count();
        let settle = settled.map_or(6000.0, |at| at.saturating_duration_since(stopped).as_secs_f64() * 1000.0);
        jump_firsts.push(first_new);
        jump_settles.push(settle);
        row("jump-scrub", json!({"round": round + 1, "firstMs": first_new, "settleMs": settle, "image": settled.is_some(), "picturesInNewArea": during}));
        direct.pump(Instant::now() + Duration::from_millis(1500));
    }
    jump_firsts.sort_by(f64::total_cmp);
    jump_settles.sort_by(f64::total_cmp);
    let from = direct.seen.len();
    let mut last = (0, false);
    let mut asked_at = from;
    for step in 0..30 {
        asked_at = direct.seen.len();
        last = direct.ask(62.0 + step as f64 * 9.1);
        direct.pump(Instant::now() + Duration::from_millis(70));
    }
    let stopped = Instant::now();
    let settled = if last.1 { Some(stopped) } else { direct.wait_key(last.0, asked_at, Duration::from_secs(6)) };
    let shown = direct.seen[from..].iter().filter(|(at, _)| *at <= stopped).count();
    let settle = settled.map_or(6000.0, |at| at.saturating_duration_since(stopped).as_secs_f64() * 1000.0);
    row("continuous-scrub", json!({"settleMs": settle, "image": settled.is_some(), "picturesDuringMotion": shown}));
    mpv.command(&["seek", "250", "absolute"]).unwrap();
    std::thread::sleep(Duration::from_millis(200));
    let after_seek = direct.hover(100.0);
    row("after-seek", json!({"ms": after_seek.0, "image": after_seek.1}));
    std::thread::sleep(Duration::from_secs(14));
    let after_idle = direct.hover(180.0);
    row("after-idle", json!({"ms": after_idle.0, "image": after_idle.1}));
    let after_idle_uncached = direct.hover(45.0);
    row("after-idle-uncached", json!({"ms": after_idle_uncached.0, "image": after_idle_uncached.1}));
    // Fast scrub on fresh caches: a new session, as the Navigator harness reloads.
    drop(direct);
    let mut fresh = Direct::open(&url);
    std::thread::sleep(Duration::from_secs(2));
    let from = fresh.seen.len();
    let mut last = (0, false);
    let mut asked_at = from;
    for step in 0..16 {
        asked_at = fresh.seen.len();
        last = fresh.ask(12.0 + step as f64 * 20.0);
        fresh.pump(Instant::now() + Duration::from_millis(24));
    }
    let stopped = Instant::now();
    let settled = if last.1 { Some(stopped) } else { fresh.wait_key(last.0, asked_at, Duration::from_secs(6)) };
    let reply_at = settled.unwrap_or(stopped);
    let passed: std::collections::HashSet<u64> = fresh.seen[from..].iter()
        .filter(|(at, k)| *at < reply_at && *k != last.0).map(|(_, k)| *k).collect();
    let settle = settled.map_or(6000.0, |at| at.saturating_duration_since(stopped).as_secs_f64() * 1000.0);
    row("fast-scrub", json!({"settleMs": settle, "image": settled.is_some(), "passedKeyframesShown": passed.len()}));
    later.sort_by(f64::total_cmp);
    row("summary", json!({"firstMs": first.0, "laterMedianMs": later[later.len() / 2],
        "jumpFirstMedianMs": jump_firsts[1], "jumpSettleMedianMs": jump_settles[1], "failures": failures}));
    stop.store(true, Ordering::Relaxed);
    let _ = drain.join();
}
