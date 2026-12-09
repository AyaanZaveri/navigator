import { chapterSpans, createChapterPreviews, type ChapterPreviews } from '@/lib/chapter-previews';
import type { PlaybackChapter } from '@/lib/playback-fixtures';
import { previewImageIsDark } from '@/lib/native-preview';
import type { PreviewSourceUrl } from '@/lib/scrub-preview';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { PlayerThumbnail } from './player-types';

export type ChapterImage = NonNullable<PlayerThumbnail>;

const EMPTY_IMAGES: ReadonlyMap<number, ChapterImage> = new Map();

/**
 * Images for the chapter drawer, keyed by chapter start. `open` puts the rows
 * on screen first. `warm` lets the other chapters load in the background.
 */
export function useChapterPreviews({
  chapters,
  duration,
  currentTime,
  source,
  extract,
  open,
  warm,
}: {
  chapters: readonly PlaybackChapter[];
  duration: number;
  currentTime: number;
  source?: PreviewSourceUrl | null;
  extract?: (time: number) => Promise<PlayerThumbnail>;
  open: boolean;
  warm: boolean;
}) {
  const length = Number.isFinite(duration) && duration > 0 ? Math.round(duration) : 0;
  const enabled = chapters.length > 0 && length > 0 && (!!source || !!extract);
  const [result, setResult] = useState<{ owner: ChapterPreviews; images: ReadonlyMap<number, ChapterImage> } | null>(null);
  const [previews, setPreviews] = useState<ChapterPreviews | null>(null);
  const spans = useMemo(() => chapterSpans(chapters, length), [chapters, length]);
  const playhead = useRef(currentTime);
  playhead.current = currentTime;

  useEffect(() => {
    if (!enabled) return;
    const owner = createChapterPreviews<ChapterImage>({
      duration: length,
      source,
      playhead: playhead.current,
      extract,
      dark: previewImageIsDark,
      onImages: images => setResult({ owner, images }),
    });
    setPreviews(owner);
    return () => {
      owner.dispose();
      setPreviews(current => (current === owner ? null : current));
    };
  }, [enabled, extract, length, source]);

  useEffect(() => {
    previews?.update({ chapters: spans, open, warm });
  }, [open, previews, spans, warm]);

  const showChapters = useCallback((times: readonly number[]) => previews?.show(times), [previews]);

  return {
    images: result && result.owner === previews ? result.images : EMPTY_IMAGES,
    showChapters,
  };
}
