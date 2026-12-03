const assert = require('node:assert/strict');
const { load, hooks } = require('./test-support/react-hooks.cjs');
const geometry = load('lib/episode-glass.ts');

const host = hooks();
const requests = [];
const draws = [];
const errors = [];
const timers = [];
const cachedByKey = new Map();
let resize, preferenceChange;
let now = 0;
let reduced = false;
let failCanvas = false;
let contextLost = false;
let canvasKey;
let canvas;
const dimensions = { clientWidth: 240, clientHeight: 260 };
const preference = {
    get matches() { return reduced; },
    addEventListener(_event, callback) { preferenceChange = callback; },
    removeEventListener() {},
};
const jsx = (type, props, key) => ({ ...host.jsx.jsx(type, props), key });
const { EpisodeGlassArtwork } = load('components/episode-glass-artwork.tsx', {
    react: host.react, 'react/jsx-runtime': { jsx, jsxs: jsx },
    '@/components/artwork-image': { ArtworkImage: 'still' },
    '@/lib/episode-glass': geometry,
    '@/lib/episode-glass-client': {
        peekEpisodeGlass(source, seam) {
            return cachedByKey.get(JSON.stringify([source, seam]));
        },
        requestEpisodeGlass(source, seam, priority = 100) {
            const request = { source, seam, priority, promotions: [], releases: 0, resolve: undefined };
            requests.push(request);
            return {
                result: new Promise(resolve => { request.resolve = resolve; }),
                setPriority(next) { request.promotions.push(next); request.priority = next; },
                release() { request.releases++; },
            };
        },
    },
    './season-episodes.module.css': { episodeMaterial: 'material' },
}, {
    window: { matchMedia: () => preference },
    Date: { now: () => now },
    setTimeout(callback, delay) {
        const entry = { callback, delay, active: true };
        timers.push(entry);
        return entry;
    },
    clearTimeout(entry) {
        if (entry) entry.active = false;
    },
    ResizeObserver: class {
        constructor(callback) { resize = callback; }
        observe() {}
        disconnect() {}
    },
    IntersectionObserver: class {
        constructor() { throw new Error('Eager episode glass must not depend on intersection'); }
    },
    ImageData: class {
        constructor(data, width, height) { Object.assign(this, { data, width, height }); }
    },
});
const failed = source => errors.push(source);
const props = (uri, priority = 100) => ({ source: uri, imageSrc: uri, alt: '', priority, onUnavailable: failed });
const a = props('/still-a.jpg', 0);
const b = props('/still-b.jpg', 3);
const c = props('/still-c.jpg', 1);
const d = props('/still-d.jpg', 2);
const still = tree => tree.props.children[0].props.children;
const glass = tree => tree.props.children[1];
const picture = color => ({ width: 1, height: 100, data: new Uint8Array(Array.from({length:100}, () => [color, color, color, 255]).flat()) });
const imageA = picture(60);
const imageB = picture(72);
const imageD = picture(84);

function render(parameters) {
    const tree = host.render(EpisodeGlassArtwork, parameters);
    tree.props.ref.current = dimensions;
    const node = glass(tree);
    if (node.key !== canvasKey || !canvas) {
        canvasKey = node.key;
        const listeners = new Map();
        canvas = { width: 0, height: 0, listeners,
          addEventListener: (name, callback) => listeners.set(name, callback),
          removeEventListener: name => listeners.delete(name),
          getContext() {
            return { isContextLost: () => contextLost, putImageData: pixels => {
                if (failCanvas) throw new Error('Canvas unavailable');
                draws.push({ key: node.key, pixels });
            } };
        } };
    }
    node.props.ref.current = canvas;
    return tree;
}
function settle(parameters) {
    let tree;
    for (let i = 0; i < 4; i++) { tree = render(parameters); host.flush(); }
    return tree;
}
function fireTimers() {
    for (const entry of timers.splice(0)) {
        if (entry.active) { entry.active = false; entry.callback(); }
    }
}
const pending = tree => {
    assert.equal(tree.props['data-glass-ready'], undefined);
    assert.equal(tree.props['data-glass-reveal'], undefined);
};
const shown = (tree, reveal) => {
    assert.equal(tree.props['data-glass-ready'], true);
    assert.equal(tree.props['data-glass-reveal'], reveal);
};

async function run() {
    // 1. Sharp still finishes before glass: hold briefly during grace window,
    // then reveal both together as one composite when glass arrives within 220ms.
    let tree = settle(a);
    pending(tree);
    assert.equal(tree.props['data-material-pending'], '');
    assert.equal(requests.length, 1, 'Queue glass on mount without waiting for intersection or sharp decoding');
    assert.equal(requests[0].priority, 0, 'Active episode priority passes through to the glass queue');
    assert.equal(still(tree).props.loading, 'eager', 'Offscreen sharp stills begin loading immediately');
    assert.equal(still(tree).props.fetchPriority, 'high', 'Active and neighbor stills request high fetch priority');
    assert.equal(still(tree).props.reveal, 'late');
    const originalReadyA = still(tree).props.onReady;
    const originalErrorA = still(tree).props.onUnavailable;
    originalReadyA();
    tree = settle(a);
    assert.equal(requests.length, 1);
    assert.equal(still(tree).props.onUnavailable, originalErrorA, 'Metadata-only renders keep the native image ref stable');
    assert.equal(tree.props['data-material-pending'], '', 'Hold the newly decoded still briefly while glass renders so flat gray never flashes');
    pending(tree);
    assert.equal(glass(tree).props.style, undefined, 'No live CSS mask can invalidate a sibling text layer in WebKit');
    now = 80;
    requests[0].resolve(imageA);
    await Promise.resolve();
    pending(render(a)); // bitmap is not on the canvas until its layout effect
    host.flush();
    tree = settle(a);
    assert.equal(tree.props['data-material-pending'], undefined, 'Release the composite as soon as glass draws');
    assert.equal(tree.props['data-material-reveal'], 'fade', 'Reveal still and glass together over the Expo 500ms curve');
    shown(tree, 'instant');
    assert.equal(draws.length, 1);
    assert.equal(draws[0].pixels.data[0], 60);
    assert.equal(draws[0].pixels.data[3], 0, 'Mask starts transparent in the sharp area');
    assert.equal(draws[0].pixels.data.at(-1), 255, 'Mask reaches full opacity below the seam');
    assert.ok(Array.from(draws[0].pixels.data).some((v, i) => i % 4 === 3 && v > 0 && v < 255), 'Baked mask preserves the transition ramp');
    assert.equal(imageA.data[3], 255, 'Do not mutate the shared cached bitmap');

    // Metadata rerenders must not replay the fade or perform redundant work
    // on an already drawn canvas, regardless of visibility.
    shown(settle(a), 'instant');
    assert.equal(requests.length, 1);
    host.replay();
    shown(settle(a), 'instant');
    assert.equal(draws.length, 1);

    // 2. New geometry on resize keeps the already-visible still displayed while
    // computing the resized glass, and gets a fresh canvas.
    const beforeResize = glass(settle(a)).key;
    dimensions.clientHeight = 300;
    resize();
    tree = settle(a);
    pending(tree);
    assert.equal(tree.props['data-material-pending'], undefined, 'Resizing an already-visible card must not hide its sharp still');
    assert.notEqual(glass(tree).key, beforeResize);
    assert.equal(requests.length, 2);
    const resized = requests[1];

    // 3. Cancel the pending resize when the source changes; promote priority in place.
    now = 200;
    tree = settle(b);
    pending(tree);
    assert.equal(tree.props['data-material-pending'], '');
    assert.equal(still(tree).props.fetchPriority, 'auto');
    assert.ok(resized.releases > 0);
    resized.resolve(picture(90));
    await Promise.resolve();
    pending(settle(b));
    assert.equal(draws.length, 1, 'Late pixels from the old source/geometry cannot be drawn');
    settle(props('/still-b.jpg', 0));
    assert.deepEqual(requests[2].promotions, [0], 'Priority changes promote the active request without restarting it');
    assert.equal(requests.length, 3);

    // 4. Slow glass past the 220ms grace window: release the sharp still over
    // the dark feather, then dissolve the late glass in over 180ms.
    still(settle(b)).props.onReady();
    tree = settle(b);
    assert.equal(tree.props['data-material-pending'], '');
    now = 420;
    fireTimers();
    tree = settle(b);
    assert.equal(tree.props['data-material-pending'], undefined, 'Grace timeout releases the sharp still cleanly');
    assert.equal(tree.props['data-material-reveal'], 'fade');
    pending(tree);
    now = 600;
    requests[2].resolve(imageB);
    await Promise.resolve();
    tree = settle(b);
    shown(tree, 'fade');
    assert.equal(draws.length, 2);

    // 5. Reintroducing a source must wait for the new sharp image rather than
    // treating the original URL readiness as current (A -> B -> A).
    // When previously displayed glass is cached synchronously via peekEpisodeGlass,
    // returning with a cached still paints instantly with no second fade.
    dimensions.clientHeight = 260;
    resize();
    const seamA = geometry.episodeGlassGeometry(Math.round(dimensions.clientWidth * 9 / 16), dimensions.clientHeight);
    cachedByKey.set(JSON.stringify(['/still-a.jpg', seamA]), imageA);
    now = 700;
    tree = settle(a);
    originalReadyA();
    pending(settle(a));
    assert.equal(draws.length, 2, 'A removed still callback cannot mark its later remount ready');
    assert.equal(requests.length, 3, 'Synchronously cached glass does not queue a redundant worker request');
    const nextReadyA = still(tree).props.onReady;
    now = 710;
    nextReadyA();
    tree = settle(a);
    assert.equal(tree.props['data-material-pending'], undefined);
    assert.equal(tree.props['data-material-reveal'], 'instant', 'Cached remount attaches without replaying the 500ms fade');
    shown(tree, 'instant');
    assert.equal(draws.length, 3);
    cachedByKey.clear();

    // 6. Cold card where glass finishes BEFORE sharp still decodes:
    // keep hidden until still decodes, then reveal both together (no separate glass fade).
    now = 800;
    tree = settle(d);
    requests[3].resolve(imageD);
    await Promise.resolve();
    pending(settle(d));
    assert.equal(draws.length, 3, 'Prepared blur stays hidden until its matching still decodes');
    now = 880;
    still(tree).props.onReady();
    tree = settle(d);
    assert.equal(tree.props['data-material-pending'], undefined);
    assert.equal(tree.props['data-material-reveal'], 'fade');
    shown(tree, 'instant');
    assert.equal(draws.length, 4);
    assert.equal(requests.length, 4, 'Prepared pixels are reused without requeueing after decode');

    // 7. Cached-error ref callbacks can happen during the new commit before its
    // parent layout effect updates source identity.
    tree = render(c);
    still(tree).props.onUnavailable();
    host.flush();
    await Promise.resolve();
    pending(settle(c));
    assert.deepEqual(errors, ['/still-c.jpg']);
    originalErrorA(); await Promise.resolve();
    assert.deepEqual(errors, ['/still-c.jpg'], 'Ignore a detached image error');

    // 8. Glass sample failure (null) releases the sharp still immediately without waiting 220ms.
    const e = props('/still-e.jpg', 0);
    tree = settle(e);
    still(tree).props.onReady();
    tree = settle(e);
    assert.equal(tree.props['data-material-pending'], '');
    requests[requests.length - 1].resolve(null);
    await Promise.resolve();
    tree = settle(e);
    assert.equal(tree.props['data-material-pending'], undefined, 'Unavailable glass releases the sharp still immediately');
    pending(tree);

    // 9. Reduced transparency never starts work and releases the still immediately;
    // turning it off resumes glass; draw failure releases the still without setting ready.
    reduced = true;
    preferenceChange();
    const requestsBeforeReduced = requests.length;
    tree = settle(b);
    still(tree).props.onReady();
    tree = settle(b);
    assert.equal(tree.props['data-material-pending'], undefined, 'Reduced transparency releases the sharp still immediately');
    pending(tree);
    assert.equal(requests.length, requestsBeforeReduced);
    reduced = false;
    preferenceChange();
    pending(settle(b));
    assert.equal(requests.length, requestsBeforeReduced + 1);
    failCanvas = true;
    requests[requests.length - 1].resolve(imageB); await Promise.resolve();
    tree = settle(b);
    pending(tree);
    assert.equal(tree.props['data-material-pending'], undefined, 'Canvas draw failure still keeps the sharp image visible');
    assert.equal(draws.length, 4, 'An unavailable canvas never sets the ready attribute');
    // 10. Restore a lost canvas from its already prepared derivative. The
    // sharp still and copy must remain visible, and no worker or fade restarts.
    failCanvas = false;
    tree = settle(d);
    still(tree).props.onReady();
    tree = settle(d);
    const request = requests.at(-1);
    request.resolve(imageD);
    await Promise.resolve();
    tree = settle(d);
    shown(tree, 'instant');
    const beforeLoss = draws.length;
    const requestCount = requests.length;
    contextLost = true;
    canvas.listeners.get('contextlost')?.();
    tree = settle(d);
    pending(tree);
    assert.equal(tree.props['data-material-pending'], undefined);
    assert.equal(draws.length, beforeLoss);
    contextLost = false;
    now += 1000;
    canvas.listeners.get('contextrestored')?.();
    tree = settle(d);
    shown(tree, 'instant');
    assert.equal(draws.length, beforeLoss + 1);
    assert.equal(requests.length, requestCount);
    host.unmount();
    assert.equal(canvas.listeners.size, 0);
    console.log('PASS: prioritized eager episode glass, coordinated composite reveal, grace-window late dissolve, cached remount, resize continuity, promotion, reduced transparency and failure recovery');
}
run().catch(error => { console.error(error); process.exitCode = 1; });
