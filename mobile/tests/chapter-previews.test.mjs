import assert from 'node:assert/strict';
import { test } from 'node:test';
import { chapterSampleTimes, chapterSpans, createChapterPreviews } from '../lib/chapter-previews.ts';

const flush = async () => {
  for (let index = 0; index < 20; index += 1) await new Promise(resolve => setImmediate(resolve));
};

const chapters = chapterSpans([{ time: 0 }, { time: 100 }, { time: 300 }], 600);

test('chapter timestamps match web', () => {
  assert.deepEqual(chapters, [
    { startTime: 0, endTime: 100 },
    { startTime: 100, endTime: 300 },
    { startTime: 300, endTime: 600 },
  ]);
  assert.deepEqual(chapterSampleTimes({ startTime: 100, endTime: 300 }), [102, 104, 107, 100]);
  // A short chapter keeps every try inside it.
  assert.deepEqual(chapterSampleTimes({ startTime: 10, endTime: 12 }), [11, 11.5, 11.8, 10]);
});

test('rows on screen load first and black frames move to the next timestamp', async () => {
  const asked = [];
  let shown = new Map();
  const previews = createChapterPreviews({
    duration: 600,
    extract: async time => { asked.push(time); return { time }; },
    // The first frame of the second chapter is black.
    dark: async image => image.time === 102,
    onImages: images => { shown = images; },
  });
  previews.update({ chapters, open: true, warm: false });
  previews.show([100]);
  await flush();
  assert.deepEqual(asked, [102, 104]);
  assert.deepEqual([...shown.keys()], [100]);
  assert.equal(shown.get(100).time, 104);
  previews.dispose();
});

test('after the first frame, every chapter loads in the background one at a time', async () => {
  const asked = [];
  let running = 0;
  let most = 0;
  let shown = new Map();
  const previews = createChapterPreviews({
    duration: 600,
    extract: async time => {
      running += 1;
      most = Math.max(most, running);
      asked.push(time);
      await new Promise(resolve => setImmediate(resolve));
      running -= 1;
      return { time };
    },
    onImages: images => { shown = images; },
  });
  previews.update({ chapters, open: false, warm: false });
  await flush();
  assert.deepEqual(asked, []);
  previews.update({ chapters, open: false, warm: true });
  await flush();
  assert.deepEqual(asked, [2, 102, 302]);
  assert.equal(most, 1);
  assert.deepEqual([...shown.keys()], [0, 100, 300]);
  previews.dispose();
});

test('a chapter with only black frames keeps its placeholder', async () => {
  const asked = [];
  let shown = new Map();
  const previews = createChapterPreviews({
    duration: 600,
    extract: async time => { asked.push(time); return { time }; },
    dark: async () => true,
    onImages: images => { shown = images; },
  });
  previews.update({ chapters: [chapters[1]], open: false, warm: true });
  await flush();
  assert.deepEqual(asked, [102, 104, 107, 100]);
  assert.equal(shown.size, 0);
  previews.dispose();
});

test('the native reader moves past a keyframe from the chapter before', async () => {
  const asked = [];
  let shown = new Map();
  const keyframes = [0, 96, 108, 120, 296, 310];
  const native = {
    async frame(seconds) {
      asked.push(seconds);
      const index = keyframes.findLastIndex(start => start <= seconds);
      const start = keyframes[index];
      return { image: { start }, start, end: keyframes[index + 1] ?? 600 };
    },
    async nearest() { return null; },
    release() {},
    playback() {},
    async count() { return 1; },
    close() {},
  };
  const previews = createChapterPreviews({
    duration: 600,
    source: { uri: 'https://example.com/title.mkv' },
    extract: async () => { throw new Error('The native reader answers.'); },
    openNative: async () => native,
    onImages: images => { shown = images; },
  });
  previews.update({ chapters: [chapters[1]], open: false, warm: true });
  await flush();
  // 102 falls in the keyframe at 96, before the chapter. The next one is at 108.
  assert.deepEqual(asked, [102, 108]);
  assert.equal(shown.get(100).start, 108);
  previews.dispose();
});

test('without the native reader, the player extractor answers', async () => {
  const asked = [];
  let shown = new Map();
  const previews = createChapterPreviews({
    duration: 600,
    source: { uri: 'https://example.com/title.mkv' },
    extract: async time => { asked.push(time); return { time }; },
    openNative: async () => null,
    onImages: images => { shown = images; },
  });
  previews.update({ chapters: [chapters[2]], open: false, warm: true });
  await flush();
  assert.deepEqual(asked, [302]);
  assert.equal(shown.get(300).time, 302);
  previews.dispose();
});

test('a native reader that never decodes hands over to the extractor', async () => {
  const asked = [];
  let shown = new Map();
  let closed = false;
  const native = {
    async frame() { return null; },
    async nearest() { return null; },
    release() {},
    playback() {},
    async count() { return 0; },
    close() { closed = true; },
  };
  const previews = createChapterPreviews({
    duration: 600,
    source: { uri: 'https://example.com/title.mkv' },
    extract: async time => { asked.push(time); return { time }; },
    openNative: async () => native,
    onImages: images => { shown = images; },
  });
  previews.update({ chapters: [chapters[1]], open: false, warm: true });
  await flush();
  assert.equal(closed, true);
  assert.deepEqual(asked, [102]);
  assert.equal(shown.get(100).time, 102);
  previews.dispose();
});

test('nothing runs after dispose', async () => {
  const asked = [];
  const previews = createChapterPreviews({
    duration: 600,
    extract: async time => { asked.push(time); return { time }; },
    onImages: () => assert.fail('No images after dispose.'),
  });
  previews.dispose();
  previews.update({ chapters, open: true, warm: true });
  previews.show([0]);
  await flush();
  assert.deepEqual(asked, []);
});
