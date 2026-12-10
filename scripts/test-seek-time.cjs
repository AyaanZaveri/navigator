// Exercise the real clock component with the same transient time the slider uses.
// No DOM, WebView, browser or server is started.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');
const React = require('react');
const source = ts.createSourceFile('player.tsx', fs.readFileSync('components/ui/media-player.tsx', 'utf8'), ts.ScriptTarget.Latest, true, ts.ScriptKind.TSX);
const component = source.statements.find(node => ts.isFunctionDeclaration(node) && node.name?.text === 'MediaPlayerTime');
const code = ts.transpileModule(component.getText(source) + '\nexport { MediaPlayerTime };', {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX },
}).outputText;
const state = { seekPreviewTime: null };
const media = { mediaCurrentTime: 10, mediaSeekable: [0, 120] };
const storage = new Map();
const makeStorage = () => ({ getItem: key => storage.get(key) ?? null, setItem: (key, value) => storage.set(key, value) });
let storedMode;
const context = { exports: {}, require, React: { useMemo: fn => fn(), useState(initial) {
    if (storedMode === undefined) storedMode = initial();
    return [storedMode, next => { storedMode = next; }];
  } },
  localStorage: makeStorage(),
  useMediaPlayerContext: () => ({ dir: 'ltr' }),
  useMediaSelector: selector => selector(media), useStoreSelector: selector => selector(state),
  timeUtils: { formatTime: seconds => String(seconds) }, cn: (...parts) => parts.filter(Boolean).join(' '),
};
vm.runInNewContext(code, context);
function text(node) {
  if (typeof node === 'string' || typeof node === 'number') return String(node);
  return React.Children.toArray(node?.props?.children).map(text).join('');
}
const clock = variant => text(context.exports.MediaPlayerTime({ variant }));
assert.equal(clock('progress'), '10/120');
for (const target of [10.5, 30, 31, 29, 119]) {
  state.seekPreviewTime = target;
  assert.equal(clock('progress'), `${target}/120`, 'Clock follows the seek target immediately, independent of committed playback or physical finger position');
  assert.equal(clock('remaining'), String(120 - target));
  assert.equal(clock('duration'), '120');
}
state.seekPreviewTime = null;
assert.equal(clock('progress'), '10/120', 'Cancelling restores actual playback time');
media.mediaCurrentTime = 60;
assert.equal(clock('progress'), '60/120', 'Normal playback resumes using its live clock');
const toggle = () => context.exports.MediaPlayerTime({ variant: 'progress' }).props.children[2];
assert.equal(toggle().type, 'button', 'The trailing clock is a native button');
assert.match(toggle().props['aria-label'], /Total duration 120.*Show time remaining/);
toggle().props.onClick();
assert.equal(clock('progress'), '60/-60');
assert.match(toggle().props['aria-label'], /Time remaining -60.*Show total duration/);
assert.equal(storage.get('navigator-player-time-remaining'), '1');
state.seekPreviewTime = 100;
assert.equal(clock('progress'), '100/-20', 'Remaining time follows the seek target');
assert.equal(clock('remaining'), '20', 'Standalone remaining variant is unchanged');
assert.equal(clock('duration'), '120', 'Standalone duration variant is unchanged');
state.seekPreviewTime = null;
assert.equal(clock('progress'), '60/-60', 'Cancelling restores the live remaining time');
storedMode = undefined;
context.localStorage = makeStorage();
assert.equal(clock('progress'), '60/-60', 'A new player restores the locally saved mode');
toggle().props.onClick();
assert.equal(clock('progress'), '60/120');
assert.equal(storage.get('navigator-player-time-remaining'), '0');
storedMode = undefined;
context.localStorage = makeStorage();
assert.equal(clock('progress'), '60/120', 'A new player restores total duration too');
// Blocked storage must not prevent switching between the two clock modes.
storedMode = undefined;
context.localStorage = { getItem() { throw new Error('blocked'); }, setItem() { throw new Error('blocked'); } };
assert.equal(clock('progress'), '60/120');
toggle().props.onClick();
assert.equal(clock('progress'), '60/-60');
media.mediaCurrentTime = 120;
assert.equal(clock('progress'), '120/-0', 'Remaining time never becomes negative past the end');
media.mediaSeekable = undefined;
assert.equal(clock('progress'), '120/--:--', 'Unknown duration does not show a bogus remaining time');
console.log('PASS: seek clock, trailing time toggle, local persistence across players, unavailable storage, and cancellation');
