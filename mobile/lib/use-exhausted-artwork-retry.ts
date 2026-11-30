import { useEffect, useRef, type Dispatch, type SetStateAction } from 'react';
import { artworkSourcesExhausted, retryExhaustedArtwork } from './artwork-quality';
import { artworkRetryDelay } from './artwork-retry';

/** Retry only if every candidate failed and no previous image is usable.
 * Normal scroll/remount/cache paths are untouched. Cancel pending work when
 * the view is removed or metadata provides a new usable source. */
export function useExhaustedArtworkRetry(
  identity: string,
  candidates: readonly string[],
  failed: readonly string[],
  setFailed: Dispatch<SetStateAction<string[]>>,
  hasUsableArtwork: boolean,
) {
  const exhausted = !hasUsableArtwork && artworkSourcesExhausted(candidates, failed);
  // Avoid serializing candidate URLs or scheduling a timer for ordinary
  // image mounts, successful fallback, or fast scroll operations.
  const signature = exhausted ? JSON.stringify([...new Set(candidates)]) : '';
  const budget = useRef({ identity, signature: '', attempts: 0 });
  useEffect(() => {
    if (!exhausted) return;
    if (budget.current.identity !== identity || budget.current.signature !== signature) {
      budget.current = { identity, signature, attempts: 0 };
    }
    const delay = artworkRetryDelay(budget.current.attempts, identity);
    if (delay === undefined) return;
    const sources = JSON.parse(signature) as string[];
    const timer = setTimeout(() => {
      budget.current.attempts += 1;
      setFailed(previous => artworkSourcesExhausted(sources, previous) ? retryExhaustedArtwork(sources, previous) : previous);
    }, delay);
    return () => clearTimeout(timer);
  }, [identity, signature, exhausted, setFailed]);
}
