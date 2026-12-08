/**
 * "Allow CORS: Access-Control-Allow-Origin" adds the CORS header that debrid
 * file hosts leave out. With it, WebGPU reads the stream directly, without a
 * proxy hop, and can decode audio the browser can't play.
 */
export const CORS_EXTENSION_NAME = "Allow CORS";
export const CORS_EXTENSION_ICON = "/logo/allow-cors.png";
/** The toolbar icon while the extension is off, which is what people look for to turn it on. */
export const CORS_EXTENSION_OFF_ICON = "/logo/allow-cors-off.png";

export type CorsExtensionStore = { browser: "Chrome" | "Edge" | "Firefox"; url: string; icon: string };

const stores = {
  Chrome: { browser: "Chrome", url: "https://chromewebstore.google.com/detail/lhobafahddgcelffkeicbaginigeejlf", icon: "/logo/browsers/chrome.svg" },
  Edge: { browser: "Edge", url: "https://microsoftedge.microsoft.com/addons/detail/bhjepjpgngghppolkjdhckmnfphffdag", icon: "/logo/browsers/edge.svg" },
  Firefox: { browser: "Firefox", url: "https://addons.mozilla.org/firefox/addon/access-control-allow-origin/", icon: "/logo/browsers/firefox.svg" },
} as const satisfies Record<string, CorsExtensionStore>;

/**
 * The store page for this browser, or undefined where the extension can't be
 * installed. Results are shared objects, so React can compare them by identity.
 */
export function corsExtensionStore(userAgent: string): CorsExtensionStore | undefined {
  if (/iPhone|iPad|iPod/.test(userAgent)) return undefined;
  if (/Firefox\//.test(userAgent)) return stores.Firefox;
  // Chrome and Edge on Android and other Chromium-free browsers have no extension store.
  if (/Android/.test(userAgent) || !/Chrome\//.test(userAgent)) return undefined;
  if (/Edg\//.test(userAgent)) return stores.Edge;
  return stores.Chrome;
}

type WatchOptions = {
  fetch?: typeof fetch;
  /** Window-like target for focus events, so a check runs when people come back from the toolbar. */
  focusTarget?: Pick<EventTarget, "addEventListener" | "removeEventListener">;
  intervalMs?: number;
  maxChecks?: number;
};

/**
 * Pages can't see whether an extension is installed, but they can see its
 * effect. Reads one byte of the cross-origin source until the browser allows
 * it, which means a CORS extension is on, then calls onReadable once.
 * Checks run every few seconds and when the window regains focus, and stop
 * after maxChecks.
 */
export function watchCrossOriginRead(url: string, onReadable: () => void, {
  fetch: read = globalThis.fetch.bind(globalThis),
  focusTarget = globalThis.window,
  intervalMs = 3_000,
  maxChecks = 60,
}: WatchOptions = {}): () => void {
  let done = false, checks = 0, running = false;
  let timer: ReturnType<typeof setTimeout> | undefined;
  const controller = new AbortController();
  const stop = () => {
    done = true;
    clearTimeout(timer);
    controller.abort();
    focusTarget?.removeEventListener("focus", check);
  };
  async function check() {
    if (done || running) return;
    if (checks++ >= maxChecks) return stop();
    running = true;
    clearTimeout(timer);
    try {
      const response = await read(url, { headers: { Range: "bytes=0-0" }, cache: "no-store", signal: controller.signal });
      await response.body?.cancel().catch(() => {});
      if (!done && (response.ok || response.status === 206)) { stop(); onReadable(); return; }
    } catch { /* Blocked by CORS: the extension is off or missing. */ }
    running = false;
    if (!done) timer = setTimeout(check, intervalMs);
  }
  focusTarget?.addEventListener("focus", check);
  timer = setTimeout(check, intervalMs);
  return stop;
}
