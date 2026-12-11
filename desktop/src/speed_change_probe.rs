use super::*;
use std::path::Path;

fn write_speed_tone(file: &Path) {
    // eight seconds of a 440 Hz 48 kHz stereo tone, so the audio chain has real samples.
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
    std::fs::write(file, wave).unwrap();
}

/// Pumps mpv events until `until`. While `log` is set, it keeps mpv's audio
/// filter chain messages, which show each rebuild of the chain.
fn pump_speed_events(mpv: &Mpv, until: Instant, restarted: &mut bool, mut log: Option<&mut Vec<String>>) {
    while Instant::now() < until {
        match mpv.wait_event(0.02, |_| false) {
            Some(Event::Log { prefix, text, .. }) => {
                if let Some(log) = log.as_deref_mut() {
                    if ["af", "autoaspeed", "autoconvert", "swresample", "ao"].iter().any(|p| prefix == *p || prefix.starts_with("ao/")) {
                        log.push(format!("[{prefix}] {}", text.trim_end()));
                    }
                }
            }
            Some(Event::PlaybackRestart) => *restarted = true,
            Some(Event::EndFile { reason, error, .. }) => panic!("Playback ended early: {reason} {error:?}"),
            _ => {}
        }
    }
}

/// Plays a tone at 1x, then 2x, then 1x again, like hold-to-2x, and returns
/// the audio chain messages logged during the two switches.
fn speed_change_chain_log(library: &std::path::Path, filters: Option<&str>, file: &std::path::Path) -> Vec<String> {
    let mut options = vec![("config", "no"), ("vo", "null"), ("ao", "null"), ("idle", "yes"), ("terminal", "no")];
    if let Some(filters) = filters {
        options.push(("af", filters));
    }
    let mpv = Mpv::new(library, &options).unwrap();
    mpv.request_log_messages("v").unwrap();
    mpv.command(&["loadfile", &file.to_string_lossy()]).unwrap();
    let after = |ms| Instant::now() + Duration::from_millis(ms);
    let (mut restarted, mut log) = (false, Vec::new());
    let deadline = after(10_000);
    while !restarted {
        assert!(Instant::now() < deadline, "Playback did not start");
        pump_speed_events(&mpv, after(100), &mut restarted, None);
    }
    // let the first audio chain settle before watching the switches.
    pump_speed_events(&mpv, after(500), &mut restarted, None);
    let start = mpv.get_property("time-pos", Kind::Double).and_then(|v| v.as_f64()).unwrap();
    for speed in ["2", "1"] {
        mpv.set_property("speed", speed).unwrap();
        pump_speed_events(&mpv, after(700), &mut restarted, Some(&mut log));
    }
    let end = mpv.get_property("time-pos", Kind::Double).and_then(|v| v.as_f64()).unwrap();
    // 0.7s at 2x plus 0.7s at 1x is about 2.1s of media.
    assert!(end - start > 1.5, "Playback did not advance at the requested speeds: {start} -> {end}");
    let channels = mpv.get_property("audio-out-params/channel-count", Kind::Double).and_then(|v| v.as_f64());
    assert_eq!(channels, Some(2.0), "The audio filters changed the channel layout");
    log
}

// A rebuild of the audio filter chain can stall hold-to-2x on real audio
// devices. CI uses null audio, so check that the chain stays unchanged even
// if the simulated output does not reproduce the hitch.
#[test]
#[ignore = "requires the pinned NAVIGATOR_TEST_LIBMPV library"]
fn speed_change_keeps_audio_chain() {
    let library = std::path::absolute(std::env::var("NAVIGATOR_TEST_LIBMPV").unwrap()).unwrap();
    assert!(library.is_file(), "Missing pinned library: {}", library.display());
    #[cfg(windows)]
    crate::platform::prepare_library(&library);
    let file = std::env::temp_dir().join(format!("navigator-speed-{}.wav", std::process::id()));
    write_speed_tone(&file);
    // the default run is a control: it proves the check can see a rebuild.
    let default_log = speed_change_chain_log(&library, None, &file);
    let fixed_log = speed_change_chain_log(&library, Some(AUDIO_FILTERS), &file);
    let _ = std::fs::remove_file(&file);
    for (name, log) in [("default", &default_log), ("AUDIO_FILTERS", &fixed_log)] {
        println!("{name}: {} audio chain messages during 1x -> 2x -> 1x", log.len());
        for line in log {
            println!("  {line}");
        }
    }
    assert!(!default_log.is_empty(), "mpv's default speed change no longer rebuilds the audio chain, so this check cannot detect a regression");
    assert!(fixed_log.is_empty(), "Changing speed rebuilt the audio chain, which stalls playback: {fixed_log:#?}");
}

// Each source frame moves a white dot exactly one pixel to the right. At 60
// fps its expected speed is 60 px/s, or 120 px/s during hold-to-2x.
const WIDTH: usize = 512;
const HEIGHT: usize = 64;
const FPS: usize = 60;
const WINDOW: Duration = Duration::from_millis(900);
// The hard limit allows for scheduling noise on shared runners. The log
// also reports the actual gap in milliseconds, including much shorter hitches.
const MAX_GAP: Duration = Duration::from_millis(150);

fn write_marker_video(file: &Path) {
    use std::io::{BufWriter, Write};

    let mut video = BufWriter::new(std::fs::File::create(file).unwrap());
    writeln!(video, "YUV4MPEG2 W{WIDTH} H{HEIGHT} F{FPS}:1 Ip A1:1 C420jpeg").unwrap();
    let mut luma = vec![16u8; WIDTH * HEIGHT];
    let chroma = vec![128u8; WIDTH * HEIGHT / 2];
    for frame in 0..8 * FPS {
        luma.fill(16);
        let cx = 16 + frame;
        let cy = HEIGHT / 2;
        for y in cy - 4..=cy + 4 {
            for x in cx - 4..=cx + 4 {
                if x.abs_diff(cx).pow(2) + y.abs_diff(cy).pow(2) <= 16 {
                    luma[y * WIDTH + x] = 235;
                }
            }
        }
        video.write_all(b"FRAME\n").unwrap();
        video.write_all(&luma).unwrap();
        video.write_all(&chroma).unwrap();
    }
    video.flush().unwrap();
}

fn marker_x(pixels: &[u32]) -> Option<usize> {
    // The center row crosses the dot. Ignore the unused fourth RGB0 byte.
    let row = &pixels[HEIGHT / 2 * WIDTH..(HEIGHT / 2 + 1) * WIDTH];
    let (mut sum, mut count) = (0, 0);
    for (x, pixel) in row.iter().enumerate() {
        if pixel.to_ne_bytes()[..3].iter().all(|&channel| channel > 200) {
            sum += x;
            count += 1;
        }
    }
    (count != 0).then(|| sum / count)
}

#[derive(Clone, Copy, Debug)]
struct Marker {
    at: Instant,
    x: usize,
}

#[derive(Debug)]
struct Motion {
    distance: usize,
    max_step: usize,
    max_gap: Duration,
    gap_end: Instant,
}

impl Motion {
    fn between(start: Marker, samples: impl IntoIterator<Item = Marker>, until: Instant) -> (Self, Marker) {
        let mut last = start;
        let mut max_step = 0;
        let mut max_gap = Duration::ZERO;
        let mut gap_end = start.at;
        for sample in samples {
            assert!(sample.x >= last.x, "Marker moved backwards: {last:?} -> {sample:?}");
            // A redraw of the same pixels is not motion.
            if sample.x > last.x {
                max_step = max_step.max(sample.x - last.x);
                let gap = sample.at.duration_since(last.at);
                if gap > max_gap {
                    max_gap = gap;
                    gap_end = sample.at;
                }
                last = sample;
            }
        }
        // Count a stall that hasn't ended by the measurement deadline, too.
        let trailing = until.saturating_duration_since(last.at);
        if trailing > max_gap {
            max_gap = trailing;
            gap_end = until;
        }
        (Self { distance: last.x - start.x, max_step, max_gap, gap_end }, last)
    }
}

fn observe_motion(inbox: &mpsc::Receiver<Marker>, latest: &mut Marker, until: Instant) -> Motion {
    let mut samples = Vec::new();
    while let Some(time_left) = until.checked_duration_since(Instant::now()) {
        match inbox.recv_timeout(time_left) {
            Ok(sample) => samples.push(sample),
            Err(mpsc::RecvTimeoutError::Timeout) => break,
            Err(mpsc::RecvTimeoutError::Disconnected) => panic!("Software renderer stopped"),
        }
    }
    let (motion, last) = Motion::between(*latest, samples, until);
    *latest = last;
    motion
}

#[test]
fn marker_metrics_detect_identical_frames_and_trailing_freezes() {
    let start = Instant::now();
    let sample = |ms, x| Marker { at: start + Duration::from_millis(ms), x };
    let (motion, _) = Motion::between(
        sample(0, 16),
        [sample(16, 17), sample(32, 17), sample(300, 18), sample(316, 18)],
        start + Duration::from_millis(650),
    );
    assert_eq!(motion.distance, 2);
    assert_eq!(motion.max_step, 1);
    assert_eq!(motion.max_gap, Duration::from_millis(350));

    let (motion, _) = Motion::between(
        sample(0, 16),
        [sample(16, 17), sample(32, 17), sample(300, 18), sample(316, 19)],
        start + Duration::from_millis(330),
    );
    assert_eq!(motion.distance, 3);
    assert_eq!(motion.max_step, 1);
    assert_eq!(motion.max_gap, Duration::from_millis(284));
    let (jumped, _) = Motion::between(
        sample(0, 16),
        [sample(16, 17), sample(32, 24)],
        start + Duration::from_millis(48),
    );
    assert_eq!(jumped.distance, 8);
    assert_eq!(jumped.max_step, 7);
    assert_eq!(jumped.max_gap, Duration::from_millis(16));
    assert_eq!(marker_x(&vec![0; WIDTH * HEIGHT]), None);
    let mut pixels = vec![0; WIDTH * HEIGHT];
    pixels[HEIGHT / 2 * WIDTH + 24..=HEIGHT / 2 * WIDTH + 32].fill(u32::MAX);
    assert_eq!(marker_x(&pixels), Some(28));
}

// Ensures the render worker exits even if a measurement assertion fails.
struct StopRenderer(Arc<AtomicBool>);

impl Drop for StopRenderer {
    fn drop(&mut self) {
        self.0.store(true, Ordering::Relaxed);
    }
}

struct MotionCase<'a> {
    label: &'a str,
    filters: Option<&'a str>,
    device_buffer: &'a str,
    audio: bool,
    options: &'a [(&'a str, &'a str)],
    strict: bool,
    pause_control: bool,
}

fn speed_change_motion(
    library: &Path,
    video: &Path,
    tone: &Path,
    case: MotionCase<'_>,
) -> Vec<String> {
    use crate::render::RenderContext;

    let mut options = vec![
        ("config", "no"), ("vo", "libmpv"), ("ao", "null"), ("ao-null-buffer", case.device_buffer),
        ("hwdec", "no"), ("video-sync", "audio"), ("idle", "yes"),
        ("pause", "yes"), ("osc", "no"), ("osd-level", "0"), ("terminal", "no"),
    ];
    if let Some(filters) = case.filters {
        options.push(("af", filters));
    }
    options.extend_from_slice(case.options);
    let mpv = Arc::new(Mpv::new(library, &options).unwrap());
    let label = case.label;
    let version = mpv.get_property("mpv-version", Kind::String).unwrap();
    println!("{label}: mpv={version}, options={options:?}");
    let mut failures = Vec::new();

    std::thread::scope(|scope| {
        let stop = Arc::new(AtomicBool::new(false));
        let worker_stop = stop.clone();
        let _stop = StopRenderer(stop);
        let worker_mpv = mpv.clone();
        let (ready_tx, ready_rx) = mpsc::channel();
        let (marker_tx, marker_rx) = mpsc::channel();
        scope.spawn(move || {
            let mut renderer = RenderContext::new_software(worker_mpv).unwrap();
            let (wake_tx, wake_rx) = mpsc::sync_channel(1);
            renderer.on_update(move || { let _ = wake_tx.try_send(()); });
            let mut pixels = vec![0u32; WIDTH * HEIGHT];
            ready_tx.send(()).unwrap();

            while !worker_stop.load(Ordering::Relaxed) {
                if wake_rx.recv_timeout(Duration::from_millis(50)).is_err() {
                    continue;
                }
                if renderer.update() {
                    // Wait for mpv's target display time, then read the actual
                    // rendered image, not the time-pos playback property.
                    renderer.draw_software(&mut pixels, WIDTH as i32, HEIGHT as i32).unwrap();
                    let at = Instant::now();
                    if let Some(x) = marker_x(&pixels) {
                        if marker_tx.send(Marker { at, x }).is_err() {
                            break;
                        }
                    }
                }
            }
        });
        ready_rx.recv_timeout(Duration::from_secs(10)).expect("Software renderer did not start");
        mpv.command(&["loadfile", &video.to_string_lossy()]).unwrap();
        let deadline = Instant::now() + Duration::from_secs(10);
        loop {
            assert!(Instant::now() < deadline, "Marker video did not load");
            match mpv.wait_event(0.05, |_| false) {
                Some(Event::FileLoaded) => break,
                Some(Event::EndFile { reason, error, .. }) => panic!("Marker video ended early: {reason} {error:?}"),
                _ => {}
            }
        }
        // Load real stereo samples before playback starts so the audio
        // filters and audio-master video scheduling are both active.
        if case.audio {
            mpv.command(&["audio-add", &tone.to_string_lossy(), "select"]).unwrap();
        }
        mpv.set_property("pause", "no").unwrap();
        let mut latest = marker_rx.recv_timeout(Duration::from_secs(10)).expect("No marker pixels rendered");
        let warmup = observe_motion(&marker_rx, &mut latest, Instant::now() + Duration::from_millis(600));
        assert!(warmup.distance > 10, "Marker did not start moving: {warmup:?}");
        let tracks = mpv.get_property("track-list", Kind::Json).unwrap();
        assert_eq!(
            tracks.as_array().unwrap().iter().any(|t| t["type"] == "audio" && t["selected"] == true),
            case.audio,
            "Unexpected audio track selection in {label}"
        );
        if case.audio {
            let channels = mpv.get_property("audio-out-params/channel-count", Kind::Double).and_then(|v| v.as_f64());
            assert_eq!(channels, Some(2.0), "Expected active stereo audio");
        }

        for (phase, speed) in [("baseline", 1), ("hold", 2), ("release", 1)] {
            // Exclude any frames that arrived while reporting the previous
            // phase. Retain the last changed-pixel time for gaps over the switch.
            for sample in marker_rx.try_iter() {
                if sample.x > latest.x {
                    latest = sample;
                }
            }
            let started = Instant::now();
            if phase != "baseline" {
                mpv.set_property("speed", &speed.to_string()).unwrap();
            }
            let command_ms = started.elapsed().as_secs_f64() * 1000.0;
            let motion = observe_motion(&marker_rx, &mut latest, started + WINDOW);
            let expected = FPS as f64 * speed as f64 * WINDOW.as_secs_f64();
            // mpv's reported A/V sync is an estimate derived from its own
            // audio clock, not independent evidence of audible sync.
            let avsync_ms = mpv.get_property("avsync", Kind::Double)
                .and_then(|v| v.as_f64()).map(|seconds| seconds * 1000.0);
            println!(
                "{label} {phase}: marker traveled {} px (expected ~{expected:.0} px), longest stationary interval {:.1} ms (ended {:.1} ms into phase), max source-frame step={}, command={command_ms:.2} ms, estimated avsync_ms={avsync_ms:?}",
                motion.distance,
                motion.max_gap.as_secs_f64() * 1000.0,
                motion.gap_end.saturating_duration_since(started).as_secs_f64() * 1000.0,
                motion.max_step,
            );
            // The default path is a comparison, not a requirement that a
            // virtual audio device exhibit the same hitch as a physical one.
            // Allow scheduling noise on shared CI runners.
            if case.strict || phase == "baseline" {
                if !(expected * 0.7..=expected * 1.3).contains(&(motion.distance as f64)) {
                    failures.push(format!("{label} {phase}: wrong marker speed: {motion:?}"));
                }
                if motion.max_gap >= MAX_GAP {
                    failures.push(format!("{label} {phase}: marker stalled: {motion:?}"));
                }
            }
        }

        if case.pause_control {
            // Positive control: prove a stationary dot is detected even when
            // mpv redraws a paused frame or never emits another render event.
            let started = Instant::now();
            mpv.set_property("pause", "yes").unwrap();
            let paused = observe_motion(&marker_rx, &mut latest, started + Duration::from_millis(400));
            mpv.set_property("pause", "no").unwrap();
            let resumed = observe_motion(&marker_rx, &mut latest, Instant::now() + Duration::from_millis(650));
            let gap = paused.max_gap.max(resumed.max_gap);
            println!(
                "{label} forced pause: longest stationary interval {:.1} ms",
                gap.as_secs_f64() * 1000.0,
            );
            assert!(gap >= MAX_GAP, "The probe did not detect an intentional pause: {paused:?} {resumed:?}");
            assert!(resumed.distance > 10, "The marker did not resume moving: {resumed:?}");
        }
    });
    failures
}

// Share a local deterministic fixture between the regression and diagnostic
// cases; cleanup runs even when one of the checks fails.
struct MarkerFixture {
    root: std::path::PathBuf,
    video: std::path::PathBuf,
    tone: std::path::PathBuf,
}

impl MarkerFixture {
    fn new(tag: &str) -> Self {
        let root = std::env::temp_dir().join(format!("navigator-speed-marker-{tag}-{}", std::process::id()));
        std::fs::create_dir_all(&root).unwrap();
        let fixture = Self {
            video: root.join("marker.y4m"),
            tone: root.join("tone.wav"),
            root,
        };
        write_marker_video(&fixture.video);
        write_speed_tone(&fixture.tone);
        fixture
    }
}

impl Drop for MarkerFixture {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.root);
    }
}

fn test_library() -> std::path::PathBuf {
    let library = std::path::absolute(std::env::var("NAVIGATOR_TEST_LIBMPV").unwrap()).unwrap();
    assert!(library.is_file(), "Missing pinned library: {}", library.display());
    #[cfg(windows)]
    crate::platform::prepare_library(&library);
    library
}

#[test]
#[ignore = "requires the pinned NAVIGATOR_TEST_LIBMPV library"]
fn speed_change_keeps_marker_moving() {
    let library = test_library();
    let fixture = MarkerFixture::new("regression");
    // Compare the null driver's usual 200 ms buffer with a smaller device
    // buffer to see how much of the delay depends on the simulated output.
    let mut failures = Vec::new();
    for buffer in ["0.2", "0.04"] {
        for (name, filters) in [("default", None), ("AUDIO_FILTERS", Some(AUDIO_FILTERS))] {
            let label = format!("null buffer {buffer}s, {name}");
            failures.extend(speed_change_motion(&library, &fixture.video, &fixture.tone, MotionCase {
                label: &label,
                filters,
                device_buffer: buffer,
                audio: true,
                options: &[],
                strict: filters.is_some(),
                pause_control: filters.is_some(),
            }));
        }
    }
    assert!(failures.is_empty(), "Marker motion checks failed:\n{}", failures.join("\n"));
}

// Diagnostic controls, not proposed product settings. Use the platform's
// zero timing offset (macOS and Windows) in every case. This isolates the
// audio clock from the default 50 ms early video submission on other targets.
//
// The null driver has a device queue, and mpv has its own software PCM queue.
// Changing only ao-null-buffer does not reduce both. A real device can impose
// a larger minimum, and tiny software queues can cause audio underruns.
#[test]
#[ignore = "requires the pinned NAVIGATOR_TEST_LIBMPV library"]
fn speed_change_clock_diagnostics() {
    let library = test_library();
    let fixture = MarkerFixture::new("diagnostics");
    let cases: &[(&str, Option<&str>, &str, bool, &[(&str, &str)])] = &[
        ("fixed 200/200ms", Some(AUDIO_FILTERS), "0.2", true, &[("audio-buffer", "0.2")]),
        ("video only", None, "0.2", false, &[]),
        ("fixed 40/40ms", Some(AUDIO_FILTERS), "0.04", true, &[("audio-buffer", "0.04")]),
        ("fixed 20/20ms", Some(AUDIO_FILTERS), "0.02", true, &[("audio-buffer", "0.02")]),
        ("resample 200/200ms", None, "0.2", true, &[("audio-buffer", "0.2"), ("audio-pitch-correction", "no")]),
        ("mc=1 200/200ms", Some(AUDIO_FILTERS), "0.2", true, &[("audio-buffer", "0.2"), ("mc", "1")]),
        ("autosync=10 200/200ms", Some(AUDIO_FILTERS), "0.2", true, &[("audio-buffer", "0.2"), ("autosync", "10")]),
        ("autosync=30 200/200ms", Some(AUDIO_FILTERS), "0.2", true, &[("audio-buffer", "0.2"), ("autosync", "30")]),
    ];
    let mut failures = Vec::new();
    for &(label, filters, device_buffer, audio, options) in cases {
        let mut options = options.to_vec();
        options.push(("video-timing-offset", "0"));
        failures.extend(speed_change_motion(&library, &fixture.video, &fixture.tone, MotionCase {
            label,
            filters,
            device_buffer,
            audio,
            options: &options,
            strict: false,
            pause_control: false,
        }));
    }
    // All cases must play normally before changing speed. Only the separate
    // regression test gates the hold and release phases.
    assert!(failures.is_empty(), "Invalid diagnostic baselines:\n{}", failures.join("\n"));
}
