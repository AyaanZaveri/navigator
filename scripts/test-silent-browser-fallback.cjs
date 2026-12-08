const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');

const context = { exports: {} };
vm.runInNewContext(ts.transpileModule(fs.readFileSync('lib/media/silent-browser-fallback.ts', 'utf8'), {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS },
}).outputText, context);
const { watchSilentBrowserFallback, SILENT_FALLBACK_PLAY_SECONDS } = context.exports;

class Video extends EventTarget {
  constructor(dataset = { webgpuSourceAccessFailed: '' }) {
    super();
    this.currentTime = 100; this.paused = false; this.seeking = false; this.dataset = dataset;
    this.webkitAudioDecodedByteCount = 0; this.webkitVideoDecodedByteCount = 0;
  }
  play(seconds, { audio = 0, video = 4096 } = {}) {
    this.webkitAudioDecodedByteCount += audio; this.webkitVideoDecodedByteCount += video;
    this.currentTime += seconds; this.dispatchEvent(new Event('timeupdate'));
  }
}
function watch(video) {
  let reports = 0;
  const stop = watchSilentBrowserFallback(video, () => reports++);
  return { stop, reports: () => reports };
}

{
  // A CORS fallback that shows video but decodes no audio reports once.
  const video = new Video(); const t = watch(video);
  video.play(0.5);
  video.play(SILENT_FALLBACK_PLAY_SECONDS - 1);
  assert.equal(t.reports(), 0, 'Wait for enough silent media time');
  video.play(1.5);
  assert.equal(t.reports(), 1, 'Report a silent browser fallback');
  video.play(10);
  assert.equal(t.reports(), 1, 'Report only once');
}
{
  // Decoded audio means the browser handles this track.
  const video = new Video(); const t = watch(video);
  video.play(1, { audio: 2048 });
  video.play(10);
  assert.equal(t.reports(), 0, 'Ignore a fallback with audio');
}
{
  // WebGPU playback, or a browser fallback for another reason, never prompts.
  const video = new Video({}); const t = watch(video);
  video.play(10);
  assert.equal(t.reports(), 0, 'Ignore playback without a WebGPU source-access failure');
}
{
  // Browsers without Chromium's decode counters cannot tell silence apart.
  const video = new Video(); video.webkitAudioDecodedByteCount = undefined;
  const t = watch(video);
  video.play(10);
  assert.equal(t.reports(), 0, 'Ignore browsers without decode counters');
}
{
  // A seek restarts the silent-time window, and paused time does not count.
  const video = new Video(); const t = watch(video);
  video.play(SILENT_FALLBACK_PLAY_SECONDS - 0.5);
  video.dispatchEvent(new Event('seeking'));
  video.currentTime = 2000;
  video.play(1);
  video.paused = true; video.play(10); video.paused = false;
  assert.equal(t.reports(), 0, 'Restart after a seek and skip paused time');
  video.currentTime = 2001; video.play(SILENT_FALLBACK_PLAY_SECONDS);
  assert.equal(t.reports(), 1, 'Report after enough silent time from the new position');
}
{
  // Cleanup stops the watch.
  const video = new Video(); const t = watch(video);
  t.stop();
  video.play(1); video.play(10);
  assert.equal(t.reports(), 0, 'Stop on cleanup');
}
console.log('PASS: silent browser fallback detection, audio and counter gates, seek reset and cleanup');
