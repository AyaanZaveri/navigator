import { artworkSampleUrl, publicArtworkUrl } from "./artwork";
import { renderEpisodeGlassSteps, type EpisodeGlassPixels } from "./episode-glass";

export type EpisodeGlassImage = { width: number; height: number; data: Uint8Array };
type Job = {
    key: string;
    source: string;
    imageEnd: number;
    users: number;
    controller: AbortController;
    result: Promise<EpisodeGlassImage | null>;
    resolve: (image: EpisodeGlassImage | null) => void;
};

// Keep small completed derivatives across rail remounts. Work is serial and
// all mounted cards can request it eagerly; season changes cancel queued work.
const cache = new Map<string, EpisodeGlassImage>();
const pending = new Map<string, Job>();
const queue: Job[] = [];
const CACHE_LIMIT = 40;
let active = false;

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

function renderInWorker(source: EpisodeGlassPixels, imageEnd: number, signal: AbortSignal): Promise<EpisodeGlassImage | null> {
    if (typeof Worker !== "function") return idleRender(source, imageEnd, signal);
    try {
        const worker = new Worker(new URL("./episode-glass.worker.ts", import.meta.url), { type: "module" });
        return new Promise<EpisodeGlassImage | null>(resolve => {
            const finish = (result: EpisodeGlassImage | null) => {
                clearTimeout(timer);
                signal.removeEventListener("abort", abort);
                worker.terminate();
                resolve(result);
            };
            const abort = () => finish(null);
            const fallback = () => {
                finish(null);
            };
            const timer = setTimeout(abort, 4000);
            worker.onmessage = (event: MessageEvent<EpisodeGlassImage>) => finish(event.data);
            worker.onerror = fallback;
            worker.onmessageerror = fallback;
            signal.addEventListener("abort", abort, { once: true });
            // Keep the sample for the portable fallback if a browser blocks workers.
            try { worker.postMessage({ source, imageEnd }); } catch { fallback(); }
            if (signal.aborted) abort();
        }).then(result =>
            result || signal.aborted ? result : idleRender(source, imageEnd, signal));
    } catch { return idleRender(source, imageEnd, signal); }
}

async function drain() {
    if (active) return;
    active = true;
    try {
        while (queue.length) {
            const job = queue.shift()!;
            const { signal } = job.controller;
            let glass: EpisodeGlassImage | null = null;
            try {
                const pixels = signal.aborted ? null : await sample(job.source, signal);
                if (pixels && !signal.aborted) glass = await renderInWorker(pixels, job.imageEnd, signal);
                if (glass && !signal.aborted) {
                    cache.set(job.key, glass);
                    if (cache.size > CACHE_LIMIT) cache.delete(cache.keys().next().value!);
                }
            } catch { /* Keep the sharp still and the feathered placeholder. */ }
            if (pending.get(job.key) === job) pending.delete(job.key);
            job.resolve(signal.aborted ? null : glass);
        }
    } finally { active = false; }
}

export function requestEpisodeGlass(source: string, imageEnd: number) {
    const key = JSON.stringify([source, imageEnd]);
    const cached = cache.get(key);
    if (cached) {
        cache.delete(key); cache.set(key, cached);
        return { result: Promise.resolve(cached), release() {} };
    }
    let job = pending.get(key);
    if (!job || job.controller.signal.aborted) {
        let resolve!: Job["resolve"];
        const result = new Promise<EpisodeGlassImage | null>(done => { resolve = done; });
        job = { key, source, imageEnd, users: 0, controller: new AbortController(), result, resolve };
        pending.set(key, job); queue.push(job);
    }
    const task = job;
    task.users++;
    void drain();
    let released = false;
    return {
        result: task.result,
        release() {
            if (released) return;
            released = true;
            task.users--;
            queueMicrotask(() => {
                if (task.users || pending.get(key) !== task) return;
                task.controller.abort();
                pending.delete(key);
                const index = queue.indexOf(task);
                if (index >= 0) { queue.splice(index, 1); task.resolve(null); }
            });
        },
    };
}
