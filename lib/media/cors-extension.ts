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
