import { artworkSampleUrl, publicArtworkUrl } from "./artwork";
import { renderEpisodeGlassSteps, type EpisodeGlassPixels } from "./episode-glass";

export type EpisodeGlassImage = { width: number; height: number; data: Uint8Array };
type Job = {
    key: string;
    source: string;
    imageEnd: number;
    priority: number;
    order: number;
    users: number;
    controller: AbortController;
    result: Promise<EpisodeGlassImage | null>;
    resolve: (_image: EpisodeGlassImage | null) => void;
};
type RenderEntry = {
    job: Job;
    pixels: EpisodeGlassPixels;
};

// Keep completed derivatives across rail remounts. Prioritize active and
// nearby cards first, fetch small samples concurrently, and reuse one warm
// worker so visible cards finish with or before their sharp stills.
const cache = new Map<string, EpisodeGlassImage>();
const pending = new Map<string, Job>();
const sampleQueue: Job[] = [];
const renderQueue: RenderEntry[] = [];
const CACHE_LIMIT = 64;
const SAMPLE_CONCURRENCY = 4;
const WORKER_IDLE_MS = 30_000;

let sequence = 0;
let samplingCount = 0;
let rendering = false;
let pumpScheduled = false;
let worker: Worker | null = null;
let workerSequence = 0;
let workerIdleTimer: ReturnType<typeof setTimeout> | undefined;
let activeRender: { job: Job; cancel: () => void } | null = null;

function disposeWorker() {
    clearTimeout(workerIdleTimer);
    workerIdleTimer = undefined;
    worker?.terminate();
    worker = null;
}

function scheduleWorkerDisposal() {
    clearTimeout(workerIdleTimer);
    if (!worker || rendering || renderQueue.length || samplingCount || sampleQueue.length) return;
    workerIdleTimer = setTimeout(disposeWorker, WORKER_IDLE_MS);
}

function cacheKey(source: string, imageEnd: number) {
    return JSON.stringify([source, imageEnd]);
}

function takeHighestPriority<T>(list: T[], jobOf: (_entry: T) => Job): T | undefined {
    if (!list.length) return undefined;
    let bestIndex = 0;
    let best = jobOf(list[0]);
    for (let i = 1; i < list.length; i++) {
        const candidate = jobOf(list[i]);
        if (candidate.priority < best.priority || (candidate.priority === best.priority && candidate.order < best.order)) {
            bestIndex = i;
            best = candidate;
        }
    }
    return list.splice(bestIndex, 1)[0];
}

export function episodeGlassSources(source: string) {
    const safe = publicArtworkUrl(source);
    if (!safe) return [];
    const small = (width: number) => safe
        .replace(/\/t\/p\/(?:w\d+|original)\//, `/t/p/w${width}/`)
        .replace(/\/w\d+(\.jpg)$/i, (match, extension) =>
            safe.startsWith("https://episodes.metahub.space/") ? `/w${width}${extension}` : match);
    const preferred = small(300);
    return [...new Set([preferred, small(185), `${artworkSampleUrl(preferred)}&w=300`])];
}

export function peekEpisodeGlass(source: string, imageEnd: number): EpisodeGlassImage | undefined {
    const key = cacheKey(source, imageEnd);
    const cached = cache.get(key);
    if (!cached) return undefined;
    cache.delete(key);
    cache.set(key, cached);
    return cached;
}

async function sample(source: string, signal: AbortSignal): Promise<EpisodeGlassPixels | null> {
    for (const url of episodeGlassSources(source)) {
        if (signal.aborted) return null;
        const image = new Image();
        image.crossOrigin = "anonymous";
        image.decoding = "async";
        const loaded = await new Promise<boolean>(resolve => {
            const finish = (ok: boolean) => {
                clearTimeout(timeout);
                signal.removeEventListener("abort", abort);
                image.onload = image.onerror = null;
                resolve(ok);
            };
            const abort = () => finish(false);
            const timeout = setTimeout(abort, 3000);
            signal.addEventListener("abort", abort, { once: true });
            image.onload = () => finish(true);
            image.onerror = abort;
            image.src = url;
            if (signal.aborted) abort();
        });
        try {
            if (!loaded || signal.aborted || !image.naturalWidth || !image.naturalHeight) continue;
            const scale = Math.min(1, 300 / Math.max(image.naturalWidth, image.naturalHeight));
            const width = Math.max(1, Math.round(image.naturalWidth * scale));
            const height = Math.max(1, Math.round(image.naturalHeight * scale));
            const canvas = document.createElement("canvas");
            canvas.width = width;
            canvas.height = height;
            const context = canvas.getContext("2d", { willReadFrequently: true });
            if (!context) return null;
            context.drawImage(image, 0, 0, width, height);
            const rgba = context.getImageData(0, 0, width, height).data;
            const data = new Uint8Array(width * height * 3);
            for (let k = 0, i = 0; k < rgba.length; k += 4) {
                data[i++] = rgba[k]; data[i++] = rgba[k + 1]; data[i++] = rgba[k + 2];
            }
            return { width, height, data };
        } catch {
            // CORS-restricted providers can still display the ordinary still.
        } finally {
            image.src = "";
        }
    }
    return null;
}

async function idleRender(source: EpisodeGlassPixels, imageEnd: number, signal: AbortSignal) {
    const steps = renderEpisodeGlassSteps(source, imageEnd);
    try {
        while (!signal.aborted) {
            await new Promise<void>(resolve => {
                if (typeof requestIdleCallback === "function") requestIdleCallback(() => resolve(), { timeout: 100 });
                else setTimeout(resolve, 0);
            });
            if (signal.aborted) return null;
            const step = steps.next();
            if (step.done) return step.value;
        }
        return null;
    } finally { steps.return(undefined as never); }
}

function renderInWorker(job: Job, source: EpisodeGlassPixels, signal: AbortSignal): Promise<EpisodeGlassImage | null> {
    if (typeof Worker !== "function") return idleRender(source, job.imageEnd, signal);
    clearTimeout(workerIdleTimer);
    workerIdleTimer = undefined;
    try {
        worker ??= new Worker(new URL("./episode-glass.worker.ts", import.meta.url), { type: "module" });
        const current = worker;
        const id = ++workerSequence;
        return new Promise<EpisodeGlassImage | null>(resolve => {
            let done = false;
            const finish = (result: EpisodeGlassImage | null, resetWorker: boolean) => {
                if (done) return;
                done = true;
                clearTimeout(timer);
                signal.removeEventListener("abort", abort);
                if (activeRender?.job === job) activeRender = null;
                current.onmessage = current.onerror = current.onmessageerror = null;
                if (resetWorker) disposeWorker();
                resolve(result);
            };
            const abort = () => finish(null, true);
            const fallback = () => finish(null, true);
            const timer = setTimeout(fallback, 4000);
            activeRender = { job, cancel: abort };
            current.onmessage = (event: MessageEvent<EpisodeGlassImage & { id?: number }>) => {
                if (event.data?.id !== undefined && event.data.id !== id) return;
                finish({ width: event.data.width, height: event.data.height, data: event.data.data }, false);
            };
            current.onerror = event => {
                event.preventDefault?.();
                fallback();
            };
            current.onmessageerror = fallback;
            signal.addEventListener("abort", abort, { once: true });
            // Transfer a copy so the small sample stays intact for the idle fallback if workers fail.
            const copy = source.data.slice();
            try {
                current.postMessage({ id, source: { width: source.width, height: source.height, data: copy }, imageEnd: job.imageEnd }, [copy.buffer]);
            } catch {
                fallback();
            }
            if (signal.aborted) abort();
        }).then(result =>
            result || signal.aborted ? result : idleRender(source, job.imageEnd, signal));
    } catch {
        disposeWorker();
        return idleRender(source, job.imageEnd, signal);
    }
}

function finishJob(job: Job, glass: EpisodeGlassImage | null) {
    const { signal } = job.controller;
    if (glass && !signal.aborted) {
        cache.delete(job.key);
        cache.set(job.key, glass);
        if (cache.size > CACHE_LIMIT) cache.delete(cache.keys().next().value!);
    }
    if (pending.get(job.key) === job) pending.delete(job.key);
    job.resolve(signal.aborted ? null : glass);
}

async function pumpRender() {
    if (rendering) return;
    rendering = true;
    try {
        while (renderQueue.length) {
            const entry = takeHighestPriority(renderQueue, item => item.job)!;
            const { job, pixels } = entry;
            const { signal } = job.controller;
            let glass: EpisodeGlassImage | null = null;
            try {
                if (!signal.aborted) glass = await renderInWorker(job, pixels, signal);
            } catch { /* Keep the sharp still and the feathered placeholder. */ }
            finishJob(job, glass);
        }
    } finally {
        rendering = false;
        if (renderQueue.length) void pumpRender();
        else scheduleWorkerDisposal();
    }
}

function pumpSamples() {
    while (samplingCount < SAMPLE_CONCURRENCY && sampleQueue.length) {
        const job = takeHighestPriority(sampleQueue, item => item)!;
        const { signal } = job.controller;
        if (signal.aborted) {
            finishJob(job, null);
            continue;
        }
        samplingCount++;
        void sample(job.source, signal)
            .then(pixels => {
                if (pixels && !signal.aborted) {
                    renderQueue.push({ job, pixels });
                    void pumpRender();
                } else {
                    finishJob(job, null);
                }
            }, () => {
                finishJob(job, null);
            })
            .finally(() => {
                samplingCount--;
                pumpSamples();
                scheduleWorkerDisposal();
            });
    }
}

function schedulePump() {
    if (pumpScheduled) return;
    pumpScheduled = true;
    // Let all mounted cards in the current React commit register their priorities
    // before picking the first batch, so active and visible episodes go first.
    queueMicrotask(() => {
        pumpScheduled = false;
        pumpSamples();
        if (renderQueue.length) void pumpRender();
    });
}

export function requestEpisodeGlass(source: string, imageEnd: number, priority = 100) {
    const key = cacheKey(source, imageEnd);
    const cached = peekEpisodeGlass(source, imageEnd);
    if (cached) {
        return { result: Promise.resolve(cached), release() {}, setPriority() {} };
    }
    let job = pending.get(key);
    if (!job || job.controller.signal.aborted) {
        let resolve!: Job["resolve"];
        const result = new Promise<EpisodeGlassImage | null>(done => { resolve = done; });
        job = { key, source, imageEnd, priority, order: ++sequence, users: 0, controller: new AbortController(), result, resolve };
        pending.set(key, job);
        sampleQueue.push(job);
    } else if (priority < job.priority) {
        job.priority = priority;
    }
    const task = job;
    task.users++;
    schedulePump();
    let released = false;
    return {
        result: task.result,
        setPriority(nextPriority: number) {
            if (!released && nextPriority < task.priority) task.priority = nextPriority;
        },
        release() {
            if (released) return;
            released = true;
            task.users--;
            queueMicrotask(() => {
                if (task.users || pending.get(key) !== task) return;
                task.controller.abort();
                pending.delete(key);
                const sampleIndex = sampleQueue.indexOf(task);
                if (sampleIndex >= 0) {
                    sampleQueue.splice(sampleIndex, 1);
                    task.resolve(null);
                    return;
                }
                const renderIndex = renderQueue.findIndex(entry => entry.job === task);
                if (renderIndex >= 0) {
                    renderQueue.splice(renderIndex, 1);
                    task.resolve(null);
                    return;
                }
                if (activeRender?.job === task) activeRender.cancel();
            });
        },
    };
}
