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

export type ScrubImage = { width: number; height: number };

type Options<T extends ScrubImage> = {
  duration: number;
  /** Without an extractor, the scrub only reports coalesced targets. */
  extract?: (time: number) => Promise<T | null>;
  /** The picture to show changed. `exact` is true when it answers `target`. */
  onDisplay: (preview: PlaybackPreview<T> | null, exact: boolean, target: number | null) => void;
  /** A coalesced target reached the previews, for the time label. */
  onTarget?: (time: number) => void;
  /** The first frame decoded before any scrub, which gives the picture size. */
  onWarm?: (preview: PlaybackPreview<T>) => void;
  now?: () => number;
};

function decodedBytes(frame: ScrubImage): number {
  return frame.width > 0 && frame.height > 0 ? frame.width * frame.height * 4 : 320 * 180 * 4;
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
  let shown: PlaybackPreview<T> | null = null;
  let target: number | null = null;
  let queued: number | null = null;
  let timer: ReturnType<typeof setTimeout> | null = null;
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

  const pipeline = createPlaybackPreviewPipeline<T>({
    duration,
    scrubStep: step,
    maxEntries: 64,
    maxBytes: 16 * 1024 * 1024,
    bytes: decodedBytes,
    extract: options.extract ?? (async () => null),
    onScrubFrame: preview => {
      if (active) show(preview);
    },
  });

  // After playback settles, decode one keyframe so the native retriever
  // opens its container index before the first scrub.
  const warmTimer = setTimeout(() => {
    if (closed || active || !options.extract) return;
    void pipeline.warm(0).then(preview => {
      if (preview && !closed && !active) options.onWarm?.(preview);
    });
  }, WARM_DELAY_MS);

  function dispatch(time: number) {
    if (!active || closed) return;
    lastDispatch = now();
    options.onTarget?.(time);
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
      pipeline.cancelScrub();
      if (shown) {
        shown = null;
        options.onDisplay(null, false, null);
      }
    },
    /** The playhead, the seconds buffered ahead of it, and whether playback stalled. */
    playback(_position: number, _ahead: number, _stalled: boolean) {},
    /** Frames kept for this title. */
    frames() {
      return pipeline.size();
    },
    dispose() {
      closed = true;
      active = false;
      clearTimeout(warmTimer);
      if (timer) clearTimeout(timer);
      timer = null;
      pipeline.dispose();
    },
  };
}

export type ScrubPreview = ReturnType<typeof createScrubPreview>;
