import { requireOptionalNativeModule, type SharedRefType } from 'expo';

/**
 * One decoded keyframe from the NavigatorPreview native module. It shows the
 * title from `start` up to `end`, the next keyframe, in seconds.
 */
export type NativeStill = SharedRefType<'image'> & { width: number; height: number; start: number; end: number };

/**
 * NavigatorPreview reads keyframes straight from the origin with HTTP range
 * requests, as the desktop app does. It does not use the player's
 * connection or buffer, so any position on the seek bar has a picture.
 *
 * - `open` reads the container index (Matroska cues or MP4 sample tables)
 *   and prepares a hardware decoder. It resolves null when the source is not
 *   HTTP(S) or its container or codec has no index path. It then decodes one
 *   keyframe at the playhead, so the first scrub finds an open connection.
 * - `frame` is the finger resting at `seconds`. It resolves with the still
 *   for that keyframe, or null when a newer `frame` call or `release`
 *   replaced it, or the read failed. When the finger moves to another
 *   keyframe, reads less than half done and more than three keyframes away
 *   stop, so the newest target gets the link. Reads that continue finish
 *   into the cache.
 * - `nearest` answers from the cache only: the still closest to `seconds`,
 *   within `within` seconds, or null.
 * - `release` is the finger leaving the bar.
 * - `playback` reports the playhead, the seconds buffered ahead of it, and
 *   whether playback stalled. While nobody scrubs and playback has at least
 *   10 seconds buffered, a background grid fetches one keyframe at a time:
 *   dense near the playhead, then across the title, coarse first.
 */
type NavigatorPreviewModule = {
  open(url: string, headers: Record<string, string>, playhead: number): Promise<number | null>;
  frame(id: number, seconds: number): Promise<NativeStill | null>;
  nearest(id: number, seconds: number, within: number): Promise<NativeStill | null>;
  release(id: number): Promise<void>;
  playback(id: number, position: number, ahead: number, stalled: boolean): Promise<void>;
  count(id: number): Promise<number>;
  close(id: number): Promise<void>;
  /** True when an image is almost all black. Older development builds lack it. */
  dark?(image: object): Promise<boolean>;
};

const native = requireOptionalNativeModule<NavigatorPreviewModule>('NavigatorPreview');

export type PreviewStill<T> = { image: T; start: number; end: number };

/** The native preview session for one title, or null when it is not available. */
export type NativePreviewSource<T> = {
  frame(seconds: number): Promise<PreviewStill<T> | null>;
  nearest(seconds: number, within: number): Promise<PreviewStill<T> | null>;
  release(): void;
  playback(position: number, ahead: number, stalled: boolean): void;
  count(): Promise<number>;
  close(): void;
};

function wrap(still: NativeStill | null): PreviewStill<NativeStill> | null {
  if (!still || !Number.isFinite(still.start) || !Number.isFinite(still.end)) return null;
  return { image: still, start: still.start, end: Math.max(still.end, still.start) };
}

export async function openNativePreview(url: string, headers: Record<string, string> | undefined, playhead: number): Promise<NativePreviewSource<NativeStill> | null> {
  if (!native || !/^https?:\/\//i.test(url)) return null;
  let id: number | null;
  try {
    id = await native.open(url, headers ?? {}, Number.isFinite(playhead) && playhead > 0 ? playhead : 0);
  } catch {
    return null;
  }
  if (id === null || id === undefined) return null;
  const handle = id;
  let closed = false;
  const ignore = () => {};
  return {
    frame: seconds => closed ? Promise.resolve(null) : native.frame(handle, seconds).then(wrap, () => null),
    nearest: (seconds, within) => closed ? Promise.resolve(null) : native.nearest(handle, seconds, within).then(wrap, () => null),
    release: () => { if (!closed) native.release(handle).catch(ignore); },
    playback: (position, ahead, stalled) => {
      if (!closed) native.playback(handle, position, Number.isFinite(ahead) ? ahead : 0, stalled).catch(ignore);
    },
    count: () => closed ? Promise.resolve(0) : native.count(handle).catch(() => 0),
    close: () => {
      if (closed) return;
      closed = true;
      native.close(handle).catch(ignore);
    },
  };
}

/**
 * True when an image is almost all black, with the web chapter check: 98% of
 * a 32 by 18 sample has no channel at 20 or above. Takes a still from this
 * module or a thumbnail from Expo Video or Aether. Without native support,
 * every image counts as usable.
 */
export async function previewImageIsDark(image: object): Promise<boolean> {
  if (typeof native?.dark !== 'function') return false;
  try {
    return await native.dark(image);
  } catch {
    return false;
  }
}
