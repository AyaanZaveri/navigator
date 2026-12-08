const assert = require('node:assert/strict');
const { load, hooks } = require('./test-support/react-hooks.cjs');
const h = hooks();
let resize, preferenceChange, reduced = false, sourceReads = 0, commits = 0, removed = 0;
const stops = [];
const decodeListeners = new Map();
const canvasListeners = new Map();
let contextLost = false;
const targetOptions = [];
const imageDraws = [];
const image = {
    complete: true, naturalWidth: 1280, naturalHeight: 720,
    src: 'https://example.invalid/source.jpg', currentSrc: 'https://example.invalid/source.jpg',
    decode: async () => {},
    addEventListener: (name, fn) => decodeListeners.set(name, fn),
    removeEventListener: name => decodeListeners.delete(name),
};
function createCanvas(isTarget = false) {
    const canvas = { dataset: {}, width: 0, height: 0,
        addEventListener: (name, fn) => canvasListeners.set(name, fn),
        removeEventListener: name => canvasListeners.delete(name),
    };
    const context = {
        isContextLost: () => isTarget && contextLost,
        clearRect() {},
        fillRect() {},
        drawImage(source, ...args) {
            if (source === image) { sourceReads++; imageDraws.push(args); }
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
    canvas.getContext = (_kind, options) => { if (isTarget) targetOptions.push(options); return context; };
    return canvas;
}
const target = createCanvas(true);
target.parentElement = { clientWidth: 360, clientHeight: 203, querySelector: () => image };
target.ownerDocument = { createElement: () => createCanvas() };
const pref = { get matches() { return reduced; }, addEventListener: (_, fn) => { preferenceChange = fn; }, removeEventListener() {} };
const { RasterArtworkGlass } = load('components/raster-artwork-glass.tsx', {
    react: h.react, 'react/jsx-runtime': h.jsx,
}, {
    window: { matchMedia: () => pref },
    ResizeObserver: class {
        constructor(fn) { resize = fn; }
        observe() {}
        disconnect() { removed++; }
    },
});
const render = (profile = 'resume') => {
    const tree = h.render(RasterArtworkGlass, { source: image.src, profile });
    tree.props.ref.current = target;
    h.flush();
};
render();
assert.equal(target.dataset.glassPainted, 'true');
assert.equal(sourceReads, 1, 'Use the existing decoded image once');
assert.equal(commits, 1);
assert.equal(targetOptions.at(-1)?.willReadFrequently, true, 'Prefer software-backed retained glass for resume cards');
assert.equal(target.width, 360);
assert.equal(target.height, 203);
assert.deepEqual(stops.filter(([p]) => p === .70 || p === .78 || p === 1).map(([p]) => p), [.70, .78, .78, 1]);
render();
resize();
resize();
assert.equal(commits, 1, 'Unchanged geometry and rerenders do not repaint');
target.parentElement.clientWidth = 320;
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
assert.equal(targetOptions.at(-1), undefined, 'Do not change the hero canvas backing');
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
// A `w` srcset makes naturalWidth density-corrected, so a source rectangle in
// those units can select the wrong pixels. Draw the whole image instead, at
// the sharp image's computed object-position.
assert.equal(imageDraws.at(-1).length, 4, 'Hero glass draws the whole image without a source rectangle');
let computedPosition = '50% 50%';
image.ownerDocument = { defaultView: { getComputedStyle: () => ({ objectPosition: computedPosition }) } };
target.parentElement.clientWidth = 315;
target.parentElement.clientHeight = 308;
resize();
{
    const [dx, dy, drawWidth, drawHeight] = imageDraws.at(-1);
    assert.equal(drawHeight, 308, 'A tall phone hero fills the canvas height');
    assert.ok(Math.abs(drawWidth - 308 * 16 / 9) < 1e-6);
    assert.ok(Math.abs(dx - (315 - drawWidth) / 2) < 1e-6, 'Center the crop like object-position: center');
    assert.equal(dy, 0);
}
const paints = commits;
computedPosition = '50% 12%';
resize();
assert.equal(commits, paints + 1, 'Repaint when the breakpoint changes object-position');
target.parentElement.clientWidth = 640;
target.parentElement.clientHeight = 300;
resize();
{
    const [, dy, , drawHeight] = imageDraws.at(-1);
    assert.ok(Math.abs(dy - (300 - drawHeight) * .12) < 1e-6, 'Follow the desktop vertical position');
}
delete image.ownerDocument;
h.unmount();
assert.equal(canvasListeners.size, 0);
assert.equal(decodeListeners.size, 0);
assert.equal(removed, 2);
console.log('PASS: one retained raster, bounded progressive downsampling, no cross-origin readback, stable geometry, responsive source and cleanup');
