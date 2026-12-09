import type { NativePreviewSource, PreviewStill } from './native-preview';
import { playbackPreviewTime } from './playback-preview';
import type { PreviewSourceUrl } from './scrub-preview';

/**
 * Chapter drawer images, with the same plan as web
 * (components/player-chapter-choices.tsx):
 *
 * - Each chapter tries a few timestamps a little after its start, because
 *   the first frame of a chapter is often black or a fade.
 * - A frame that is almost all black is not used. The next timestamp is
 *   tried, and the chapter start is the last try.
 * - Rows on screen in the open drawer go first. After the first frame, the
 *   other chapters load in the background, one read at a time.
 *
 * The native keyframe reader (NavigatorPreview) reads from the origin, as the
 * web range reader does, so a chapter far from the playhead still gets an
 * image. When it cannot read the title, the player's own thumbnail extractor
 * (Expo Video or Aether) answers instead.
 */

export type ChapterSpan = { startTime: number; endTime: number };

/** The timestamps web tries for a chapter, in order. */
export function chapterSampleTimes({ startTime, endTime }: ChapterSpan): number[] {
  const span = endTime - startTime;
  return [
    startTime + Math.min(2, span / 2),
    startTime + Math.min(4, span * 0.75),
    startTime + Math.min(7, span * 0.9),
    startTime,
  ];
}

/** Mobile chapters only have a start. Each one ends where the next starts. */
export function chapterSpans(chapters: readonly { time: number }[], duration: number): ChapterSpan[] {
  return chapters.map((chapter, index) => {
    const next = chapters[index + 1]?.time;
    const end = next !== undefined && next > chapter.time ? next : duration;
    return { startTime: chapter.time, endTime: Math.max(chapter.time, end) };
  });
}

/** A keyframe this far before a chapter start still counts as inside it. */
const KEYFRAME_SLACK = 0.1;
/** Two failed reads with no picture at all mean the native reader cannot decode the title. */
const NATIVE_MISSES = 2;

type OpenNative<T> = (uri: string, headers: Record<string, string> | undefined, playhead: number) => Promise<NativePreviewSource<T> | null>;

type Plan = { chapters: readonly ChapterSpan[]; open: boolean; warm: boolean };

type Options<T> = {
  duration: number;
  /** An HTTP(S) title for the native keyframe reader. */
  source?: PreviewSourceUrl | null;
  playhead?: number;
  /** The player's thumbnail extractor, used when the native reader is not available. */
  extract?: (time: number) => Promise<T | null>;
  /** True when a frame is almost all black. Without it, every frame is used. */
  dark?: (image: T) => Promise<boolean>;
  onImages: (images: ReadonlyMap<number, T>) => void;
  /** For tests. */
  openNative?: OpenNative<T>;
};

export function createChapterPreviews<T>(options: Options<T>) {
  const duration = options.duration;
  const frames = new Map<number, T>();
  const offsets = new Map<number, number>();
  const failedWarm = new Set<number>();
  const failedVisible = new Set<number>();
  let plan: Plan = { chapters: [], open: false, warm: false };
  let visible: readonly number[] = [];
  let mode: 'idle' | 'opening' | 'native' | 'fallback' = options.source ? 'idle' : 'fallback';
  let native: NativePreviewSource<T> | null = null;
  let nativeMisses = 0;
  let pending = false;
  let closed = false;

  const needsImage = ({ startTime }: ChapterSpan) => !frames.has(startTime) && !failedWarm.has(startTime);

  function nextChapter() {
    const { chapters, open, warm } = plan;
    const foreground = open ? visible : [];
    const visibleChapter = foreground.length
      ? chapters.find(({ startTime }) => foreground.includes(startTime) && !frames.has(startTime) && !failedVisible.has(startTime))
      : undefined;
    if (visibleChapter) return { chapter: visibleChapter, foreground: true };
    if (!warm) return null;
    // Give every chapter one try before retrying background misses.
    const chapter = chapters.find(chapter => !offsets.has(chapter.startTime) && needsImage(chapter)) ?? chapters.find(needsImage);
    return chapter ? { chapter, foreground: false } : null;
  }

  function openReader() {
    const source = options.source;
    if (!source) return;
    mode = 'opening';
    // Loaded here, so Node tests of this file do not load the Expo runtime.
    const open = options.openNative
      ?? ((require('./native-preview') as typeof import('./native-preview')).openNativePreview as unknown as OpenNative<T>);
    void open(source.uri, source.headers, options.playhead ?? 0).catch(() => null).then(opened => {
      if (closed) {
        opened?.close();
        return;
      }
      native = opened;
      mode = opened ? 'native' : 'fallback';
      pump();
    });
  }

  function fallBack() {
    native?.close();
    native = null;
    mode = 'fallback';
    // The extractor gets its own tries at every chapter.
    offsets.clear();
    failedWarm.clear();
    failedVisible.clear();
  }

  async function readNative(reader: NativePreviewSource<T>, chapter: ChapterSpan, time: number): Promise<PreviewStill<T> | null> {
    let still = await reader.frame(time);
    // A keyframe reader answers with the keyframe at or before `time`, which
    // can belong to the chapter before. The next keyframe is inside this one.
    if (still && still.start < chapter.startTime - KEYFRAME_SLACK) {
      still = still.end > still.start && still.end < chapter.endTime ? await reader.frame(still.end) : null;
      if (still && still.start < chapter.startTime - KEYFRAME_SLACK) still = null;
    }
    return still;
  }

  async function read(chapter: ChapterSpan, time: number): Promise<T | null> {
    const reader = native;
    if (mode === 'native' && reader) {
      const still = await readNative(reader, chapter, time);
      if (still) nativeMisses = 0;
      else if (++nativeMisses >= NATIVE_MISSES && await reader.count() === 0 && native === reader && !closed) {
        fallBack();
        return null;
      }
      return still?.image ?? null;
    }
    const target = playbackPreviewTime(time, duration, true);
    return target === null || !options.extract ? null : options.extract(target);
  }

  function pump() {
    if (closed || pending || mode === 'opening') return;
    const next = nextChapter();
    if (!next) return;
    if (mode === 'idle') {
      openReader();
      return;
    }
    if (mode === 'fallback' && !options.extract) return;
    const { chapter, foreground } = next;
    const start = chapter.startTime;
    const times = chapterSampleTimes(chapter);
    const index = offsets.get(start) ?? 0;
    const last = index === times.length - 1;
    const readMode = mode;
    pending = true;
    void (async () => {
      let image: T | null = null;
      try {
        image = await read(chapter, times[index]);
        if (image && options.dark && await options.dark(image).catch(() => false)) image = null;
      } catch {
        // A missing chapter image is not a playback failure.
        image = null;
      }
      pending = false;
      if (closed) return;
      // The reader changed while this read ran. Its result no longer counts.
      if (mode !== readMode) {
        pump();
        return;
      }
      if (image) {
        frames.set(start, image);
        offsets.delete(start);
        options.onImages(new Map(frames));
      } else if (!last) {
        offsets.set(start, index + 1);
      } else {
        offsets.delete(start);
        failedWarm.add(start);
        if (foreground) failedVisible.add(start);
      }
      pump();
    })();
  }

  return {
    /** The chapters, whether the drawer is open, and whether background work may run. */
    update(next: Plan) {
      plan = next;
      pump();
    },
    /** The chapter starts whose rows are on screen. */
    show(times: readonly number[]) {
      visible = times;
      pump();
    },
    dispose() {
      closed = true;
      native?.close();
      native = null;
      frames.clear();
    },
  };
}

export type ChapterPreviews = ReturnType<typeof createChapterPreviews>;
