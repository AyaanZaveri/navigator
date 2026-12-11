# Playback rate changes and the audio clock

## Scope

Navigator's hold gesture requests 2x speed on press and restores the saved
rate on release. The steady-playing path sends one rate property change each
time. It does not seek, pause, replace the media, or reopen the renderer.

The test in `desktop/src/speed_change_probe.rs` bypasses the application
and calls libmpv directly. It uses a local 60 fps video with a white dot that
moves one pixel per source frame, a stereo tone, and libmpv's software render
API. The time and position of each distinct rendered dot establish frame
gaps, distance, and the largest observed source-frame step. A deliberate pause checks the
detector. This is not a measurement of audible A/V sync or physical display
presentation.

## Root cause

The pinned macOS libmpv is based on mpv revision `9aeb21d5b`
(v0.41.0-dev). The Linux system library and the upstream master also contain
the clock calculation below.

1. [The speed update](https://github.com/mpv-player/mpv/blob/9aeb21d5b/player/audio.c#L196-L203)
   sets both `audio_speed` and `video_speed` immediately. It updates audio
   filters, but samples at the previous speed remain in the output queues.
2. [The queue delay](https://github.com/mpv-player/mpv/blob/9aeb21d5b/audio/out/buffer.c#L295-L317)
   includes both the driver delay and pending software PCM, in wall seconds.
3. [The audio clock](https://github.com/mpv-player/mpv/blob/9aeb21d5b/player/audio.c#L652-L667)
   calculates the playing media timestamp by subtracting the queue delay
   multiplied by the **current** audio speed from the last written timestamp.
4. [The video scheduler](https://github.com/mpv-player/mpv/blob/9aeb21d5b/player/video.c#L638-L675)
   sets the next frame's wait to the queue delay minus the accumulated media
   delay divided by the **current** video speed.
5. [The audio enqueue path](https://github.com/mpv-player/mpv/blob/9aeb21d5b/player/audio.c#L747-L764)
   increments the accumulated media delay using the current speed, even
   though the frame has its own effective sample rate.

The queue is not homogeneous during a live speed change. The rate used
to generate already queued audio cannot change retroactively.

For example, suppose the last written media timestamp is 10.4 s, 400 ms of
audio from 1x playback remains queued, and the audible timestamp is 10.0 s.
Changing the requested rate to 2x does not change those queued samples. The
audio clock nevertheless estimates 10.4 - 2 * 0.4 = 9.6 s.
The video scheduler may calculate 0.4 - 0.4 / 2 = 0.2 s of extra wait.
The reverse transition can cause the video to catch up too quickly.

The normal 200 ms software buffer and the simulated 200 ms null device
buffer can together account for roughly 400 ms of queued audio. The
[software buffer allocation](https://github.com/mpv-player/mpv/blob/9aeb21d5b/audio/out/ao.c#L253-L264)
is at least as large as the negotiated device buffer. Reducing only
`ao-null-buffer` does not reduce mpv's software buffer.

The always-on `scaletempo2,format=format=float` filter prevents the audio
filter chain from changing at 1x. That remains useful. It does not correct
the audio clock or video deadline calculation.

This is a known upstream problem. An mpv contributor identified the exact
video scheduler calculation in
[PR #14058](https://github.com/mpv-player/mpv/pull/14058#issuecomment-2422472528).
The PR was closed without merging. Its proposed audio timeline
[commit](https://github.com/mpv-player/mpv/commit/d51720850ee45fe54c8801d7548d90c18c25839b)
covers part of the pull-audio path. It does not solve the push-audio path or
the video scheduler calculation. See also
[the speed-change tracking issue](https://github.com/mpv-player/mpv/issues/13694)
and [issue #14483](https://github.com/mpv-player/mpv/issues/14483).

## Diagnostic results

[CI run 48715659956](https://github.com/AyaanZaveri/navigator/actions/runs/48715659956)
used the pinned mpv v0.41.0-dev-g9aeb21d5b on macOS and Windows and
system mpv 0.37.0 on Linux. The diagnostic sets `video-timing-offset=0`
to match Navigator's shipping macOS and Windows configurations. The
workload and renderer stay the same across cases. The rate property call
returned within 0.40 ms in every case.

The table gives the longest interval without marker movement after the
1x to 2x command. Smaller is better. Buffer lengths list the configured
device and software queues respectively.

| Case | macOS | Windows | Linux |
| --- | ---: | ---: | ---: |
| Persistent filter, 200/200 ms | 164.1 ms | 184.6 ms | 187.9 ms |
| Video only (no audio clock) | 45.0 ms | 16.8 ms | 16.6 ms |
| Persistent filter, 40/40 ms | 58.9 ms | 47.4 ms | 55.6 ms |
| Persistent filter, 20/20 ms | 39.6 ms | 25.7 ms | 25.6 ms |
| Pitch correction off, 200/200 ms | 236.4 ms | 239.7 ms | 194.7 ms |
| `mc=1`, 200/200 ms | 257.1 ms | 184.7 ms | 188.2 ms |
| `autosync=10`, 200/200 ms | 106.6 ms | 184.3 ms | 194.9 ms |
| `autosync=30`, 200/200 ms | 109.3 ms | 183.5 ms | 185.8 ms |

The expected marker distances over each 900 ms phase are 54 px at 1x
and 108 px at 2x. With the persistent filter and both buffers at 200 ms,
the dot travels 86 to 90 px during the hold and 74 to 76 px after release.
The maximum observed source-frame step during release is 20 to 22 frames
(333 to 367 ms of source time).

With both buffers at 40 ms, hold distance is 101 to 104 px and release
distance is 50 to 58 px. With the audio track removed, hold distance is
107 to 109 px and release distance is 54 to 56 px.

A 20 ms setting reduces the gap further, but the macOS run also advances
only 44 px during its normal-speed baseline (expected 54 px). The test
does not separate scheduling jitter from insufficient audio buffering.
The [mpv manual](https://mpv.io/manual/stable/#options-audio-buffer) warns
that a smaller software buffer can cause dropouts and describes this
option as a testing control. The simulated device buffer setting has no
effect on a real audio driver.

Neither disabling pitch correction nor increasing sync correction fixes
both the freeze and the rate overshoot. Autosync reduces some frame
jumps, but does not fix the clock equation. A reported A/V sync value
after 900 ms cannot establish the audible sync during the transition.

All desktop unit tests and all diagnostic baselines pass. The audio
chain test still detects 14 chain messages with the default filters and
zero with the persistent filter. The strict marker regression remains
red on all three platforms with the normal buffers. These are software
render and null-output results, not hardware playback measurements.

## How other engines handle the transition

These are architectural observations from source code or public APIs, not
measured latency results on the same video.

| Engine | Clock and rate change |
| --- | --- |
| Chromium | [AudioClock](https://github.com/chromium/chromium/blob/main/media/filters/audio_clock.cc) tracks runs of output frames and their actual rate. The renderer maps playback position through the runs. [Change 5690689](https://chromium-review.googlesource.com/5690689) uses actual WSOLA input consumption instead of nominal rate. |
| Firefox | [AudioStream / FrameHistory](https://firefox-source-docs.mozilla.org/media/AudioStream.html) maps the hardware playback cursor through rate-tagged output frames. SoundTouch drains the old-rate tail before the normal-speed path. |
| Android Media3 | [DefaultAudioSink](https://github.com/androidx/media/blob/release/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/audio/DefaultAudioSink.java) drains audio processors, records media-time and output-frame checkpoints, and applies new playback parameters at each checkpoint. Its optional platform playback parameters move rate adjustment closer to the mixer but depend on device support. Navigator's Expo Video adapter uses software pitch preservation. |
| WebKit | The [Cocoa backend](https://github.com/WebKit/WebKit/blob/main/Source/WebCore/platform/graphics/avfoundation/objc/MediaPlayerPrivateAVFoundationObjC.mm) delegates to AVPlayer. The [GStreamer backend](https://github.com/WebKit/WebKit/blob/main/Source/WebCore/platform/graphics/gstreamer/MediaPlayerPrivateGStreamer.cpp) attempts supported instant rate changes and falls back to a seek. |
| Apple AVPlayer | [Rate/time/host-time API](https://developer.apple.com/documentation/avfoundation/avplayer/setrate(_:time:athostime:)) exposes coordinated timebase changes. The internal audio queue handling is not public. |
| Navigator Aether | AetherEngine 7.76.0 (desktop/Expo) and 7.79.1 (native Apple) keep one AVSampleBufferAudioRenderer and AVSampleBufferRenderSynchronizer, pin the pitch algorithm while stopped, and change synchronizer rate at its current media time. Source: `Audio/AudioOutput.swift`, `AudioRatePolicy.swift`. |
| Navigator WebGPU | The pinned @aiostreams/webgpu-player 0.5.2 custom audio path queues unstretched audio. `WsolaTimeStretcher` produces output near the AudioWorklet render callback and tracks actual input consumed and each block's rendered rate. Source: `EmbeddedPlayer.js`. Its browser-decoder path uses HTMLMediaElement instead. |
| VLC | [Audio filters](https://github.com/videolan/vlc/blob/master/src/audio_output/filters.c) change the rate filter's input rate. [Audio output](https://github.com/videolan/vlc/blob/master/src/audio_output/dec.c) updates timing with a rate anchor. |
| GStreamer | [Instant rate change](https://gstreamer.freedesktop.org/documentation/additional/design/seeking.html) coordinates all clocked elements at an agreed running time without a flush seek. |
| FFplay | [Reference player](https://github.com/FFmpeg/FFmpeg/blob/master/fftools/ffplay.c) anchors the media clock when changing its slope. The simple SDL output queue estimate is not a comprehensive pitch-preserving rate-change implementation. |

Native Apple and mobile iOS use AVPlayer or Aether. Android uses Media3
through Expo Video. The Expo Aether route currently disables rate control.
The desktop libmpv route is the affected path in this test. No different
engine has been shown to be stall-free on the same fixture or hardware.

## Correct engine-level design

Track the real rate of audio that has already been processed. Do not use
the requested rate to convert the entire queue.

- Record PCM segments at the final audio queue boundary. Each segment has
  an output sample count, sample rate, effective media rate, and source
  timestamp. mpv already provides the frame-local information in
  [mp_aframe](https://github.com/mpv-player/mpv/blob/9aeb21d5b/audio/aframe.c#L349-L383).
- Determine the current output sample position from the device playback
  cursor or measured device and software queue delay. Map that position
  through the rate segments, accounting for pending and partial frames.
- Update `playing_audio_pts()` from that mapping. Use the same mapping
  to convert the video scheduler's media-time distance to a wall-time
  deadline. Increment media delay with `mp_aframe_duration()`, not the
  newest global speed.
- Preserve the rate ledger across normal pause/resume. Reset or explicitly
  mark discontinuities for flushes, seeks, track changes, sample-rate and
  device changes, gapless transitions, underrun silence and EOF. Cover both
  push and pull audio drivers.
- Keep pitch correction and the output format stable.

For a continuous queue, calculate the pending media duration by walking
backward from the last written sample through the recorded rate segments.
For each segment, multiply only its remaining wall duration by that
segment's effective rate. Subtract the sum from the written media
timestamp. To schedule video, map its media timestamp forward through
those same segments to a wall-clock deadline. This replaces both
multiplications/divisions by one global rate.

This removes the false clock jump. It does not make audio already submitted
to hardware change speed. A synchronized transition can wait for those old
samples to play while video continues at their effective rate.

For a faster audible response, keep decoded **source** audio buffered but
perform time stretching closer to the sink. Keep only a small amount of
processed PCM ahead of the device. A bounded high-priority audio worker
or real-time-safe callback can implement this, depending on the backend.
The device still determines a minimum response time. Avoid flushing loaded
PCM unless the engine can replace it without a gap, click or timestamp jump.

A proper change requires an upstream libmpv patch (or a maintained fork),
not a WebView timing tweak. Navigator currently pins AIOStreams/libs for
Windows and macOS and uses system libmpv on Linux. Updating the library
pin and packaging is separate work.

## Validation requirements

- Unit-test rate segments at 1x, 2x and mixtures, partial consumption,
  repeated switches, variable sample rate, and clock resets.
- Verify the moving-marker frame gap, position, and source-frame skips
  across rate changes. Test the requested rate separately from when the
  new rate reaches the output cursor.
- Use time-coded audio and video markers with captured output PCM to
  verify actual A/V sync and audio continuity. The constant tone,
  `avsync` property, and null audio driver alone cannot prove either.
- Validate negotiated driver buffering, underruns, pause/resume, seeking,
  multichannel audio, subtitles, and gapless transitions on real devices.
  CoreAudio, WASAPI, Linux audio outputs and Bluetooth have different
  hardware minimums. Do not adopt lower global buffers, aggressive A/V
  correction or desynchronized video just to pass the pixel test.
