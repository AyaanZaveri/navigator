const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');
const { FINISHED_RATIO, playbackFinished } = load('lib/playback-completion.ts');

const minutes = value => value * 60_000;
const runtime = minutes(100);

assert.equal(FINISHED_RATIO, 0.9);
assert.equal(playbackFinished(minutes(89), runtime), false, 'Before 90% is not finished');
assert.equal(playbackFinished(minutes(90), runtime), true, '90% of the runtime finishes the video');
assert.equal(playbackFinished(minutes(85), runtime, minutes(84)), true, 'Reaching earlier credits finishes the video');
assert.equal(playbackFinished(minutes(83), runtime, minutes(84)), false, 'Before the credits is not finished');
assert.equal(playbackFinished(minutes(90), runtime, minutes(95)), true, 'Late credits never delay the 90% rule');
assert.equal(playbackFinished(minutes(45), runtime, minutes(40)), false, 'Credits before half the runtime are ignored');
assert.equal(playbackFinished(minutes(90), 0), false, 'An unknown runtime never finishes');
assert.equal(playbackFinished(0, runtime, 0), false, 'The start never finishes');

console.log('playback completion ok');
