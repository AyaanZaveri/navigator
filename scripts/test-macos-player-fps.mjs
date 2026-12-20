// Exercise the installed native compositor with a local clip and production CSS.
// Keep the test window visible. rAF measures WebKit callbacks, not scanout.
import { execFileSync, spawn } from 'node:child_process';
import { once } from 'node:events';
import { createReadStream, mkdtempSync, readFileSync, rmSync, statSync } from 'node:fs';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createInterface } from 'node:readline';
import { fileURLToPath } from 'node:url';

const clip = process.argv[2];
if (!clip) throw new Error('Supply a local MP4 with at least 40 seconds of video');
const size = statSync(clip).size;
const css = ['desktop/native-playback.css', 'player-mobile.css', 'arc/floating-surface.module.css']
  .map(file => readFileSync(new URL('../components/' + file, import.meta.url), 'utf8')).join('\n');

async function measure(engine, seekOnly) {
  const bridge = window.navigatorDesktop;
  const send = (type, fields) => bridge.send({ type, session: 'fps', ...fields });
  const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
  const drawer = document.querySelector('aside');
  const preview = document.querySelector('section');
  document.documentElement.dataset.nativePlaying = '';
  let state = {}, hidden = false, frames = [];
  bridge.subscribe(message => {
    if (message.type === 'state') state = message.state;
  });
  document.addEventListener('visibilitychange', () => { hidden ||= document.hidden; });
  let frame;
  function animate(t) {
    frames.push(performance.now());
    if (!seekOnly) drawer.style.transform = 'translateX(' + (220 + 220 * Math.sin(t / 330)) + 'px)';
    const x = seekOnly ? 100 + 520 * Math.abs((t / 1250) % 2 - 1) : 400 + 300 * Math.sin(t / 410);
    preview.style.left = x + 'px';
    frame = requestAnimationFrame(animate);
  }
  if (!seekOnly) frame = requestAnimationFrame(animate);
  bridge.send({ type: 'native-engine', engine });
  send('load', { url: location.href + 'video.mp4' });
  send('media-metadata', { title: 'Navigator playback check' });
  send('play');
  await sleep(2000);
  // Reverse the blur order on the second pass to expose warm-up effects.
  // Keep the preview moving with the controls signal off as a negative control.
  const passes = seekOnly ? [
    [true, false, true], [true, false, true, false], [true, false, true],
    [true, true, true], [true, false, true], [false, false, true], [true, false, true],
  ] : [
    [false, false, true], [true, false, true], [true, false, false],
    [true, true, true], [true, false, false], [true, false, true], [false, false, true],
  ];
  for (const [full, paused, blur, controls = true] of passes) {
    if (seekOnly) bridge.send({ type: 'window-controls-visible', visible: controls });
    if (bridge.fullscreen !== full) bridge.send({ type: 'fullscreen', value: full });
    send(paused ? 'pause' : 'play');
    document.body.classList.toggle('no-blur', !blur);
    await sleep(1500);
    const before = state;
    hidden = document.hidden;
    frames = [];
    const startedAt = Date.now();
    const start = performance.now();
    if (seekOnly) frame = requestAnimationFrame(animate);
    await sleep(3500);
    if (seekOnly) cancelAnimationFrame(frame);
    const elapsed = performance.now() - start;
    const endedAt = Date.now();
    const gaps = frames.slice(1).map((t, i) => t - frames[i]).sort((a, b) => a - b);
    const advance = state.position - before.position;
    const filter = getComputedStyle(drawer).backdropFilter;
    const previewFilter = getComputedStyle(preview).backdropFilter;
    const expected = blur ? 'blur(12px)' : 'none';
    const valid = state.engine === engine && filter === expected && previewFilter === expected &&
      !hidden && bridge.fullscreen === full && state.paused === paused &&
      (paused ? advance === 0 : advance > 2.5);
    await fetch('result', { method: 'POST', body: JSON.stringify({
      valid, hidden, engine: state.engine, full: bridge.fullscreen, paused: state.paused,
      startedAt, endedAt, seekOnly, controls,
      width: innerWidth, height: innerHeight, blur: filter,
      preview: previewFilter, advance,
      fps: Math.round(frames.length * 10000 / elapsed) / 10,
      p95: gaps[Math.floor(gaps.length * .95)], max: gaps.at(-1),
      over25ms: gaps.filter(gap => gap > 25).length,
      dropped: state.droppedFrames - before.droppedFrames,
      decoderDropped: state.decoderDroppedFrames - before.decoderDroppedFrames,
    }) });
  }
  send('stop');
  await fetch('done', { method: 'POST' });
}

const html = `<!doctype html><html class="dark"><style>${css}
:root { --background:#111; --popover:#18181b; --foreground:white; color:white; font:18px system-ui }
aside, section { position:fixed; padding:16px; border-radius:16px; box-shadow:0 8px 24px #0004 }
aside { right:16px; top:16px; bottom:16px; width:440px }
section { bottom:100px; width:200px; height:112px }
body.no-blur > * { -webkit-backdrop-filter:none !important; backdrop-filter:none !important }
</style><body><aside class="surface" data-player-selection-drawer data-player-native-glass>Streams</aside>
<section data-player-glass data-slot="media-player-seek-tooltip">Seek preview</section>
<script>(${measure})(${JSON.stringify(process.argv.includes('--aether') ? 'aether' : 'mpv')}, ${process.argv.includes('--seek-only')})</script></body></html>`;

let complete = false, valid = true, app;
let sampler;
const updates = [];
const token = crypto.randomUUID();
const server = createServer((req, res) => {
  if (!req.url.startsWith('/' + token + '/')) return res.writeHead(404).end();
  const path = req.url.slice(token.length + 1);
  if (path === '/') return res.writeHead(200, { 'Content-Type': 'text/html' }).end(html);
  if (path === '/video.mp4') {
    const range = /^bytes=(\d+)-(\d*)$/.exec(req.headers.range ?? '');
    const start = Number(range?.[1] ?? 0), end = Math.min(Number(range?.[2] || size - 1), size - 1);
    if (start > end) return res.writeHead(416).end();
    res.writeHead(range ? 206 : 200, {
      'Accept-Ranges': 'bytes', 'Content-Type': 'video/mp4', 'Content-Length': end - start + 1,
      ...(range && { 'Content-Range': `bytes ${start}-${end}/${size}` }),
    });
    const stream = createReadStream(clip, { start, end });
    res.on('close', () => stream.destroy());
    stream.pipe(res);
    return;
  }
  if (req.method === 'POST' && path === '/result') {
    let body = '';
    req.on('data', chunk => { body += chunk; });
    req.on('end', () => {
      const { startedAt, endedAt, ...row } = JSON.parse(body);
      if (sampler) {
        const samples = updates.filter(([at]) => at >= startedAt && at < endedAt);
        const gaps = samples.slice(1).map(([, gap]) => gap);
        row.displayUpdatesPerSecond = Math.round(samples.length * 10000 / (endedAt - startedAt)) / 10;
        row.displayGapsOver25ms = gaps.filter(gap => gap > 25).length;
        row.valid &&= gaps.length > 0 && sampler.exitCode === null && sampler.signalCode === null;
      }
      valid &&= row.valid;
      console.log(JSON.stringify(row));
      res.end();
    });
    return;
  }
  if (req.method === 'POST' && path === '/done') {
    complete = true;
    res.end();
    app.kill();
    return;
  }
  res.writeHead(404).end();
});
server.listen(0, '127.0.0.1');
await once(server, 'listening');
const profile = mkdtempSync(join(tmpdir(), 'navigator-fps-'));
const timeout = setTimeout(() => app?.kill(), 65000);
try {
  if (process.argv.includes('--display')) {
    const binary = join(profile, 'display-updates');
    const source = fileURLToPath(new URL('./macos-display-updates.m', import.meta.url));
    execFileSync('xcrun', ['clang', '-fobjc-arc', '-framework', 'AppKit', source, '-o', binary]);
    sampler = spawn(binary, [], { stdio: ['ignore', 'pipe', 'inherit'] });
    createInterface({ input: sampler.stdout }).on('line', line => updates.push(line.split(' ').map(Number)));
    // The first sample also confirms the display is available.
    await Promise.race([
      once(sampler.stdout, 'data'),
      once(sampler, 'exit').then(() => { throw new Error('Display sampler stopped before startup'); }),
      new Promise((_, reject) => setTimeout(() => reject(new Error('No display updates')), 5000).unref()),
    ]);
  }
  app = spawn(process.env.NAVIGATOR_BINARY || '/Applications/Navigator.app/Contents/MacOS/navigator-desktop',
    ['--profile', profile, '--url', 'http://127.0.0.1:' + server.address().port + '/' + token + '/'], { stdio: 'inherit' });
  console.log('Navigator PID', app.pid);
  await once(app, 'exit');
  if (!complete || !valid) throw new Error('Incomplete run, hidden window or unexpected playback/filter state');
} finally {
  sampler?.kill();
  clearTimeout(timeout);
  server.close();
  rmSync(profile, { recursive: true, force: true });
}
