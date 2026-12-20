const assert = require('node:assert/strict');
const { load, hooks } = require('./test-support/react-hooks.cjs');
const second = load('lib/media/secondary-subtitles.ts');

// browser text tracks: cues under the clock, tags stripped, stable string snapshots
const track = { cues: [{ startTime: 1, endTime: 3, text: '<i>Bonjour</i>' }, { startTime: 2, endTime: 4, text: 'à tous' }] };
const lookup = second.textTrackCueLookup(() => track);
assert.equal(lookup(0.5), null); assert.equal(lookup(1.5), 'Bonjour'); assert.equal(lookup(2.5), 'Bonjour\nà tous');
assert.equal(lookup(NaN), null); assert.equal(second.textTrackCueLookup(() => undefined)(2), null);
assert.equal(second.isTextSubtitleCodec('subrip'), true); assert.equal(second.isTextSubtitleCodec(undefined), true);
assert.equal(second.isTextSubtitleCodec('hdmv_pgs_subtitle'), false); assert.equal(second.isTextSubtitleCodec('PGSSUB'), false);
const external = [{ src: 'a' }, { src: 'b' }];
assert.equal(second.secondaryChoiceValue(null, external), 'off');
assert.equal(second.secondaryChoiceValue({ kind: 'external', src: 'b' }, external), 'external:1');
assert.equal(second.secondaryChoiceValue({ kind: 'external', src: 'gone' }, external), 'off');
assert.equal(second.secondaryChoiceValue({ kind: 'embedded', id: '7' }, external), 'embedded:7');

// placement: top of the picture, or stacked above the main line
const host = hooks();
const node = { currentTime: 2, addEventListener() {}, removeEventListener() {} };
const { PlayerSubtitleLayer } = load('components/player-clock-islands.tsx', {
    react: { ...host.react, useSyncExternalStore: (_subscribe, snapshot) => snapshot() },
    'react/jsx-runtime': host.jsx, '@/components/subtitle-text': { SubtitleText: 'subtitle' }, '@/components/player-skip-segments': { PlayerSkipSegments: 'skip' },
});
let main = { text: 'Hello', positionTop: false };
const props = { mediaRef: { current: node }, lookup: () => main, delay: 0, native: false, enabled: true, position: 12, size: 'standard',
    secondary: { lookup: time => time >= 1 && time < 3 ? 'Bonjour' : null, placement: 'top', size: 'small', opacity: 70 } };
const render = () => host.render(PlayerSubtitleLayer, props);
let tree = render();
assert.equal(tree.props.children[0].props.style.top, '8%'); assert.equal(tree.props.children[0].props.style.opacity, 0.7);
assert.equal(tree.props.children[0].props.size, 'small'); assert.equal(tree.props.children[1].props.style.bottom, '12%');
props.secondary.placement = 'above'; tree = render();
assert.equal(tree.props.style.bottom, '12%', 'The stack sits where the main line sits');
assert.equal(tree.props.children[0].props.children, 'Bonjour'); assert.equal(tree.props.children[1].props.children.props.dangerouslySetInnerHTML.__html, 'Hello');
main = null; tree = render();
assert.equal(tree.props.children[1], null, 'With no main cue the second line keeps the main spot');
main = { text: 'Sign', positionTop: true }; tree = render();
assert.equal(tree.props.children[0].props.style.bottom, '12%', 'A main cue at the top pushes the second line to the bottom');
props.delay = 2; assert.equal(render().props.style.top, '15%', 'The second line follows the subtitle delay');
props.secondary = null; props.delay = 0; assert.equal(render().props.style.top, '15%');
console.log('PASS: second subtitle cue lookup, picture codec filter, menu values, top and stacked placement, opacity, size and delay');
