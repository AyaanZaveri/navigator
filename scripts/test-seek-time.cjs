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
// One persistent useState slot is enough: the clock has a single state value.
const slot = { has: false, value: undefined };
const storage = new Map();
const context = { exports: {}, require, React: { useMemo: fn => fn(), useState(initial) {
    if (!slot.has) { slot.has = true; slot.value = typeof initial === 'function' ? initial() : initial; }
    return [slot.value, next => { slot.value = typeof next === 'function' ? next(slot.value) : next; }];
  } },
  localStorage: { getItem: key => storage.get(key) ?? null, setItem: (key, value) => storage.set(key, value) },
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
const toggle = () => context.exports.MediaPlayerTime({ variant: 'progress' }).props.children[0];
assert.equal(toggle().type, 'button', 'The elapsed time is a native button');
assert.equal(toggle().props['aria-pressed'], false);
toggle().props.onClick();
assert.equal(clock('progress'), '-60/120', 'Clicking shows the time remaining with a leading minus, like YouTube');
assert.equal(toggle().props['aria-pressed'], true);
assert.equal(storage.get('navigator-player-time-remaining'), '1', 'The choice carries over to later videos');
state.seekPreviewTime = 100;
assert.equal(clock('progress'), '-20/120', 'Remaining time follows the seek target');
state.seekPreviewTime = null;
toggle().props.onClick();
assert.equal(clock('progress'), '60/120', 'Clicking again restores elapsed time');
assert.equal(storage.get('navigator-player-time-remaining'), '0');
slot.has = false; storage.set('navigator-player-time-remaining', '1');
assert.equal(clock('progress'), '-60/120', 'A new player starts in the saved mode');
console.log('PASS: shared seek clock follows fine/fast targets and reversals, preserves duration, and restores on cancellation');
