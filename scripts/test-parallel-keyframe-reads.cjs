// Indexed Matroska previews: a jump starts at once, reads run in parallel,
// one decoder answers one chunk at a time, and older work never replaces a
// picture closer to the pointer.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');

const compile = path => ts.transpileModule(fs.readFileSync(path, 'utf8'), {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS },
}).outputText;
const framesMod = { exports: {} };
vm.runInNewContext(compile('lib/media/preview-frames.ts'), framesMod);

let decoding = 0;
let overlapped = false;
class FakeEncodedVideoChunk { constructor(init) { Object.assign(this, init); } }
class FakeVideoDecoder {
  static async isConfigSupported() { return { supported: true }; }
  constructor(init) { this.init = init; this.state = 'unconfigured'; }
  configure() { this.state = 'configured'; }
  decode(chunk) {
    if (++decoding > 1) overlapped = true;
    this.pending = chunk;
  }
  async flush() {
    await new Promise(resolve => setTimeout(resolve, 2));
    const chunk = this.pending;
    this.pending = null;
    decoding--;
    if (chunk) this.init.output({ timestamp: chunk.timestamp, colorSpace: {}, close() {} });
  }
  close() { this.state = 'closed'; }
}
let blobs = 0;
const context = {
  exports: {}, Headers, AbortController, AbortSignal, DOMException, Blob, setTimeout, clearTimeout,
  URL: { createObjectURL: () => `blob:${++blobs}`, revokeObjectURL() {} },
  fetch: async () => { throw new Error('No network in this test'); },
  VideoDecoder: FakeVideoDecoder,
  EncodedVideoChunk: FakeEncodedVideoChunk,
  require: name => {
    if (name === './preview-frames') return framesMod.exports;
    if (name === './webgpu-thumbnail-renderer') return { WebGpuThumbnailRenderer: class { async renderToBlob() { return new Blob([new Uint8Array(8)]); } } };
    if (name === './mkv-keyframe-index') return { MkvKeyframeIndex: class {} };
    if (name === './webgpu-source') return { resolveWebGpuSource: async url => url };
    if (name === 'mediabunny') return {};
    throw new Error(`Unexpected module ${name}`);
  },
};
vm.runInNewContext(compile('lib/media/range-preview-frames.ts'), context, { filename: 'range-preview-frames.ts' });
const { RangePreviewFrames } = context.exports;

// Ten-second keyframes. Each read resolves only when the test says so.
const cues = Array.from({ length: 40 }, (_, i) => ({ timestamp: i * 10 }));
const reads = new Map();
const index = {
  cues,
  findCueIndex: time => Math.max(0, Math.min(cues.length - 1, Math.floor((time + 0.001) / 10))),
  readKeyframe: cueIndex => new Promise(resolve => reads.set(cueIndex, () => resolve({
    timestamp: cues[cueIndex].timestamp, data: new Uint8Array(16), nextCueTimestamp: null,
  }))),
};
const settle = () => new Promise(resolve => setTimeout(resolve, 20));

(async () => {
  const shown = [];
  const provider = new RangePreviewFrames('https://cdn.test/video.mkv', (at, src) => shown.push({ at, src }), () => assert.fail('Must stay available'));
  Object.assign(provider, { mkvIndex: index, decoderConfig: { codec: 'avc1.640028' }, opening: Promise.resolve(true) });

  // A scrub in one area, then a jump: the jump reads at once, beside the old reads.
  provider.want(21);
  provider.want(35);
  provider.want(305);
  assert.deepEqual([...reads.keys()], [2, 3, 30], 'A far jump must start its read without waiting');

  // The jump target answers first and shows. The old area then completes
  // into the cache, but never replaces the closer picture.
  reads.get(30)();
  await settle();
  assert.deepEqual(shown.map(item => item.at), [305]);
  reads.get(2)();
  reads.get(3)();
  await settle();
  assert.deepEqual(shown.map(item => item.at), [305], 'Older reads must not flash the old area');
  assert.ok(provider.cached(25) && provider.cached(38), 'Superseded keyframes still fill the cache');
  assert.equal(overlapped, false, 'One persistent decoder answers one chunk at a time');

  // A cached return is immediate.
  provider.want(22);
  assert.equal(shown.at(-1).at, 22);

  // Three reads at most. The newest target waits for the first free slot;
  // targets the pointer passed in the meantime are never read.
  reads.clear();
  provider.want(105);
  provider.want(205);
  provider.want(255);
  provider.want(355);
  provider.want(365);
  assert.deepEqual([...reads.keys()], [10, 20, 25]);
  reads.get(10)();
  await settle();
  assert.deepEqual([...reads.keys()], [10, 20, 25, 36], 'The newest queued target takes the free slot');
  reads.get(36)();
  await settle();
  assert.equal(shown.at(-1).at, 365);

  // During motion, a completed keyframe closer to the pointer may show.
  reads.get(25)();
  await settle();
  assert.equal(shown.at(-1).at, 365, 'A farther keyframe never replaces the target');
  provider.dispose();
  console.log('PASS: parallel Matroska keyframe reads, immediate jumps, serialized decoding, and no stale pictures');
})().catch(error => { console.error(error); process.exitCode = 1; });
