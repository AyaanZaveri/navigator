const assert = require('node:assert/strict');
const { load, hooks } = require('./test-support/react-hooks.cjs');
const geometry = load('lib/episode-glass.ts');

const host = hooks();
const requests = [];
const draws = [];
const errors = [];
let resize, intersection, preferenceChange;
let now = 0;
let reduced = false;
let failCanvas = false;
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
        requestEpisodeGlass(source, seam) {
            const request = { source, seam, releases: 0, resolve: undefined };
            requests.push(request);
            return { result: new Promise(resolve => { request.resolve = resolve; }), release() { request.releases++; } };
        },
    },
    './season-episodes.module.css': { episodeMaterial: 'material' },
}, {
    window: { matchMedia: () => preference },
    Date: { now: () => now },
    ResizeObserver: class {
        constructor(callback) { resize = callback; }
        observe() {}
        disconnect() {}
    },
    IntersectionObserver: class {
        constructor(callback) { intersection = callback; }
        observe() {}
        disconnect() {}
    },
    ImageData: class {
        constructor(data, width, height) { Object.assign(this, { data, width, height }); }
    },
});
const failed = source => errors.push(source);
const props = uri => ({ source: uri, imageSrc: uri, alt: '', onUnavailable: failed });
const a = props('/still-a.jpg');
const b = props('/still-b.jpg');
const c = props('/still-c.jpg');
const still = tree => tree.props.children[0].props.children;
const glass = tree => tree.props.children[1];
const picture = color => ({ width: 1, height: 1, data: new Uint8Array([color, color, color, 255]) });
const imageA = picture(60);
const imageB = picture(72);
function render(parameters) {
    const tree = host.render(EpisodeGlassArtwork, parameters);
    tree.props.ref.current = dimensions;
    const node = glass(tree);
    if (node.key !== canvasKey || !canvas) {
        canvasKey = node.key;
        canvas = { width: 0, height: 0, getContext() {
            return { putImageData: pixels => {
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
const pending = tree => {
    assert.equal(tree.props['data-glass-ready'], undefined);
    assert.equal(tree.props['data-glass-reveal'], undefined);
};
const shown = (tree, reveal) => {
    assert.equal(tree.props['data-glass-ready'], true);
    assert.equal(tree.props['data-glass-reveal'], reveal);
};
async function run() {
    let tree = settle(a);
    pending(tree);
    intersection([{ isIntersecting: true }]);
    tree = settle(a);
    assert.equal(requests.length, 0, 'Never render glass before the sharp still is decoded');
    assert.equal(still(tree).props.reveal, 'late');
    const originalReadyA = still(tree).props.onReady;
    const originalErrorA = still(tree).props.onUnavailable;
    originalReadyA();
    tree = settle(a);
    assert.equal(requests.length, 1);
    assert.equal(still(tree).props.onUnavailable, originalErrorA, 'Metadata-only renders keep the native image ref stable');
    pending(tree);
    const mask = glass(tree).props.style.maskImage;
    assert.equal(mask, glass(tree).props.style.WebkitMaskImage);
    const seam = geometry.episodeGlassGeometry(Math.round(dimensions.clientWidth * 9 / 16), dimensions.clientHeight);
    const start = geometry.episodeGlassPosition(.4, seam);
    const end = geometry.episodeGlassPosition(.44, seam);
    for (const [alpha, fraction] of [['10.4%', .2], ['50%', .5], ['89.6%', .8]]) {
        assert.ok(mask.includes(`rgb(0 0 0 / ${alpha}) ${(start + (end - start) * fraction) * 100}%`), 'Expo mask samples retain their measured position and opacity');
    }
    now = 150;
    requests[0].resolve(imageA);
    await Promise.resolve();
    pending(render(a)); // bitmap is not on the canvas until its layout effect
    host.flush();
    tree = settle(a);
    shown(tree, 'fade');
    assert.equal(draws.length, 1);
    assert.equal(draws[0].pixels.data[0], 60);

    // Offscreen remounting / visibility changes should not replay the fade or
    // perform redundant work on an already drawn canvas.
    intersection([{ isIntersecting: false }]);
    settle(a);
    intersection([{ isIntersecting: true }]);
    shown(settle(a), 'fade');
    assert.equal(requests.length, 1);
    host.replay();
    shown(settle(a), 'fade');
    assert.equal(draws.length, 1);

    // New geometry always gets a fresh canvas (and finite CSS animation);
    // the old pixels must never be stretched into the new frame.
    const beforeResize = glass(settle(a)).key;
    dimensions.clientHeight = 300;
    resize();
    tree = settle(a);
    pending(tree);
    assert.notEqual(glass(tree).key, beforeResize);
    assert.equal(requests.length, 2);
    const resized = requests[1];
    // Cancel the pending resize when the source changes.
    now = 200;
    tree = settle(b);
    pending(tree);
    assert.ok(resized.releases > 0);
    resized.resolve(picture(90));
    await Promise.resolve();
    pending(settle(b));
    assert.equal(draws.length, 1, 'Late pixels from the old source/geometry cannot be drawn');

    // Reintroducing a source must wait for the new sharp image rather than
    // treating the original URL readiness as current (A → B → A).
    dimensions.clientHeight = 260;
    resize();
    now = 300;
    tree = settle(a);
    originalReadyA();
    pending(settle(a));
    assert.equal(requests.length, 2, 'A removed still callback cannot mark its later remount ready');
    const nextReadyA = still(tree).props.onReady;
    nextReadyA();
    settle(a);
    assert.equal(requests.length, 3);
    now = 380;
    requests[2].resolve(imageA);
    await Promise.resolve();
    shown(settle(a), 'fade'); // cached bitmap arrived visibly late

    // When the previously displayed bitmap and still arrive together, the
    // native app uses an immediate presentation rather than a second fade.
    tree = settle(b);
    now = 400;
    still(tree).props.onReady(); settle(b);
    requests[3].resolve(imageB); await Promise.resolve(); shown(settle(b), 'fade');
    now = 500;
    tree = settle(a);
    still(tree).props.onReady(); settle(a);
    now = 532;
    requests[4].resolve(imageA); await Promise.resolve();
    shown(settle(a), 'instant');
    assert.equal(errors.length, 0);

    // Cached-error ref callbacks can happen during the new commit before its
    // parent layout effect updates source identity.
    tree = render(c);
    still(tree).props.onUnavailable();
    host.flush();
    await Promise.resolve();
    pending(settle(c));
    assert.deepEqual(errors, ['/still-c.jpg']);
    originalErrorA(); await Promise.resolve();
    assert.deepEqual(errors, ['/still-c.jpg'], 'Ignore a detached image error');

    // A preference change must not start or expose work, and turning the
    // preference off must resume the guarded presentation.
    reduced = true;
    preferenceChange();
    tree = settle(b);
    still(tree).props.onReady();
    pending(settle(b));
    assert.equal(requests.length, 5);
    reduced = false;
    preferenceChange();
    pending(settle(b));
    assert.equal(requests.length, 6);
    failCanvas = true;
    requests[5].resolve(imageB); await Promise.resolve();
    pending(settle(b));
    assert.equal(draws.length, 4, 'An unavailable canvas never sets the ready attribute');
    host.unmount();
    console.log('PASS: late cached episode glass dissolve, early retained reveal, smooth mask, source and resize invalidation, stable callbacks, cached errors, reduced transparency and draw failure');
}
run().catch(error => { console.error(error); process.exitCode = 1; });
