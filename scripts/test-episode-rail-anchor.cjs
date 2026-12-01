const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');

let documentTop = 900;
let frame;
let resized;
let disconnected = 0;
const events = new Map();
const observed = [];
const viewport = {
    scrollTop: 810,
    scrollLeft: 17,
    isConnected: true,
    getBoundingClientRect: () => ({ top: 40 }),
};
const details = { name: 'streamed-header' };
const content = { name: 'series-content' };
const rail = {
    isConnected: true,
    parentElement: content,
    previousElementSibling: details,
    closest: selector => {
        assert.equal(selector, '[data-page-scroll]');
        return viewport;
    },
    getBoundingClientRect: () => ({ top: 40 + documentTop - viewport.scrollTop }),
};
const { captureEpisodeRailAnchor } = load('lib/media/episode-rail-anchor.ts', {}, {
    window: {
        addEventListener(name, callback) { events.set(name, callback); },
        removeEventListener(name) { events.delete(name); },
    },
    requestAnimationFrame: callback => { frame = callback; return 1; },
    cancelAnimationFrame: () => { frame = undefined; },
    ResizeObserver: class {
        constructor(callback) { resized = callback; }
        observe(element) { observed.push(element); }
        disconnect() { disconnected++; resized = undefined; }
    },
});

const anchor = captureEpisodeRailAnchor(rail);
assert.equal(viewport.scrollTop, 810, 'Capture does not scroll before navigation');
// The streaming overview is replaced with a shorter episode skeleton and the
// browser has lost the original scroll position. Preserve the rail offset.
documentTop = 480;
viewport.scrollTop = 0;
anchor.restoreAfterNavigation();
assert.equal(viewport.scrollTop, 390, 'Overview to episode retains the visible rail, not the new hero');
assert.equal(rail.getBoundingClientRect().top, 130);
assert.equal(viewport.scrollLeft, 17, 'Vertical preservation cannot affect horizontal navigation');
assert.ok(observed.includes(details) && observed.includes(rail) && observed.includes(content));
// A browser scroll adjustment after the layout effect must not win.
viewport.scrollTop = 0;
frame();
assert.equal(viewport.scrollTop, 390);
// The final streamed episode body grows after its fallback has painted.
documentTop = 550;
resized();
assert.equal(viewport.scrollTop, 460, 'The late header does not move the selected rail');
// The user's next scroll/input ends preservation immediately.
events.get('wheel')();
assert.equal(disconnected, 1);
assert.equal(events.size, 0);
viewport.scrollTop = 200;
anchor.restoreAfterNavigation();
assert.equal(viewport.scrollTop, 200, 'Never fight a later user scroll');

const canceled = captureEpisodeRailAnchor(rail);
events.get('pointerdown')();
viewport.scrollTop = 0;
canceled.restoreAfterNavigation();
assert.equal(viewport.scrollTop, 0, 'User input before navigation cancels the pending anchor');
console.log('PASS: overview-to-episode vertical rail anchoring, late details, post-layout browser changes and user cancellation.');
