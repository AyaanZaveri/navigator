export const SILENT_FALLBACK_TOAST_ID = "silent-browser-fallback";

/** Media time that must play without decoded audio before the fallback counts as silent. */
export const SILENT_FALLBACK_PLAY_SECONDS = 3;

type VideoLike = EventTarget & {
  currentTime: number;
  paused: boolean;
  seeking: boolean;
  dataset?: DOMStringMap;
  webkitAudioDecodedByteCount?: number;
  webkitVideoDecodedByteCount?: number;
};

/** Report once when WebGPU could not read a source (CORS) and the browser
 * player then shows video but decodes no audio, such as DTS or TrueHD. The
 * WebGPU player can decode those formats if a proxy makes the source readable.
 * Browsers without Chromium's decode counters never report. */
export function watchSilentBrowserFallback(element: VideoLike, onSilent: () => void): () => void {
  let start: number | undefined;
  let done = false;
  const stop = () => {
    done = true;
    element.removeEventListener("timeupdate", check);
    element.removeEventListener("seeking", reset);
  };
  const reset = () => { start = undefined; };
  function check() {
    if (done || element.paused || element.seeking) return;
    // Only the same-file browser fallback after a WebGPU source-access failure.
    if (element.dataset?.webgpuSourceAccessFailed === undefined) return;
    const audio = element.webkitAudioDecodedByteCount;
    const video = element.webkitVideoDecodedByteCount;
    if (typeof audio !== "number" || typeof video !== "number") return stop();
    if (audio > 0) return stop();
    if (video <= 0) return;
    start ??= element.currentTime;
    if (element.currentTime - start < SILENT_FALLBACK_PLAY_SECONDS) return;
    stop();
    onSilent();
  }
  element.addEventListener("timeupdate", check);
  element.addEventListener("seeking", reset);
  return stop;
}
