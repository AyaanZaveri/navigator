// The macOS app animates scrolls per frame; other engines keep native smooth scrolling.
const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');

function setup(platform, reduced = false) {
    const frames = [];
    const window = {
        matchMedia: () => ({ matches: reduced }),
        requestAnimationFrame: callback => { frames.push(callback); return callback; },
        cancelAnimationFrame: callback => { const index = frames.indexOf(callback); if (index >= 0) frames.splice(index, 1); },
        document: { documentElement: { dataset: platform ? { nativePlatform: platform } : {} } },
    };
    const { smoothScrollBy, smoothScrollTo } = load('lib/smooth-scroll.ts', {}, { window });
    const calls = [], listeners = new Map();
    const plain = value => JSON.parse(JSON.stringify(value));
    const element = {
        scrollLeft: 0, scrollTop: 0, scrollWidth: 3000, clientWidth: 1000, scrollHeight: 500, clientHeight: 500, isConnected: true,
        ownerDocument: { defaultView: window },
        scrollBy: value => calls.push(['scrollBy', plain(value)]),
        scrollTo: value => { calls.push(['scrollTo', plain(value)]); if (value.left !== undefined) element.scrollLeft = value.left; },
        addEventListener: (type, listener) => listeners.set(type, listener),
        removeEventListener: type => listeners.delete(type),
    };
    const run = (until = Infinity) => {
        let now = 0;
        while (frames.length && now <= until) { now += 16; frames.shift()(now); }
    };
    return { smoothScrollBy, smoothScrollTo, element, calls, listeners, run, frames };
}

{
    const { smoothScrollBy, element, calls } = setup('windows');
    smoothScrollBy(element, { left: 300 });
    assert.deepEqual(calls, [['scrollBy', { left: 300, behavior: 'smooth' }]], 'Other engines keep their own smooth scrolling');
}
{
    const { smoothScrollBy, element, calls } = setup('macos', true);
    smoothScrollBy(element, { left: 300 });
    assert.deepEqual(calls, [['scrollBy', { left: 300, behavior: 'instant' }]], 'Reduced motion scrolls immediately');
}
{
    const { smoothScrollBy, element, calls, run, listeners } = setup('macos');
    smoothScrollBy(element, { left: 300 });
    assert.equal(calls.length, 0, 'macOS does not use WebKit smooth scrolling');
    assert.ok(listeners.has('wheel') && listeners.has('pointerdown'), 'A person can take over the animation');
    run(100);
    assert.ok(element.scrollLeft > 0 && element.scrollLeft < 300, 'The scroll advances over several frames');
    // A second arrow press continues toward the combined target.
    smoothScrollBy(element, { left: 300 });
    run();
    assert.equal(element.scrollLeft, 600);
    assert.equal(listeners.size, 0, 'Input listeners are removed when the animation ends');
}
{
    const { smoothScrollBy, element, run, listeners } = setup('macos');
    element.scrollLeft = 1900;
    smoothScrollBy(element, { left: 300 });
    run();
    assert.equal(element.scrollLeft, 2000, 'The target stays within the scroll range');
    smoothScrollBy(element, { left: -300 });
    run(50);
    listeners.get('wheel')();
    const stopped = element.scrollLeft;
    run();
    assert.equal(element.scrollLeft, stopped, 'Wheel input stops the animation where it is');
}
{
    const { smoothScrollTo, element, calls } = setup('macos');
    smoothScrollTo(element, { left: 400 }, false);
    assert.deepEqual(calls, [['scrollTo', { left: 400, behavior: 'instant' }]], 'Unanimated moves are immediate');
}
console.log('PASS: macOS frames animated scrolls; other engines and reduced motion keep native behavior.');
