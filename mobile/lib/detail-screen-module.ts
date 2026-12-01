// Prepare the JavaScript module only, without mounting a native screen,
// creating image surfaces, requesting metadata, or altering navigation state.
let loaded = false;

export function loadDetailScreenModule() {
  // Metro caches the evaluated module. Read its current exports so Fast Refresh
  // can still replace the component during development.
  const detail = require('@/components/details/media-detail-screen') as typeof import('@/components/details/media-detail-screen');
  loaded = true;
  return detail;
}

export function detailScreenModuleLoaded() {
  return loaded;
}

export function warmDetailScreenModule() {
  if (loaded) return;
  // Optional idle preparation must not break browsing. The actual route will
  // still surface a module-loading error if a user opens it.
  try { loadDetailScreenModule(); } catch {}
}
