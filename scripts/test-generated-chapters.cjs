const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');
const { chapterOutput, normalizeChapters, validTimeline } = load('lib/media/generated-chapters.ts');
const story = (start, end, title) => ({ start, end, title, kind: 'content' });
const input = {
    duration: 1200, title: 'A Day Away', show: 'A Series', season: 2, episode: 5,
    cues: [10, 40, 190, 240, 310, 490.5, 780, 1050, 1190].map(t => [t, 'Line']),
    segments: [{ start: 60, end: 120, kind: 'intro' }, { start: 1100, end: 1180, kind: 'credits' }],
};
const menu = { chapters: [
    story(0, 60, 'The Bus Stop'), { start: 60, end: 120, kind: 'intro', title: 'Theme' },
    story(120, 489, 'In the Park'), story(489, 1100, 'The Picnic'),
    { start: 1100, end: 1180, kind: 'credits', title: 'Roll' }, story(1180, 1200, 'At Home'),
] };
const result = normalizeChapters(menu, input);
assert.ok(validTimeline(result.chapters, 1200));
assert.deepEqual(Array.from(result.chapters, c => [c.start, c.title]), [
    [0, 'The Bus Stop'], [60, 'Intro'], [120, 'In the Park'], [490.5, 'The Picnic'],
    [1100, 'Credits'], [1180, 'At Home'],
]);
const simple = { chapters: [story(0, 489, 'Sunday Morning'), story(489, 1200, 'The Picnic')] };
const omitted = normalizeChapters({ chapters: menu.chapters.slice(1) }, input);
assert.equal(omitted.chapters[0].title, 'Cold Open');
const padded = normalizeChapters(simple, { ...input, segments: [
    { kind: 'intro', start: 1.4, end: 31 }, { kind: 'credits', start: 1150, end: 1195 },
] });
assert.equal(padded.chapters[0].title, 'Intro');
assert.equal(padded.chapters.at(-1).title, 'Credits');
assert.equal(normalizeChapters({ chapters: [story(0, 489, 'The Betrayal'), simple.chapters[1]] }, { ...input, segments: [] }).chapters[0].title, 'Chapter 1');
assert.equal(normalizeChapters(simple, input).chapters[1].title, 'Intro');
assert.equal(normalizeChapters(simple, { ...input, segments: [] }).chapters.length, 2);
assert.equal(normalizeChapters(simple, { ...input, segments: [], cues: [...input.cues, [1195, '[End credits]']] }).chapters.at(-1).title, 'Credits');
assert.throws(() => normalizeChapters({ chapters: [...simple.chapters].reverse() }, input));
assert.throws(() => normalizeChapters({ chapters: [simple.chapters[0], story(490, 1201, 'Late')] }, input));
assert.throws(() => chapterOutput.parse({ chapters: [story(0, 100, ''), story(-1, 300, 'Overlap')] }));
assert.equal(validTimeline([story(0, 100, 'One'), story(101, 1200, 'Two')], 1200), false);

async function run() {
    const { sceneChoices } = load('lib/server/chapter-scenes.ts');
    const continuous = Array.from({ length: 1500 }, (_, i) => [i * 5, 'Still talking.', i * 5 + 4.9]);
    const film = sceneChoices({ cues: continuous, duration: 7500, segments: [] });
    assert.ok(film.length >= 20 && film.length <= 40);
    const episode = sceneChoices({ cues: continuous.slice(0, 270), duration: 1350, episode: 1, segments: [] });
    assert.ok(episode.length >= 5 && episode.length <= 10);
    const breaks = continuous.slice(0, 90);
    breaks[43] = [215, 'End of the lesson.', 215.1];
    assert.equal(sceneChoices({ cues: breaks, duration: 450, segments: [] })[1][0].time, 220,
        'Prefer an actual pause over the exact midpoint');
    let passes = 0;
    const { generateChapters } = load('lib/server/generate-chapters.ts', {
        '@/lib/navigator-structured-output': { generateNavigatorObject: async options => {
            const data = JSON.parse(options.prompt);
            assert.equal(data.show, input.show);
            assert.equal(data.episode, 5);
            assert.equal(data.season, 2);
            assert.equal(data.duration, 1200);
            assert.deepEqual(data.segments, input.segments);
            passes++;
            if (passes === 1) {
                assert.equal(data.groups[0][0].time, 0);
                assert.equal(data.groups[1][0].time, 120);
                assert.ok(data.groups.length >= 5);
                assert.ok(data.groups.every(g => g.every(c => c.time === 0 || [120, 1180].includes(c.time)
                    || input.cues.some(([t]) => t === c.time))));
            } else {
                assert.deepEqual(data.groups.map(g => g[0].time), [0, 120, 310]);
            }
            const scenes = data.groups.map(([{ cue }], i) => ({
                cue, title: passes === 1 && i < 3 ? ['Line at the Hospital', 'Line', 'The Line of Betrayal'][i] : 'Line Number ' + cue,
            }));
            return { output: options.schema.parse({ scenes }) };
        } },
    });
    const generated = await generateChapters({}, input, new AbortController().signal);
    assert.equal(passes, 2);
    assert.equal(generated.chapters[0].title, 'Line Number 1');
    assert.equal(generated.chapters[1].title, 'Intro');
    assert.equal(generated.chapters.at(-2).title, 'Credits');
    const sparse = load('lib/server/generate-chapters.ts', {
        '@/lib/navigator-structured-output': { generateNavigatorObject: async ({ prompt }) => ({
            output: { scenes: JSON.parse(prompt).groups.map(([{ cue, time }]) => ({
                cue, title: time === 1350 ? 'Oh My God' : 'Talking Point ' + cue,
            })) },
        }) },
    });
    const longEpisode = await sparse.generateChapters({}, {
        cues: continuous.slice(0, 630), duration: 3150, segments: [], episode: 1, title: 'Pilot',
    }, new AbortController().signal);
    assert.equal(longEpisode.chapters.find(c => c.start === 1350).title, 'Scene 4');
    const storage = new Map();
    const cache = () => load('lib/media/chapter-cache.ts', {}, {
        navigator: {}, localStorage: { getItem: k => storage.get(k), setItem: (k, v) => storage.set(k, v) },
    }).cachedChapters;
    const lookup = cache();
    let calls = 0;
    const generate = async () => { calls++; return result; };
    await Promise.all([lookup('episode1', 1200, generate), lookup('episode1', 1200, generate)]);
    assert.equal((await cache()('episode1', 1200, generate))[1].text, 'Intro');
    assert.equal(calls, 1);
    assert.ok(![...storage.values()][0].includes('Line'));
    await assert.rejects(lookup('episode2', 1200, async () => ({})));
    await lookup('episode2', 1200, generate);
    assert.equal(calls, 2);
    console.log('PASS: structured menus, prompt context, exact skip ranges, snapping, validation, cache and retries');
}
run().catch(error => { console.error(error); process.exitCode = 1; });

async function playback(native) {
    const { hooks } = require('./test-support/react-hooks.cjs');
    const host = hooks();
    const settings = { playbackPreferences: { aiChapters: true }, aiProvider: 'gemini', geminiModel: 'fixture', groqApiKey: 'unselected' };
    const node = new EventTarget();
    if (native) node.controller = { chapters: [{ time: 0, title: 'Original' }] };
    const requests = [], storage = new Map();
    const { usePlayerChapters } = load('components/use-player-chapters.ts', {
        react: host.react, '@/contexts/settings-context': { useSettings: () => settings },
        '@/lib/media/chapters': { ...load('lib/media/chapters.ts'), readEmbeddedChapters: async () => [] },
    }, {
        window: native ? { navigatorDesktop: { capabilities: { chapters: true } } } : {},
        navigator: {}, localStorage: { getItem: k => storage.get(k), setItem: (k,v) => storage.set(k,v) },
        fetch: async (url, options) => {
            requests.push(JSON.parse(options.body));
            return { ok: true, json: async () => result };
        },
    });
    const ref = { current: node };
    const context = { ready: true, transcriptReady: true, scope: 'account:session', media: {
        id: 'show:2:5', type: 'series', seriesId: 'show', name: input.title, showName: input.show,
        mediaSourceId: 'show:2:5', streamUrl: 'private-link',
    }, subtitles: { snapshot: async () => ({ delay: 1, cues: input.cues.map(([timestamp, text]) => ({ timestamp, text })) }) } };
    function render() {
        const chapters = host.render(() => usePlayerChapters(ref, 'source', 1200, context));
        host.flush();
        return chapters;
    }
    render();
    await new Promise(setImmediate);
    render();
    assert.equal(requests.length, 0);
    context.segments = input.segments;
    render();
    await new Promise(resolve => setTimeout(resolve, 20));
    assert.equal(render()[0].text, native ? 'Original' : 'The Bus Stop');
    assert.equal(requests.length, native ? 0 : 1);
    if (!native) {
        assert.equal(requests[0].chapterRequest.cues[0][0], 11);
        assert.equal(requests[0].chapterRequest.episode, 5);
        assert.doesNotMatch(JSON.stringify(requests), /private-link|unselected/);
        settings.playbackPreferences.aiChapters = false;
        assert.equal(render().length, 0, 'Opt-out hides generated chapters immediately');
        settings.playbackPreferences.aiChapters = true;
        node.controller = undefined;
        context.media = { ...context.media, mediaSourceId: 'show:2:6' };
        assert.equal(render().length, 0);
        context.segments = undefined;
        context.transcriptReady = false;
        context.media = { ...context.media, mediaSourceId: 'show:2:5' };
        render();
        await new Promise(setImmediate);
        assert.equal(render()[0].text, 'The Bus Stop', 'Cached menu remains available before skip or subtitle discovery');
        assert.equal(requests.length, 1);
    }
    host.unmount();
}
Promise.all([playback(true), playback(false)]).then(() => console.log('PASS: native precedence, browser fallback, episode isolation and minimal payload'))
    .catch(error => { console.error(error); process.exitCode = 1; });
