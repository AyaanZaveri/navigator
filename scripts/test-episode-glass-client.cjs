const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');

const sampleOrder = [];
const imageCallbacks = new Map();
let workersCreated = 0;
let workersTerminated = 0;
const workerMessages = [];

class MockImage {
    constructor() {
        this.naturalWidth = 300;
        this.naturalHeight = 169;
    }
    set src(value) {
        this._src = value;
        if (!value) return;
        sampleOrder.push(value);
        imageCallbacks.set(value, () => this.onload?.());
    }
    get src() { return this._src; }
}

class MockWorker {
    constructor() {
        workersCreated++;
    }
    postMessage(payload) {
        workerMessages.push(payload);
        queueMicrotask(() => {
            this.onmessage?.({
                data: {
                    id: payload.id,
                    width: 2,
                    height: 2,
                    data: new Uint8Array([payload.source.data[0], 1, 2, 255]),
                },
            });
        });
    }
    terminate() {
        workersTerminated++;
    }
}

const document = {
    createElement(tag) {
        assert.equal(tag, 'canvas');
        return {
            width: 0,
            height: 0,
            getContext() {
                let fill = 42;
                return {
                    drawImage(img) {
                        const match = img.src.match(/ep(\d+)/);
                        fill = match ? Number(match[1]) : 42;
                    },
                    getImageData(_x, _y, w, h) {
                        const data = new Uint8ClampedArray(w * h * 4);
                        data[0] = fill;
                        return { data };
                    },
                };
            },
        };
    },
};

const sourceText = fs.readFileSync('lib/episode-glass-client.ts', 'utf8')
    .replaceAll('import.meta.url', '"https://navigator.local/lib/episode-glass-client.ts"');
const transpiled = ts.transpileModule(sourceText, {
    compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS, esModuleInterop: true },
}).outputText;
const clientContext = {
    exports: {},
    console,
    setTimeout(callback, delay) {
        const timer = setTimeout(callback, delay);
        timer.unref?.();
        return timer;
    },
    clearTimeout,
    queueMicrotask,
    AbortController,
    AbortSignal,
    Image: MockImage,
    Worker: MockWorker,
    document,
    URL,
    require(name) {
        if (name === './artwork') {
            return {
                publicArtworkUrl: url => url,
                artworkSampleUrl: url => `https://wsrv.nl/?url=${encodeURIComponent(url)}`,
            };
        }
        if (name === './episode-glass') {
            return {
                *renderEpisodeGlassSteps() {
                    throw new Error('Should use persistent worker when available');
                },
            };
        }
        return require(name);
    },
};
vm.runInNewContext(transpiled, clientContext);
const client = clientContext.exports;

async function run() {
    const url = n => `https://image.tmdb.org/t/p/w1280/ep${n}.jpg`;
    const sampleUrl = n => `https://image.tmdb.org/t/p/w300/ep${n}.jpg`;

    // Mount 7 cards in DOM order with Episode 7 active (priority 0),
    // Episode 6 neighbor (priority 1), and Episodes 1-5 further away.
    const r1 = client.requestEpisodeGlass(url(1), 0.526, 6);
    const r2 = client.requestEpisodeGlass(url(2), 0.526, 5);
    const r3 = client.requestEpisodeGlass(url(3), 0.526, 4);
    const r4 = client.requestEpisodeGlass(url(4), 0.526, 3);
    const r5 = client.requestEpisodeGlass(url(5), 0.526, 2);
    const r6 = client.requestEpisodeGlass(url(6), 0.526, 1);
    const r7 = client.requestEpisodeGlass(url(7), 0.526, 0);

    // Promote Episode 2 before the microtask pump runs.
    r2.setPriority(0);

    await Promise.resolve();
    // Up to 4 samples start concurrently, ordered by priority (ep2 & ep7 first, then ep6, ep5).
    assert.deepEqual(sampleOrder, [sampleUrl(2), sampleUrl(7), sampleUrl(6), sampleUrl(5)],
        'Highest-priority active and neighbor episodes fetch concurrently before offscreen DOM-order cards');

    // Complete all queued samples and verify one warm worker is reused for every card.
    const finishAll = async () => {
        for (let step = 0; step < 20; step++) {
            const pending = [...imageCallbacks.entries()];
            imageCallbacks.clear();
            for (const [, trigger] of pending) trigger();
            await new Promise(resolve => setTimeout(resolve, 0));
        }
    };
    const [g1, g2, g3, g4, g5, g6, g7] = await Promise.all([
        r1.result, r2.result, r3.result, r4.result, r5.result, r6.result, r7.result,
        finishAll(),
    ]);

    assert.equal(g7.data[0], 7);
    assert.equal(g6.data[0], 6);
    assert.equal(g2.data[0], 2);
    assert.equal(g1.data[0], 1);
    assert.equal(workersCreated, 1, 'Reuse one persistent worker across all cards instead of spawning one per card');
    assert.equal(workersTerminated, 0, 'Keep the warm worker alive while active');
    assert.equal(workerMessages.length, 7);

    // Cached derivatives are available synchronously via peekEpisodeGlass.
    const peeked = client.peekEpisodeGlass(url(7), 0.526);
    assert.equal(peeked, g7, 'peekEpisodeGlass returns cached bitmaps synchronously');

    console.log('PASS: episode glass client prioritizes active/promoted cards, fetches samples concurrently, reuses one warm worker, and supports synchronous cache peeks');
}

run().catch(error => { console.error(error); process.exitCode = 1; });
