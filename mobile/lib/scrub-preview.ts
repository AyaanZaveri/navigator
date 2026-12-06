import type { NativePreviewSource, PreviewStill } from './native-preview';
import {
  createPlaybackPreviewPipeline,
  playbackPreviewTime,
  previewScrubStep,
  selectNearbyScrubPreview,
  type PlaybackPreview,
} from './playback-preview';

/** The seek bar sends at most one target in this interval. */
export const SCRUB_COALESCE_MS = 60;
const WARM_DELAY_MS = 800;
/** While the finger rests without its own picture, look for a closer one this often. */
const NEAREST_POLL_MS = 150;
/** Two failed reads with no picture at all mean this device cannot decode the title. */
const NATIVE_MISSES = 2;
/**
 * While the finger keeps moving, one native read runs at a time and finishes
 * before the next starts. A newer target would make the reader cancel it,
 * so a steady drag would show nothing until the finger stopped. A finger
 * that rests this long away from the running read gets its own read at once.
 */
export const SCRUB_REST_MS = 120;

export type ScrubImage = { width: number; height: number };
export type PreviewSourceUrl = { uri: string; headers?: Record<string, string> };
type OpenNative<T> = (uri: string, headers: Record<string, string> | undefined, playhead: number) => Promise<NativePreviewSource<T> | null>;

type Options<T extends ScrubImage> = {
  duration: number;
  /**
   * An HTTP(S) title for the native preview module, which reads keyframes
   * from the origin. Without it, or when the module cannot read the title,
   * the previews use `extract`.
   */
  source?: PreviewSourceUrl | null;
  /** The playhead when the previews open. The background grid starts there. */
  playhead?: number;
  /** Without an extractor or a native source, the scrub only reports targets. */
  extract?: (time: number) => Promise<T | null>;
  /** The picture to show changed. `exact` is true when it answers `target`. */
  onDisplay: (preview: PlaybackPreview<T> | null, exact: boolean, target: number | null) => void;
  /** A coalesced target reached the previews, for the time label. */
  onTarget?: (time: number) => void;
  /** The first frame decoded before any scrub, which gives the picture size. */
  onWarm?: (preview: PlaybackPreview<T>) => void;
  now?: () => number;
  /** For tests. */
  openNative?: OpenNative<T>;
};

function decodedBytes(frame: ScrubImage): number {
  return frame.width > 0 && frame.height > 0 ? frame.width * frame.height * 4 : 320 * 180 * 4;
}

/**
 * How far from the finger a picture may be and still show while the exact
 * one loads, as on desktop: 20 to 90 seconds, 1% of the title.
 */
export function nearbyWithin(duration: number): number {
  return Math.min(90, Math.max(20, duration * 0.01));
}

/** Zero when the still shows `time`, else the seconds to its nearer edge. */
function stillDistance(still: { start: number; end: number }, time: number): number {
  if (time >= still.start && time < still.end) return 0;
  return Math.min(Math.abs(still.start - time), Math.abs(still.end - time));
}

/**
 * The seek bar's preview logic without React, so the seek bar and the CI
 * preview benchmark run the same code. `move` is a pointer position while a
 * finger is on the bar, and `release` is the finger leaving it.
 */
export function createScrubPreview<T extends ScrubImage>(options: Options<T>) {
  const now = options.now ?? Date.now;
  const duration = Math.max(1, Math.floor(options.duration));
  const step = previewScrubStep(duration);
  const nearby = Math.max(10, step * 3);
  const within = nearbyWithin(duration);
  const playhead = Number.isFinite(options.playhead) ? Math.max(0, options.playhead ?? 0) : 0;
  let mode: 'opening' | 'native' | 'fallback' = options.source ? 'opening' : 'fallback';
  let native: NativePreviewSource<T> | null = null;
  let nativeMisses = 0;
  // The fallback shows a PlaybackPreview; the native path also knows its interval.
  let shown: PlaybackPreview<T> | null = null;
  let still: (PreviewStill<T> & { preview: PlaybackPreview<T> }) | null = null;
  let exactFor: number | null = null;
  let target: number | null = null;
  let queued: number | null = null;
  let timer: ReturnType<typeof setTimeout> | null = null;
  let poll: ReturnType<typeof setTimeout> | null = null;
  let rest: ReturnType<typeof setTimeout> | null = null;
  /** The native read in progress. Only the newest read may start the next. */
  let reading: { id: number; time: number } | null = null;
  let readCount = 0;
  let warmTimer: ReturnType<typeof setTimeout> | null = null;
  let lastDispatch = 0;
  let active = false;
  let closed = false;

  const key = (time: number) => playbackPreviewTime(time, duration, false, step);

  function show(candidate: PlaybackPreview<T> | null) {
    if (target === null) return;
    const next = selectNearbyScrubPreview(shown, candidate, target, nearby);
    if (next === shown) return;
    shown = next;
    options.onDisplay(next, next !== null && next.time === key(target), target);
  }

  /**
   * Keeps the closest still to the finger. The same keyframe never replaces
   * itself. A read the finger has moved past (`passed`) still shows, because
   * during a drag it is the newest picture there is. A picture far from the
   * finger stays only while a read for a newer position runs.
   */
  function consider(candidate: PreviewStill<T> | null, passed = false) {
    if (!active || closed || target === null) return;
    const time = target;
    const currentDistance = still ? stillDistance(still, time) : Infinity;
    const candidateDistance = candidate ? stillDistance(candidate, time) : Infinity;
    let next = still;
    if (candidate && (passed || candidateDistance <= within) && candidateDistance < currentDistance) {
      next = { ...candidate, preview: { time: candidate.start, frame: candidate.image } };
    } else if (currentDistance > within && !reading) {
      next = null;
    }
    const exact = next !== null && stillDistance(next, time) === 0;
    // A new picture, or the shown picture now answers a new target.
    if (next === still && !(exact && exactFor !== time)) return;
    still = next;
    exactFor = exact ? time : null;
    options.onDisplay(next?.preview ?? null, exact, time);
    if (exact) stopPoll();
  }

  function stopPoll() {
    if (poll) clearTimeout(poll);
    poll = null;
  }

  function schedulePoll() {
    stopPoll();
    poll = setTimeout(() => {
      poll = null;
      if (!active || closed || !native || target === null || exactFor === target) return;
      const time = target;
      void native.nearest(time, within).then(found => {
        consider(found);
        if (active && target === time && exactFor !== time) schedulePoll();
      });
    }, NEAREST_POLL_MS);
  }

  const pipeline = createPlaybackPreviewPipeline<T>({
    duration,
    scrubStep: step,
    maxEntries: 64,
    maxBytes: 16 * 1024 * 1024,
    bytes: decodedBytes,
    extract: options.extract ?? (async () => null),
    onScrubFrame: preview => {
      if (active && mode === 'fallback') show(preview);
    },
  });

  // After playback settles, decode one keyframe so the native retriever
  // opens its container index before the first scrub.
  function warmFallback() {
    warmTimer = setTimeout(() => {
      if (closed || active || !options.extract) return;
      void pipeline.warm(0).then(preview => {
        if (preview && !closed && !active) options.onWarm?.(preview);
      });
    }, WARM_DELAY_MS);
  }

  function fallBack() {
    native?.close();
    native = null;
    mode = 'fallback';
    stopPoll();
    stopRest();
    reading = null;
    if (still) {
      still = null;
      exactFor = null;
      if (active) options.onDisplay(null, false, target);
    }
    warmFallback();
    if (active && target !== null) dispatch(target);
  }

  function stopRest() {
    if (rest) clearTimeout(rest);
    rest = null;
  }

  function readNative(source: NativePreviewSource<T>, time: number) {
    stopRest();
    const id = ++readCount;
    reading = { id, time };
    void source.frame(time).then(found => {
      // A newer read or the finger leaving replaced this one.
      if (reading?.id !== id || native !== source || closed) return;
      reading = null;
      if (found) {
        nativeMisses = 0;
        consider(found, true);
      } else if (active && target === time) {
        nativeMisses += 1;
        if (nativeMisses >= NATIVE_MISSES) {
          void source.count().then(count => {
            if (count === 0 && native === source && !closed) fallBack();
          });
          return;
        }
      }
      // The finger moved on while this read ran: read its newest position.
      if (active && target !== null && target !== time && native === source) readNative(source, target);
    });
  }

  function dispatchNative(source: NativePreviewSource<T>, time: number) {
    void source.nearest(time, within).then(found => consider(found));
    if (!reading) readNative(source, time);
    else if (reading.time !== time) {
      // Let the running read finish while the finger moves. If the finger
      // rests away from it, the resting position gets its own read.
      stopRest();
      rest = setTimeout(() => {
        rest = null;
        if (!active || closed || native !== source || target === null || !reading || reading.time === target) return;
        readNative(source, target);
      }, SCRUB_REST_MS);
    }
    schedulePoll();
  }

  function dispatch(time: number) {
    if (!active || closed) return;
    lastDispatch = now();
    options.onTarget?.(time);
    // While the native module opens, the newest target waits for it.
    if (mode === 'opening') return;
    if (mode === 'native' && native) {
      dispatchNative(native, time);
      return;
    }
    if (!options.extract) return;
    show(pipeline.getCached(time) ?? pipeline.getNearestCached(time, nearby));
    // Even a cache hit supersedes any previous scrub request. The pipeline
    // callback compares late frames with the newest target.
    void pipeline.requestScrub(time);
  }

  function flush() {
    if (timer) {
      clearTimeout(timer);
      timer = null;
    }
    const next = queued;
    queued = null;
    if (next !== null) dispatch(next);
  }

  if (options.source) {
    // Loaded here, so Node tests of this file do not load the Expo runtime.
    const open = options.openNative
      ?? ((require('./native-preview') as typeof import('./native-preview')).openNativePreview as unknown as OpenNative<T>);
    void open(options.source.uri, options.source.headers, playhead).catch(() => null).then(opened => {
      if (closed) {
        opened?.close();
        return;
      }
      if (!opened) {
        mode = 'fallback';
        warmFallback();
      } else {
        native = opened;
        mode = 'native';
        // The module decodes one keyframe at the playhead after it opens.
        warmTimer = setTimeout(() => {
          if (closed || native !== opened) return;
          void opened.nearest(playhead, duration).then(found => {
            if (found && !closed) options.onWarm?.({ time: found.start, frame: found.image });
          });
        }, 2000);
      }
      if (active && target !== null) dispatch(target);
    });
  } else {
    warmFallback();
  }

  return {
    /** The finger is at `time` on the bar. The first call starts a scrub. */
    move(time: number) {
      if (closed) return;
      if (!active) {
        active = true;
        lastDispatch = 0;
      }
      // Coalesce the time label and image updates, including cache hits.
      // The leading request is immediate; later samples keep the newest target.
      target = time;
      queued = time;
      const delay = Math.max(0, SCRUB_COALESCE_MS - (now() - lastDispatch));
      if (delay === 0) flush();
      else if (!timer) timer = setTimeout(flush, delay);
    },
    /** The finger left the bar. */
    release() {
      active = false;
      target = null;
      queued = null;
      if (timer) {
        clearTimeout(timer);
        timer = null;
      }
      stopPoll();
      stopRest();
      reading = null;
      pipeline.cancelScrub();
      native?.release();
      const visible = shown !== null || still !== null;
      shown = null;
      still = null;
      exactFor = null;
      if (visible) options.onDisplay(null, false, null);
    },
    /** The playhead, the seconds buffered ahead of it, and whether playback stalled. */
    playback(position: number, ahead: number, stalled: boolean) {
      native?.playback(position, ahead, stalled);
    },
    /** Frames kept for this title. */
    async frames() {
      return native ? native.count() : pipeline.size();
    },
    /** Which path answers: the native keyframe reader or the player's extractor. */
    path() {
      return mode;
    },
    dispose() {
      closed = true;
      active = false;
      if (warmTimer) clearTimeout(warmTimer);
      if (timer) clearTimeout(timer);
      timer = null;
      stopPoll();
      stopRest();
      reading = null;
      pipeline.dispose();
      native?.close();
      native = null;
    },
  };
}

export type ScrubPreview = ReturnType<typeof createScrubPreview>;
