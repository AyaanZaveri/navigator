const assert = require('node:assert/strict');
const { load, hooks } = require('./test-support/react-hooks.cjs');
const h = hooks();
let resize, preferenceChange, reduced = false, sourceReads = 0, commits = 0, removed = 0;
const stops = [];
const decodeListeners = new Map();
const canvasListeners = new Map();
let contextLost = false;
const image = {
    originClean: false,
    complete: true, naturalWidth: 1280, naturalHeight: 720,
    src: 'https://example.invalid/source.jpg', currentSrc: 'https://example.invalid/source.jpg',
    decode: async () => {},
    addEventListener: (name, fn) => decodeListeners.set(name, fn),
    removeEventListener: name => decodeListeners.delete(name),
};
function createCanvas(isTarget = false) {
    const canvas = { dataset: {}, width: 0, height: 0, originClean: true,
        ownerDocument: document,
        addEventListener: (name, fn) => canvasListeners.set(name, fn),
        removeEventListener: name => canvasListeners.delete(name),
    };
    const context = {
        isContextLost: () => isTarget && contextLost,
        clearRect() {},
        fillRect() {},
        drawImage(source, ...args) {
            if (source === image) sourceReads++;
            if (source.originClean === false) canvas.originClean = false;
            if (isTarget) commits++;
            if (source !== image && args.length === 4 && canvas !== target) {
                // Large downsample jumps would alias a striped source on WKWebView.
                if (args[2] < source.width || args[3] < source.height) {
                    assert.ok(args[2] >= Math.floor(source.width / 2));
                    assert.ok(args[3] >= Math.floor(source.height / 2));
                }
            }
        },
        createLinearGradient() {
            return { addColorStop(position, color) {
                assert.ok(position >= 0 && position <= 1);
                stops.push([position, color]);
            } };
        },
        getImageData() { throw Error('Cross-origin artwork must not require pixel readback'); },
    };
    canvas.getContext = (_, options) => {
        if (isTarget && options) assert.equal(options.willReadFrequently, true, 'Use a software-friendly backing for the canvas fallback');
        return context;
    };
    canvas.toBlob = callback => {
        if (!canvas.originClean) throw new Error('Tainted canvas');
        queueMicrotask(() => callback({ type: 'image/png' }));
    };
    return canvas;
}
const requests = [], revoked = [];
let urlSequence = 0, failImageLoads = false, holdBlobDecode = false;
const pendingDecodes = [];
const document = {
    createElement(tag) {
        if (tag === 'canvas') return createCanvas();
        assert.equal(tag, 'img');
        const img = {
            originClean: true, complete: true, naturalWidth: 1280, naturalHeight: 720,
            decode() {
                if (holdBlobDecode && this.url.startsWith('blob:')) return new Promise(resolve => pendingDecodes.push(resolve));
                return Promise.resolve();
            },
            removeAttribute() {},
            set src(value) {
                this.url = value;
                requests.push([value, this.crossOrigin]);
                queueMicrotask(() => failImageLoads ? this.onerror?.() : this.onload?.());
            },
        };
        return img;
    },
};
const target = createCanvas(true);
const parent = { clientWidth: 360, clientHeight: 203, querySelector: () => image };
const surface = { parentElement: parent, dataset: {}, style: {
    backgroundImage: '', removeProperty() { this.backgroundImage = ''; },
} };
target.parentElement = surface;
target.ownerDocument = document;
const pref = { get matches() { return reduced; }, addEventListener: (_, fn) => { preferenceChange = fn; }, removeEventListener() {} };
const { RasterArtworkGlass } = load('components/raster-artwork-glass.tsx', {
    react: h.react, 'react/jsx-runtime': h.jsx,
}, {
    window: { matchMedia: () => pref },
    URLSearchParams,
    URL: Object.assign(class extends URL {}, {
        createObjectURL: () => `blob:fixture-${++urlSequence}`,
        revokeObjectURL: url => revoked.push(url),
    }),
    ResizeObserver: class {
        constructor(fn) { resize = fn; }
        observe() {}
        disconnect() { removed++; }
    },
});
const render = (profile = 'resume') => {
    const tree = h.render(RasterArtworkGlass, { source: image.src, profile });
    if (profile === 'resume') {
        tree.props.ref.current = surface;
        tree.props.children.props.ref.current = target;
        target.parentElement = surface;
    } else {
        tree.props.ref.current = target;
        target.parentElement = parent;
    }
    h.flush();
};
async function main() {
    render();
    assert.equal(surface.dataset.glassPainted, 'true');
    assert.equal(sourceReads, 1, 'Use the existing decoded image once');
    assert.equal(commits, 1);
    assert.equal(target.width, 360);
    assert.equal(target.height, 203);
    assert.deepEqual(stops.filter(([p]) => p === .70 || p === .78 || p === 1).map(([p]) => p), [.70, .78, .78, 1]);
    render();
    resize();
    resize();
    assert.equal(commits, 1, 'Unchanged geometry and rerenders do not repaint');
    parent.clientWidth = 320;
    resize();
    assert.equal(commits, 2);
    reduced = true;
    preferenceChange();
    assert.equal(commits, 2, 'Respect reduced transparency');
    image.currentSrc = 'https://example.invalid/new-responsive.jpg';
    reduced = false;
    preferenceChange();
    assert.equal(commits, 3, 'Redraw only when the actual responsive image changes');
    render('hero');
    assert.equal(commits, 4, 'Hero glass uses the same stable raster pipeline');
    assert.ok(stops.some(([position]) => position === 1), 'Hero band gradients remain in bounds');
    // A browser can discard the canvas backing store while its image and layout
    // remain unchanged. Treat context restoration as a new paint, not a resize.
    contextLost = true;
    canvasListeners.get('contextlost')?.();
    assert.equal(target.dataset.glassPainted, undefined, 'A lost backing store is no longer advertised as painted');
    resize();
    assert.equal(commits, 4, 'Do not attempt to publish pixels to a lost context');
    contextLost = false;
    canvasListeners.get('contextrestored')?.();
    assert.equal(commits, 5, 'Restore the existing image at the same geometry');
    assert.equal(target.dataset.glassPainted, 'true');
    resize();
    assert.equal(commits, 5, 'Restored pixels remain retained');
    // A public CORS source can become a normal image without needing a live
    // canvas when the user presses a card. Wait for encoding and decode.
    image.currentSrc = 'https://image.tmdb.org/t/p/w780/fixture.jpg';
    render('resume');
    await new Promise(setImmediate);
    assert.equal(surface.dataset.glassStatic, 'true');
    assert.equal(surface.dataset.glassPainted, 'true');
    assert.deepEqual(requests.slice(-2), [[image.currentSrc, 'anonymous'], ['blob:fixture-1', undefined]]);
    assert.equal(surface.style.backgroundImage, 'url("blob:fixture-1")');
    assert.equal(target.width, 1, 'Release the live canvas backing after the bitmap is ready');
    const before = commits;
    render('resume'); resize();
    assert.equal(commits, before, 'A press or unchanged geometry does not rebuild the static bitmap');
    contextLost = true;
    canvasListeners.get('contextlost')?.();
    assert.equal(surface.dataset.glassPainted, 'true', 'Static glass remains ready even when the canvas is lost');
    contextLost = false;
    canvasListeners.get('contextrestored')?.();
    assert.equal(commits, before, 'Do not redraw an already-published static bitmap');
    image.currentSrc = 'https://image.tmdb.org/t/p/w780/second.jpg';
    failImageLoads = true;
    resize();
    await new Promise(setImmediate);
    assert.equal(surface.dataset.glassStatic, undefined, 'Keep the painted fallback if CORS loading fails');
    assert.equal(surface.dataset.glassPainted, 'true');
    assert.ok(revoked.includes('blob:fixture-1'), 'Release replaced bitmap URLs');

    // Same-origin (or already CORS-clean) artwork needs no second image request.
    // A late blob decode cannot replace pixels from a newer responsive source.
    failImageLoads = false;
    image.originClean = true;
    holdBlobDecode = true;
    image.currentSrc = '/artwork-old.jpg';
    resize();
    await new Promise(setImmediate);
    assert.equal(surface.dataset.glassStatic, undefined, 'Keep the fallback until the encoded image decodes');
    assert.deepEqual(requests.at(-1), ['blob:fixture-2', undefined]);
    assert.equal(pendingDecodes.length, 1);
    holdBlobDecode = false;
    image.currentSrc = '/artwork-new.jpg';
    const requestCount = requests.length;
    resize();
    await new Promise(setImmediate);
    assert.deepEqual(requests.slice(requestCount), [['blob:fixture-3', undefined]], 'Origin-clean sources do not refetch artwork');
    assert.equal(surface.style.backgroundImage, 'url("blob:fixture-3")');
    assert.ok(revoked.includes('blob:fixture-2'), 'Cancel and release an in-flight decode immediately');
    pendingDecodes[0]();
    await new Promise(setImmediate);
    assert.equal(surface.style.backgroundImage, 'url("blob:fixture-3")', 'Ignore stale decode results after a source change');
    assert.ok(revoked.includes('blob:fixture-2'), 'Release stale object URLs');
    h.unmount();
    assert.ok(revoked.includes('blob:fixture-3'), 'Release the visible bitmap on unmount');
    assert.equal(canvasListeners.size, 0);
    assert.equal(decodeListeners.size, 0);
    assert.equal(removed, 3);
    console.log('PASS: retained glass, static decoded bitmap, CORS fallback, canvas recovery, stable geometry and cleanup');
}
main().catch(error => { console.error(error); process.exitCode = 1; });
