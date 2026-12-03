import { resolveWebGpuSource } from './webgpu-source';
import { PreviewCache } from './preview-frames';
import { WebGpuThumbnailRenderer } from './webgpu-thumbnail-renderer';
import { MkvKeyframeIndex } from './mkv-keyframe-index';
import type { CanvasSink, EncodedPacket, EncodedPacketSink, Input, InputVideoTrack } from 'mediabunny';

const MAX_KEYFRAME_RANGES = 256;
const HEAD_CHUNK_BYTES = 128 * 1024;
const RANGE_CHUNK_BYTES = 256 * 1024;
const MAX_RANGE_CACHE_BYTES = 16 * 1024 * 1024;
const FETCH_TIMEOUT_MS = 5_000;
/** Matroska keyframe reads in flight at once. A jump then starts at once,
 * while older reads finish into the cache. Browsers allow six per host. */
const PARALLEL_KEYFRAME_READS = 3;

type CachedRange = { start: number; end: number; bytes: Uint8Array };
type DecoderConfig = Parameters<VideoDecoder['configure']>[0];

/** Bounded HTTP/1.1 keep-alive range reader. Unlike open-ended streaming reads,
 * every range finishes cleanly so Chrome reuses the warm TCP/TLS socket. */
export class BoundedRangeReader {
    private cache: CachedRange[] = [];
    private cacheBytes = 0;
    private inflight = new Map<string, Promise<CachedRange>>();
    private sizePromise?: Promise<number>;
    private fileSize: number | null = null;
    private activeUrl: string;
    private signal: AbortSignal;
    private fetchImpl: typeof fetch;
    constructor(url: string, signal: AbortSignal, fetchImpl: typeof fetch = fetch) {
        this.activeUrl = url;
        this.signal = signal;
        this.fetchImpl = fetchImpl;
    }
    getSize(): Promise<number> {
        if (this.fileSize !== null) return Promise.resolve(this.fileSize);
        return this.sizePromise ??= this.probeSize();
    }
    private async probeSize(): Promise<number> {
        const block = await this.fetchBlock(0, HEAD_CHUNK_BYTES - 1, true);
        if (this.fileSize === null) throw new Error('Thumbnail extraction requires Content-Range total size');
        this.store(block);
        return this.fileSize;
    }
    read(start: number, end: number): Uint8Array | Promise<Uint8Array> {
        const hit = this.lookup(start, end);
        if (hit) return hit;
        return this.readAsync(start, end);
    }
    private async readAsync(start: number, end: number): Promise<Uint8Array> {
        const size = await this.getSize();
        if (start >= size || end > size) throw new Error('Requested byte range exceeds file size');
        const hit = this.lookup(start, end);
        if (hit) return hit;

        const needed = end - start;
        let fetchStart = start;
        let fetchEnd: number;
        if (needed >= RANGE_CHUNK_BYTES) {
            fetchEnd = Math.min(size - 1, end - 1);
        } else if (size - start <= RANGE_CHUNK_BYTES) {
            // Tail index reads (Matroska Cues / MP4 moov at EOF) complete in one RTT.
            fetchStart = Math.max(0, size - RANGE_CHUNK_BYTES);
            fetchEnd = size - 1;
        } else {
            fetchEnd = Math.min(size - 1, start + RANGE_CHUNK_BYTES - 1);
        }
        const key = `${fetchStart}-${fetchEnd}`;
        let pending = this.inflight.get(key);
        if (!pending) {
            pending = this.fetchBlock(fetchStart, fetchEnd, false).then(block => {
                this.store(block);
                return block;
            }).finally(() => { this.inflight.delete(key); });
            this.inflight.set(key, pending);
        }
        const block = await pending;
        const offset = start - block.start;
        if (offset < 0 || offset + needed > block.bytes.length) {
            throw new Error('Bounded range response shorter than requested slice');
        }
        return block.bytes.subarray(offset, offset + needed);
    }
    private lookup(start: number, end: number): Uint8Array | null {
        for (let i = this.cache.length - 1; i >= 0; i--) {
            const entry = this.cache[i];
            if (entry.start <= start && entry.end >= end) {
                if (i !== this.cache.length - 1) {
                    this.cache.splice(i, 1);
                    this.cache.push(entry);
                }
                return entry.bytes.subarray(start - entry.start, end - entry.start);
            }
        }
        return null;
    }
    private store(entry: CachedRange) {
        if (entry.bytes.length === 0) return;
        this.cache.push(entry);
        this.cacheBytes += entry.bytes.length;
        while (this.cacheBytes > MAX_RANGE_CACHE_BYTES && this.cache.length > 1) {
            const oldest = this.cache.shift()!;
            this.cacheBytes -= oldest.bytes.length;
        }
    }
    private async fetchBlock(start: number, end: number, captureSize: boolean): Promise<CachedRange> {
        let lastError: unknown;
        const doFetch = this.fetchImpl;
        for (let attempt = 0; attempt < 2; attempt++) {
            if (this.signal.aborted) throw new DOMException('Aborted', 'AbortError');
            try {
                const response = await doFetch(this.activeUrl, {
                    headers: { Range: `bytes=${start}-${end}` },
                    signal: AbortSignal.any([this.signal, AbortSignal.timeout(FETCH_TIMEOUT_MS)]),
                });
                if (!response.ok) throw new Error(`HTTP ${response.status} reading preview range`);
                // Do not download a multi-GB body from a server ignoring Range.
                if (response.status !== 206) {
                    await response.body?.cancel().catch(() => {});
                    throw new Error('Thumbnail extraction requires HTTP ranges');
                }
                const encoding = response.headers.get('Content-Encoding')?.trim().toLowerCase();
                if (encoding && encoding !== 'identity') {
                    await response.body?.cancel().catch(() => {});
                    throw new Error(`Unsupported preview Content-Encoding: ${encoding}`);
                }
                if (captureSize || this.fileSize === null) {
                    const contentRange = response.headers.get('Content-Range');
                    const match = contentRange ? /\/(\d+)$/.exec(contentRange.trim()) : null;
                    if (match) this.fileSize = Number(match[1]);
                }
                if (response.redirected && response.url) this.activeUrl = response.url;
                const bytes = new Uint8Array(await response.arrayBuffer());
                return { start, end: start + bytes.length, bytes };
            } catch (error) {
                lastError = error;
                if (this.signal.aborted || attempt === 1) break;
                if (error instanceof Error && /requires HTTP ranges|Unsupported preview|HTTP 4\d\d/.test(error.message)) break;
                await new Promise(resolve => setTimeout(resolve, 150));
            }
        }
        throw lastError instanceof Error ? lastError : new Error(String(lastError));
    }
    clear() {
        this.cache = [];
        this.cacheBytes = 0;
        this.inflight.clear();
    }
}

/** Sparse WebCodecs + WebGPU decoding avoids a second full-size HTML video pipeline. */
export class RangePreviewFrames {
    private cache = new PreviewCache(256, src => URL.revokeObjectURL(src));
    private keyframeRanges = new Map<number, number>();
    private packets?: EncodedPacketSink;
    private input?: Input;
    private track?: InputVideoTrack;
    private sink?: CanvasSink;
    private canvasSinkCtor?: typeof CanvasSink;
    private reader?: BoundedRangeReader;
    private mkvIndex: MkvKeyframeIndex | null = null;
    private canScanNextKeyPacket = false;
    private decoder?: VideoDecoder;
    private decoderConfig?: DecoderConfig;
    private decoderWaiter?: { resolve: (_frame: VideoFrame | null) => void; reject: (_err: unknown) => void; received: boolean };
    private renderer?: WebGpuThumbnailRenderer;
    private targetWidth = 448;
    private targetHeight = 252;
    private rotation = 0;
    private wanted: number | null = null;
    private running = false;
    private closed = false;
    private timer?: ReturnType<typeof setTimeout>;
    private opening?: Promise<boolean>;
    private abort = new AbortController();
    private source: string;
    private ready: (_time: number, _src: string | null) => void;
    private unavailable: () => void;
    private exact: boolean;
    private lastKeyframeStart: number | null = null;
    private lastDirection: -1 | 0 | 1 = 0;
    private prefetchTime: number | null = null;
    /** Indexed Matroska reads by cue, and the newest target waiting for a slot. */
    private cueReads = new Map<number, Promise<void>>();
    private queuedCue: number | null = null;
    /** Time of the picture last offered, so older work never replaces a closer one. */
    private shown: number | null = null;
    private decodeLock: Promise<void> = Promise.resolve();

    constructor(source: string, ready: (_time: number, _src: string | null) => void, unavailable: () => void, exact = false) {
        this.source = source; this.ready = ready; this.unavailable = unavailable;
        this.exact = exact;
    }
    cached(time: number) {
        return this.cache.get(time) ?? this.keyframeAt(time);
    }
    private keyframeAt(time: number) {
        for (const [start, end] of this.keyframeRanges) {
            if (time >= start && time <= end) return this.cache.get(start);
        }
    }
    want(time: number) {
        if (this.closed || this.wanted === time) return;
        this.wanted = time;
        const cached = this.cached(time);
        if (cached) {
            this.offer(time, cached, true);
            return;
        }
        // Indexed Matroska reads run in parallel, so a far jump never waits
        // for a keyframe the pointer already left.
        if (this.parallelCues() && !this.running) {
            this.readCue(this.mkvIndex!.findCueIndex(time), false);
            return;
        }
        void this.pump();
    }
    cancel() { this.wanted = null; this.prefetchTime = null; this.queuedCue = null; this.shown = null; }
    /** Shows the target's picture, or during motion a picture closer to it than the last one. */
    private offer(at: number, src: string, target: boolean) {
        const wanted = this.wanted;
        if (wanted === null) return;
        if (!target && this.shown !== null && Math.abs(at - wanted) > Math.abs(this.shown - wanted)) return;
        this.shown = at;
        this.ready(at, src);
    }
    private parallelCues() {
        return !this.exact && !!this.mkvIndex && !!this.decoderConfig && typeof EncodedVideoChunk !== 'undefined';
    }
    private readCue(cueIndex: number, prefetch: boolean) {
        const index = this.mkvIndex;
        const cue = index?.cues[cueIndex];
        if (this.closed || !index || !cue || this.cache.get(cue.timestamp) || this.cueReads.has(cueIndex)) return;
        if (this.cueReads.size >= PARALLEL_KEYFRAME_READS) {
            if (!prefetch) this.queuedCue = cueIndex;
            return;
        }
        const read = this.loadCue(index, cueIndex, prefetch).catch(() => {}).finally(() => {
            this.cueReads.delete(cueIndex);
            const next = this.queuedCue;
            this.queuedCue = null;
            const wanted = this.wanted;
            if (next !== null && wanted !== null && this.mkvIndex === index && index.findCueIndex(wanted) === next) this.readCue(next, false);
            else this.startPrefetch();
        });
        this.cueReads.set(cueIndex, read);
    }
    private async loadCue(index: MkvKeyframeIndex, cueIndex: number, prefetch: boolean) {
        const cue = index.cues[cueIndex];
        const kf = await index.readKeyframe(cueIndex).catch(() => null);
        if (this.closed || this.mkvIndex !== index) return;
        if (!kf || kf.data.length === 0) {
            // Corrupt or mismatched cue offsets: the serial path falls back to Mediabunny.
            this.mkvIndex = null;
            if (this.wanted !== null) void this.pump();
            return;
        }
        const blob = await this.decodeChunkDirect(new EncodedVideoChunk({
            type: 'key',
            timestamp: Math.max(0, Math.round(kf.timestamp * 1e6)),
            data: kf.data,
        }));
        if (this.closed) return;
        const wanted = this.wanted;
        const target = !prefetch && wanted !== null && index.findCueIndex(wanted) === cueIndex;
        if (!blob) {
            if (target) void this.pump();
            return;
        }
        const src = URL.createObjectURL(blob);
        this.cache.set(cue.timestamp, src, blob.size);
        const nextCueTs = cueIndex + 1 < index.cues.length ? index.cues[cueIndex + 1].timestamp : null;
        const prevCueTs = cueIndex > 0 ? index.cues[cueIndex - 1].timestamp : null;
        const reached = target ? wanted! : cue.timestamp;
        this.recordInterval(cue.timestamp, nextCueTs !== null ? Math.max(reached, nextCueTs - 0.001) : Math.max(cue.timestamp, reached));
        if (prefetch) return;
        if (target) {
            this.updatePrefetch(cue.timestamp, nextCueTs, prevCueTs);
            this.offer(wanted!, src, true);
        } else {
            this.offer(cue.timestamp, src, false);
        }
    }
    private startPrefetch() {
        const at = this.prefetchTime;
        if (at === null || this.closed || !this.mkvIndex || this.wanted === null || this.cueReads.size >= PARALLEL_KEYFRAME_READS) return;
        this.prefetchTime = null;
        if (!this.cached(at)) this.readCue(this.mkvIndex.findCueIndex(at), true);
    }
    /** Warm the demuxer, hardware decoder, and WebGPU pipeline after playback starts. */
    async prepare() { try { await this.initialize(); } catch { this.fail(); } }
    private initialize() { return this.opening ??= this.open(); }

    private async open(): Promise<boolean> {
        const [module, source] = await Promise.all([
            import('mediabunny'),
            resolveWebGpuSource(this.source, AbortSignal.any([this.abort.signal, AbortSignal.timeout(FETCH_TIMEOUT_MS)])),
        ]);
        const { Input, UrlSource, CustomSource, CanvasSink, EncodedPacketSink, MP4, MATROSKA, WEBM, QTFF } = module;
        if (this.closed) return false;
        this.canvasSinkCtor = CanvasSink;

        const mediaSource = typeof CustomSource === 'function'
            ? (() => {
                const reader = new BoundedRangeReader(source, this.abort.signal);
                this.reader = reader;
                return new CustomSource({
                    getSize: () => reader.getSize(),
                    read: (start, end) => reader.read(start, end),
                    maxCacheSize: MAX_RANGE_CACHE_BYTES,
                    prefetchProfile: 'none',
                    handleUnhandledError: () => this.fail(),
                });
            })()
            : new UrlSource(source, {
                maxCacheSize: MAX_RANGE_CACHE_BYTES, parallelism: 2,
                getRetryDelay: attempts => attempts < 1 ? 0.5 : null,
                handleUnhandledError: () => this.fail(),
                fetchFn: (async (...args: Parameters<typeof fetch>) => {
                    const [url, options] = args;
                    const signals = [this.abort.signal, AbortSignal.timeout(FETCH_TIMEOUT_MS)];
                    if (options?.signal) signals.push(options.signal);
                    const response = await fetch(url, { ...options, signal: AbortSignal.any(signals) });
                    // Do not download a multi-GB body from a server ignoring Range.
                    if (response.ok && response.status !== 206 && new Headers(options?.headers).has('Range')) {
                        await response.body?.cancel();
                        throw new Error('Thumbnail extraction requires HTTP ranges');
                    }
                    // The demuxer skips size inference whenever Content-Encoding
                    // exists. MediaFlow can send "identity" for unencoded ranges.
                    if (response.status === 206 && response.headers.get('Content-Encoding')?.trim().toLowerCase() === 'identity') {
                        const headers = new Headers(response.headers);
                        headers.delete('Content-Encoding');
                        const unencoded = new Response(response.body, { status: response.status, statusText: response.statusText, headers });
                        if (response.redirected) Object.defineProperties(unencoded, {
                            redirected: { value: true }, url: { value: response.url },
                        });
                        return unencoded;
                    }
                    return response;
                }) as typeof fetch,
            });

        this.input = new Input({ formats: [MP4, MATROSKA, WEBM, QTFF], source: mediaSource });
        const track = await this.input.getPrimaryVideoTrack();
        if (!track || !await track.canDecode()) throw new Error('WebCodecs cannot decode this stream');
        if (this.closed) return false;
        this.track = track;
        const width = await track.getDisplayWidth(), height = await track.getDisplayHeight();
        if (this.closed) return false;
        const scale = Math.min(448 / width, 252 / height, 1);
        this.targetWidth = Math.max(1, Math.round(width * scale));
        this.targetHeight = Math.max(1, Math.round(height * scale));
        this.rotation = typeof track.rotation === 'number' ? track.rotation : 0;
        if (!this.exact) this.packets = new EncodedPacketSink(track);

        // Prefer one persistent hardware VideoDecoder + WebGPU renderer for keyframe
        // scrubbing to avoid per-thumbnail decoder teardown overhead.
        if (!this.exact && typeof VideoDecoder !== 'undefined' && typeof track.getDecoderConfig === 'function') {
            this.renderer ??= new WebGpuThumbnailRenderer();
            const [config, format, mkvIndex] = await Promise.all([
                track.getDecoderConfig(),
                typeof this.input.getFormat === 'function' ? this.input.getFormat().catch(() => null) : Promise.resolve(null),
                this.reader ? MkvKeyframeIndex.open(this.reader).catch(() => null) : Promise.resolve(null),
                this.renderer.warm(this.targetWidth, this.targetHeight),
            ]);
            if (this.closed) return false;
            const formatName = (format as { name?: string } | null)?.name ?? '';
            this.canScanNextKeyPacket = /MP4|QuickTime/i.test(formatName);
            this.mkvIndex = mkvIndex;
            if (config) {
                const hwConfig: DecoderConfig = { ...config, hardwareAcceleration: 'prefer-hardware', optimizeForLatency: true };
                const hwSupport = await VideoDecoder.isConfigSupported(hwConfig).catch(() => ({ supported: false }));
                if (this.closed) return false;
                if (hwSupport?.supported) {
                    this.decoderConfig = hwConfig;
                } else {
                    const fallbackConfig: DecoderConfig = { ...config, optimizeForLatency: true };
                    const fallbackSupport = await VideoDecoder.isConfigSupported(fallbackConfig).catch(() => ({ supported: false }));
                    if (this.closed) return false;
                    if (fallbackSupport?.supported) this.decoderConfig = fallbackConfig;
                }
                if (this.decoderConfig) this.ensureDecoder();
            }
        }
        if (!this.decoder) this.ensureCanvasSink();
        return true;
    }

    private ensureCanvasSink(): CanvasSink {
        if (!this.sink) {
            if (!this.canvasSinkCtor || !this.track) throw new Error('CanvasSink unavailable');
            this.sink = new this.canvasSinkCtor(this.track, {
                width: this.targetWidth, height: this.targetHeight,
                fit: 'contain', poolSize: 1, decoderOptions: { optimizeForLatency: true },
            });
        }
        return this.sink;
    }

    private ensureDecoder(): VideoDecoder | undefined {
        if (!this.decoderConfig || typeof VideoDecoder === 'undefined') return undefined;
        if (this.decoder && this.decoder.state !== 'closed') return this.decoder;
        const decoder = new VideoDecoder({
            output: (frame: VideoFrame) => {
                const waiter = this.decoderWaiter;
                if (waiter && !waiter.received) {
                    waiter.received = true;
                    waiter.resolve(frame);
                } else {
                    frame.close();
                }
            },
            error: (err: unknown) => {
                const waiter = this.decoderWaiter;
                if (waiter && !waiter.received) {
                    waiter.received = true;
                    waiter.reject(err);
                }
            },
        });
        decoder.configure(this.decoderConfig);
        this.decoder = decoder;
        return decoder;
    }

    /** One persistent decoder answers one chunk at a time; parallel reads queue here. */
    private decodeChunkDirect(chunk: EncodedVideoChunk): Promise<Blob | null> {
        const run = this.decodeLock.then(() => this.decodeChunkNow(chunk));
        this.decodeLock = run.then(() => {}, () => {});
        return run;
    }

    private async decodeChunkNow(chunk: EncodedVideoChunk): Promise<Blob | null> {
        if (this.closed) return null;
        const decoder = this.ensureDecoder();
        if (!decoder) return null;
        let frame: VideoFrame | null = null;
        try {
            frame = await new Promise<VideoFrame | null>((resolve, reject) => {
                this.decoderWaiter = { resolve, reject, received: false };
                decoder.decode(chunk);
                decoder.flush().then(() => {
                    if (this.decoderWaiter && !this.decoderWaiter.received) {
                        this.decoderWaiter.received = true;
                        resolve(null);
                    }
                }, err => {
                    if (this.decoderWaiter && !this.decoderWaiter.received) {
                        this.decoderWaiter.received = true;
                        reject(err);
                    }
                });
            });
            this.decoderWaiter = undefined;
            if (!frame || this.closed) return null;
            this.renderer ??= new WebGpuThumbnailRenderer();
            return await this.renderer.renderToBlob(frame, this.targetWidth, this.targetHeight, this.rotation, 0.72);
        } catch {
            this.decoderWaiter = undefined;
            try { this.decoder?.close(); } catch { /* ignore */ }
            this.decoder = undefined;
            return null;
        } finally {
            frame?.close();
        }
    }

    private async decodeKeyframeDirect(packet: EncodedPacket): Promise<Blob | null> {
        if (typeof packet.toEncodedVideoChunk !== 'function') return null;
        return this.decodeChunkDirect(packet.toEncodedVideoChunk());
    }

    private recordInterval(start: number, end: number) {
        if (end < start) return;
        const mergedEnd = Math.max(end, this.keyframeRanges.get(start) ?? start);
        this.keyframeRanges.delete(start);
        this.keyframeRanges.set(start, mergedEnd);
        if (this.keyframeRanges.size > MAX_KEYFRAME_RANGES) {
            this.keyframeRanges.delete(this.keyframeRanges.keys().next().value!);
        }
    }

    private updatePrefetch(start: number, nextKeyframeTimestamp: number | null, prevKeyframeTimestamp: number | null) {
        if (this.lastKeyframeStart !== null && this.lastKeyframeStart !== start) {
            const delta = start - this.lastKeyframeStart;
            const direction: -1 | 0 | 1 = delta > 0 ? 1 : delta < 0 ? -1 : 0;
            if (direction !== 0 && direction === this.lastDirection && Math.abs(delta) <= 30) {
                const candidate = direction > 0 ? nextKeyframeTimestamp : prevKeyframeTimestamp;
                this.prefetchTime = candidate !== null && !this.cached(candidate) ? candidate : null;
            } else {
                this.prefetchTime = null;
            }
            this.lastDirection = direction;
        }
        this.lastKeyframeStart = start;
    }

    private async extract(time: number, isPrefetch = false): Promise<string | null | undefined> {
        const cached = this.cached(time);
        if (cached) return cached;

        // Bare-metal Matroska/WebM path: read ONLY the single keyframe block
        // (~100-256 KB) using Cues instead of downloading multi-MB Clusters.
        if (!this.exact && this.mkvIndex && this.decoderConfig && typeof EncodedVideoChunk !== 'undefined') {
            const cueIndex = this.mkvIndex.findCueIndex(time);
            const cue = this.mkvIndex.cues[cueIndex];
            const nextCueTs = cueIndex + 1 < this.mkvIndex.cues.length ? this.mkvIndex.cues[cueIndex + 1].timestamp : null;
            const prevCueTs = cueIndex > 0 ? this.mkvIndex.cues[cueIndex - 1].timestamp : null;
            const reading = this.cueReads.get(cueIndex);
            if (reading) await reading;
            if (this.closed) return;
            const existing = this.cache.get(cue.timestamp);
            if (existing) {
                const intervalEnd = nextCueTs !== null ? Math.max(time, nextCueTs - 0.001) : Math.max(cue.timestamp, time);
                this.recordInterval(cue.timestamp, intervalEnd);
                if (!isPrefetch) this.updatePrefetch(cue.timestamp, nextCueTs, prevCueTs);
                return existing;
            }
        }
        // A parallel read may have found corrupt cues while this one waited.
        if (!this.exact && this.mkvIndex && this.decoderConfig && typeof EncodedVideoChunk !== 'undefined') {
            const cueIndex = this.mkvIndex.findCueIndex(time);
            const cue = this.mkvIndex.cues[cueIndex];
            const nextCueTs = cueIndex + 1 < this.mkvIndex.cues.length ? this.mkvIndex.cues[cueIndex + 1].timestamp : null;
            const prevCueTs = cueIndex > 0 ? this.mkvIndex.cues[cueIndex - 1].timestamp : null;
            const kf = await this.mkvIndex.readKeyframe(cueIndex).catch(() => null);
            if (this.closed) return;
            if (kf && kf.data.length > 0) {
                const chunk = new EncodedVideoChunk({
                    type: 'key',
                    timestamp: Math.max(0, Math.round(kf.timestamp * 1e6)),
                    data: kf.data,
                });
                const blob = await this.decodeChunkDirect(chunk);
                if (this.closed) return;
                if (blob) {
                    const src = URL.createObjectURL(blob);
                    this.cache.set(cue.timestamp, src, blob.size);
                    const intervalEnd = nextCueTs !== null ? Math.max(time, nextCueTs - 0.001) : Math.max(cue.timestamp, time);
                    this.recordInterval(cue.timestamp, intervalEnd);
                    if (!isPrefetch) this.updatePrefetch(cue.timestamp, nextCueTs, prevCueTs);
                    return src;
                }
            } else {
                // Corrupt or mismatched cue offsets: fall back to Mediabunny cleanly.
                this.mkvIndex = null;
            }
        }

        // Looking up metadata avoids reading a keyframe's payload just to find
        // out that we already decoded it for a nearby pointer position.
        const keyframe = this.exact ? undefined : await this.packets?.getKeyPacket(time, { metadataOnly: true });
        if (this.closed) return;
        const start = keyframe?.timestamp ?? time;
        let src = this.cache.get(start);
        let decodedAt = start;
        let loadedPacket: EncodedPacket | null | undefined;
        if (!src) {
            let blob: Blob | null = null;
            if (!this.exact && this.decoderConfig && this.packets) {
                loadedPacket = await this.packets.getKeyPacket(time);
                if (this.closed) return;
                if (loadedPacket) {
                    decodedAt = loadedPacket.timestamp;
                    blob = await this.decodeKeyframeDirect(loadedPacket);
                }
            }
            if (this.closed) return;
            if (!blob) {
                const sink = this.ensureCanvasSink();
                let frame = await sink.getCanvas(start);
                if (this.closed) return;
                if (!frame && start !== time) {
                    decodedAt = time;
                    frame = await sink.getCanvas(time);
                }
                if (this.closed) return;
                if (!frame) {
                    if (this.exact || isPrefetch) return null;
                    throw new Error('No frame at the requested time');
                }
                const { canvas } = frame;
                blob = 'convertToBlob' in canvas
                    ? await canvas.convertToBlob({ type: 'image/jpeg', quality: 0.72 })
                    : await new Promise<Blob | null>(resolve => canvas.toBlob(resolve, 'image/jpeg', 0.72));
                if (this.closed) return;
                if (!blob) throw new Error('Preview encoding unavailable');
            }
            src = URL.createObjectURL(blob);
            this.cache.set(decodedAt, src, blob.size);
        }
        if (keyframe && decodedAt === start) {
            let intervalEnd = Math.max(start, time);
            let nextKeyframeTimestamp: number | null = null;
            if (this.canScanNextKeyPacket && this.decoderConfig && this.packets && typeof this.packets.getNextKeyPacket === 'function') {
                const nextMeta = await this.packets.getNextKeyPacket(loadedPacket ?? keyframe, { metadataOnly: true }).catch(() => null);
                if (nextMeta && nextMeta.timestamp > start) {
                    nextKeyframeTimestamp = nextMeta.timestamp;
                    intervalEnd = Math.max(intervalEnd, nextMeta.timestamp - 0.001);
                }
            }
            this.recordInterval(start, intervalEnd);
            if (!isPrefetch && this.canScanNextKeyPacket && this.decoderConfig) {
                this.updatePrefetch(start, nextKeyframeTimestamp, start >= 1 ? Math.max(0, start - 0.5) : null);
            }
        }
        return src;
    }

    private async pump() {
        if (this.running || this.closed || this.wanted === null) return;
        this.running = true;
        this.timer = setTimeout(() => this.fail(), 6_000);
        try {
            const ok = await this.initialize();
            while (ok && !this.closed) {
                if (this.wanted !== null) {
                    const time: number = this.wanted;
                    clearTimeout(this.timer);
                    this.timer = setTimeout(() => this.fail(), 6_000);
                    const src = await this.extract(time, false);
                    const selected = this.wanted;
                    if (this.closed || src === undefined || selected === null) break;
                    const latest = this.cached(selected);
                    if (latest) this.offer(selected, latest, true);
                    else if (src) this.offer(time, src, selected === time);
                    else this.ready(time, src);
                    if (selected !== time) continue;
                }
                // Run at most one speculative prefetch when idle after contiguous motion.
                const nextPrefetch = this.prefetchTime;
                this.prefetchTime = null;
                if (nextPrefetch !== null && !this.closed && !this.cached(nextPrefetch)) {
                    clearTimeout(this.timer);
                    this.timer = setTimeout(() => { this.prefetchTime = null; }, 4_000);
                    try { await this.extract(nextPrefetch, true); } catch { /* ignore prefetch errors */ }
                    if (this.wanted !== null && !this.cached(this.wanted)) continue;
                }
                break;
            }
        } catch { if (!this.closed) this.fail(); }
        finally { clearTimeout(this.timer); this.timer = undefined; this.running = false; }
    }

    private fail() { if (!this.closed) { this.dispose(); this.unavailable(); } }
    dispose() {
        this.closed = true; this.cancel(); this.abort.abort();
        clearTimeout(this.timer); this.timer = undefined;
        try { this.decoder?.close(); } catch { /* ignore */ }
        this.decoder = undefined;
        this.reader?.clear();
        this.input?.dispose(); this.cache.clear(); this.keyframeRanges.clear();
    }
}
