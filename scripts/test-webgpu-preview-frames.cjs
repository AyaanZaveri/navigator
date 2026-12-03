const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');

const compile = path => ts.transpileModule(fs.readFileSync(path, 'utf8'), {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS },
}).outputText;

const framesMod = { exports: {} };
vm.runInNewContext(compile('lib/media/preview-frames.ts'), framesMod);

const rendererMod = { exports: {} };
vm.runInNewContext(compile('lib/media/webgpu-thumbnail-renderer.ts'), rendererMod, { filename: 'webgpu-thumbnail-renderer.ts' });

const mkvMod = { exports: {} };
vm.runInNewContext(compile('lib/media/mkv-keyframe-index.ts'), mkvMod, { filename: 'mkv-keyframe-index.ts' });

// 1. Test BoundedRangeReader directly: bounded ranges, LRU cache, tail alignment, identity encoding, non-206 rejection.
(async () => {
  const requests = [];
  const fileBytes = new Uint8Array(1024 * 1024); // 1 MB synthetic file
  for (let i = 0; i < fileBytes.length; i++) fileBytes[i] = i & 0xff;
  let forceEncoding = null;
  let forceStatus = 206;
  let cancelledBody = false;

  const mockFetch = async (_url, init) => {
    const range = init.headers.Range;
    requests.push(range);
    const match = /^bytes=(\d+)-(\d+)$/.exec(range);
    assert.ok(match, `BoundedRangeReader must always send bounded bytes=start-end, got: ${range}`);
    const start = Number(match[1]);
    const end = Math.min(fileBytes.length - 1, Number(match[2]));
    const headers = new Headers({
      'Content-Range': `bytes ${start}-${end}/${fileBytes.length}`,
      'Content-Length': String(end - start + 1),
    });
    if (forceEncoding) headers.set('Content-Encoding', forceEncoding);
    if (forceStatus !== 206) {
      return { ok: true, status: forceStatus, headers, body: { cancel: async () => { cancelledBody = true; } } };
    }
    const slice = fileBytes.slice(start, end + 1);
    return {
      ok: true, status: 206, headers, redirected: false, url: 'https://cdn.test/video.mkv',
      body: { cancel: async () => { cancelledBody = true; } },
      arrayBuffer: async () => slice.buffer.slice(slice.byteOffset, slice.byteOffset + slice.byteLength),
    };
  };

  let decoderCreations = 0;
  let decoderFlushes = 0;
  let renderCalls = 0;

  class FakeEncodedVideoChunk {
    constructor(init) { Object.assign(this, init); }
  }
  class FakeVideoDecoder {
    static async isConfigSupported() { return { supported: true }; }
    constructor(init) {
      decoderCreations++;
      this._init = init;
      this.state = 'unconfigured';
    }
    configure() { this.state = 'configured'; }
    decode(chunk) { this._pending = chunk; }
    async flush() {
      decoderFlushes++;
      if (this._pending) {
        const tsUs = this._pending.timestamp;
        this._pending = null;
        this._init.output({
          timestamp: tsUs,
          colorSpace: { transfer: 'pq' },
          close() {},
        });
      }
    }
    close() { this.state = 'closed'; }
  }

  class FakeWebGpuThumbnailRenderer {
    async warm() {}
    async renderToBlob(frame) {
      renderCalls++;
      assert.equal(frame.colorSpace.transfer, 'pq');
      return new Blob([new Uint8Array(1024)], { type: 'image/jpeg' });
    }
  }

  let blobSeq = 0;
  const revoked = [];
  const rangeCtx = {
    exports: {},
    Headers, AbortController, AbortSignal, DOMException, Blob,
    setTimeout, clearTimeout,
    URL: { createObjectURL: () => `blob:fast-${++blobSeq}`, revokeObjectURL: src => revoked.push(src) },
    fetch: mockFetch,
    VideoDecoder: FakeVideoDecoder,
    EncodedVideoChunk: FakeEncodedVideoChunk,
    require: name => {
      if (name === './preview-frames') return framesMod.exports;
      if (name === './webgpu-thumbnail-renderer') return { WebGpuThumbnailRenderer: FakeWebGpuThumbnailRenderer };
      if (name === './mkv-keyframe-index') return mkvMod.exports;
      if (name === './webgpu-source') return { resolveWebGpuSource: async url => url };
      if (name === 'mediabunny') {
        return {
          MP4: {}, MATROSKA: {}, WEBM: {}, QTFF: {},
          CustomSource: class { constructor(opts) { this.opts = opts; } },
          UrlSource: class { constructor() { throw new Error('Must prefer CustomSource over open-ended UrlSource'); } },
          Input: class {
            async getFormat() { return { name: 'MP4' }; }
            async getPrimaryVideoTrack() {
              return {
                canDecode: async () => true,
                getDisplayWidth: async () => 1920,
                getDisplayHeight: async () => 1080,
                getDecoderConfig: async () => ({ codec: 'hvc1.2.4.L120.90' }),
                rotation: 0,
              };
            }
            dispose() {}
          },
          EncodedPacketSink: class {
            async getKeyPacket(time) {
              const start = Math.floor(time / 10) * 10;
              return {
                timestamp: start,
                data: new Uint8Array(128),
                toEncodedVideoChunk: () => new FakeEncodedVideoChunk({ type: 'key', timestamp: start * 1e6, data: new Uint8Array(128) }),
              };
            }
            async getNextKeyPacket(pkt) { return { timestamp: pkt.timestamp + 10 }; }
          },
          CanvasSink: class { constructor() { throw new Error('Must use persistent VideoDecoder instead of CanvasSink for keyframe scrubs'); } },
        };
      }
      throw new Error(`Unexpected require: ${name}`);
    },
  };
  vm.runInNewContext(compile('lib/media/range-preview-frames.ts'), rangeCtx, { filename: 'range-preview-frames.ts' });

  const { BoundedRangeReader, RangePreviewFrames } = rangeCtx.exports;
  const abort = new AbortController();
  const reader = new BoundedRangeReader('https://cdn.test/video.mkv', abort.signal, mockFetch);

  assert.equal(await reader.getSize(), fileBytes.length);
  assert.deepEqual(requests, ['bytes=0-131071'], 'Initial size probe fetches bounded 128 KB head');

  // Reading inside cached head hits memory synchronously with zero extra HTTP requests.
  const headSlice = reader.read(100, 260);
  assert.ok(ArrayBuffer.isView(headSlice), 'Cached head slice returns synchronously');
  assert.equal(headSlice.length, 160);
  assert.equal(headSlice[0], 100);
  assert.equal(requests.length, 1);

  // Reading near EOF aligns to a bounded 256 KB tail read.
  const tailSlice = await reader.read(fileBytes.length - 4096, fileBytes.length);
  assert.equal(tailSlice.length, 4096);
  assert.equal(requests.at(-1), `bytes=${fileBytes.length - 262144}-${fileBytes.length - 1}`);

  // Identity Content-Encoding is accepted; gzip is rejected.
  forceEncoding = 'Identity';
  const midSlice = await reader.read(300_000, 300_512);
  assert.equal(midSlice.length, 512);
  forceEncoding = 'gzip';
  await assert.rejects(reader.read(600_000, 600_512), /Unsupported preview Content-Encoding/);
  forceEncoding = null;

  // Non-206 full-body response cancels body and throws.
  forceStatus = 200;
  cancelledBody = false;
  await assert.rejects(reader.read(650_000, 650_512), /requires HTTP ranges/);
  assert.equal(cancelledBody, true);
  forceStatus = 206;

  // 2. Test MkvKeyframeIndex against a minimal real EBML/Matroska binary.
  const vint = value => {
    if (value < 0x7f) return [0x80 | value];
    return [0x40 | ((value >> 8) & 0x3f), value & 0xff];
  };
  const elem = (idBytes, payload) => [...idBytes, ...vint(payload.length), ...payload];
  const info = elem([0x15, 0x49, 0xa9, 0x66], elem([0x2a, 0xd7, 0xb1], [0x0f, 0x42, 0x40])); // TimestampScale = 1_000_000
  const trackEntry = elem([0xae], [...elem([0xd7], [1]), ...elem([0x83], [1])]); // Video track #1
  const tracks = elem([0x16, 0x54, 0xae, 0x6b], trackEntry);
  // SimpleBlock: track=1 (0x81), relTs=0 (0x00, 0x00), flags=0x80 (keyframe), payload=[0xde, 0xad, 0xbe, 0xef]
  const simpleBlock = elem([0xa3], [0x81, 0x00, 0x00, 0x80, 0xde, 0xad, 0xbe, 0xef]);
  const cluster0 = elem([0x1f, 0x43, 0xb6, 0x75], [...elem([0xe7], [0]), ...simpleBlock]);
  const cluster1 = elem([0x1f, 0x43, 0xb6, 0x75], [...elem([0xe7], [0x27, 0x10]), ...simpleBlock]); // 10,000 ms = 10s
  // Build SeekHead + Info + Tracks + Cluster0 + Cluster1 + Cues with exact Segment-relative offsets.
  const makeSeekHead = cuesRelPos => {
    const posBytes = [(cuesRelPos >> 8) & 0xff, cuesRelPos & 0xff];
    const seek = elem([0x4d, 0xbb], [...elem([0x53, 0xab], [0x1c, 0x53, 0xbb, 0x6b]), ...elem([0x53, 0xac], posBytes)]);
    return elem([0x11, 0x4d, 0x9b, 0x74], seek);
  };
  const dummySeekHead = makeSeekHead(0x100);
  const cluster0Rel = dummySeekHead.length + info.length + tracks.length;
  const cluster1Rel = cluster0Rel + cluster0.length;
  const cuesRel = cluster1Rel + cluster1.length;
  const seekHead = makeSeekHead(cuesRel);
  assert.equal(seekHead.length, dummySeekHead.length);
  const cuePoint = (timeMs, clusterRel) => {
    const tBytes = timeMs === 0 ? [0] : [(timeMs >> 8) & 0xff, timeMs & 0xff];
    const pBytes = clusterRel < 256 ? [clusterRel] : [(clusterRel >> 8) & 0xff, clusterRel & 0xff];
    return elem([0xbb], [...elem([0xb3], tBytes), ...elem([0xb7], [...elem([0xf7], [1]), ...elem([0xf1], pBytes)])]);
  };
  const cues = elem([0x1c, 0x53, 0xbb, 0x6b], [...cuePoint(0, cluster0Rel), ...cuePoint(10_000, cluster1Rel)]);
  const ebml = elem([0x1a, 0x45, 0xdf, 0xa3], elem([0x42, 0x82], [0x6d, 0x61, 0x74, 0x72, 0x6f, 0x73, 0x6b, 0x61]));
  const segBody = [...seekHead, ...info, ...tracks, ...cluster0, ...cluster1, ...cues];
  const mkvBytes = new Uint8Array([...ebml, ...elem([0x18, 0x53, 0x80, 0x67], segBody)]);

  const memReader = {
    getSize: async () => mkvBytes.length,
    read: async (s, e) => mkvBytes.subarray(s, e),
  };
  const index = await mkvMod.exports.MkvKeyframeIndex.open(memReader);
  assert.ok(index, 'MkvKeyframeIndex opens valid EBML/Matroska stream');
  assert.equal(index.cues.length, 2);
  assert.equal(index.findCueIndex(14.2), 1);
  const kf0 = await index.readKeyframe(0);
  assert.equal(kf0.timestamp, 0);
  assert.equal(kf0.nextCueTimestamp, 10);
  assert.deepEqual([...kf0.data], [0xde, 0xad, 0xbe, 0xef]);
  const kf1 = await index.readKeyframe(1);
  assert.equal(kf1.timestamp, 10);
  assert.equal(kf1.nextCueTimestamp, null);
  assert.deepEqual([...kf1.data], [0xde, 0xad, 0xbe, 0xef]);

  // 3. Test RangePreviewFrames persistent VideoDecoder reuse & zero CanvasSink creation.
  const delivered = [];
  const provider = new RangePreviewFrames('https://cdn.test/hdr.mp4', (at, src) => delivered.push({ at, src }), () => {
    throw new Error('Unexpected unavailable fallback');
  });
  await provider.prepare();
  for (const target of [20, 40, 60, 24]) {
    provider.want(target);
    for (let i = 0; i < 20; i++) await Promise.resolve();
  }
  assert.equal(decoderCreations, 1, 'Persistent VideoDecoder is created once and reused across all hovers');
  assert.ok(decoderFlushes >= 3 && renderCalls >= 3, 'Hardware decoder + WebGPU renderer decoded multiple keyframes');
  assert.equal(provider.cached(24), delivered.find(d => d.at === 20).src, 'Intra-GOP hover at 24s reuses 20s cached thumbnail');
  provider.dispose();
  assert.equal(revoked.length, blobSeq, 'Dispose revokes all cached blob URLs');

  console.log('PASS: BoundedRangeReader keep-alive ranges, MkvKeyframeIndex single-keyframe extraction, and persistent VideoDecoder + WebGPU renderer reuse');
})().catch(err => { console.error(err); process.exitCode = 1; });
