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

async function fixedNames() {
    const { genericChapterTitle, placeholderChapters, chapterInput } = load('lib/media/generated-chapters.ts');
    for (const label of ['', '  ', 'Chapter 1', 'CHAPTER 02', 'Chapter03', 'Ch. 4', 'Scene #5', '06', '#7',
        'Chapitre 1', 'Kapitel 12', 'Capítulo 3', 'CAPÍTULO 3', '1. Bölüm', '2. jelenet', 'Глава 4', '第 1 章', '第十二章', 'チャプター 2', '챕터 3', '1장', 'الفصل ٣', 'अध्याय २', 'Chapter １', 'Chapter 3 of 12', 'Scene IV', '00:07:41.250'])
        assert.ok(genericChapterTitle(label), label);
    for (const label of ['Intro', 'Recap', 'Credits', 'After Credits', 'Chapter 1: The Visit', 'The First Chapter', '1984',
        'Chapter House', 'Chill', 'Scene It', 'Chapitre 2 : La fête', 'Room 101', '11:14', 'Chapter 2: The Visit'])
        assert.ok(!genericChapterTitle(label), label);
    for (const [name, titles, expected] of [
        ['a rip with a recap and credits', ['Recap', 'Scene 1', 'Scene 2', 'Scene 3', 'Scene 4', 'Scene 5', 'Scene 6', 'Scene 7', 'Credits'], '011111110'],
        ['words no list knows', ['Generique', 'Didanedi 2', 'Didanedi 3', 'Didanedi 4'], '0111'],
        ['number first', ['1-р бүлэг', '2-р бүлэг', '3-р бүлэг'], '111'],
        ['one repeated text', ['Kapituj', 'Kapituj', 'Kapituj'], '111'],
        ["the film's own title", ['Loki S01E02 - 01', 'Loki S01E02 - 02', 'Loki S01E02 - 03'], '111'],
        ['days', ['Day 1', 'Day 2', 'Day 3'], '000'],
        ['rounds', ['1. Runde', '2. Runde', '3. Runde'], '000'],
        ['numbers past the menu', ['Apollo 11', 'Apollo 12', 'Apollo 13'], '000'],
        ['years', ['1984', '1985', '1986'], '000'],
        ['a few songs in a long menu', ['Solo 1', 'Solo 2', 'Solo 3', 'Encore', 'Duet', 'Finale', 'Bows'], '0000000'],
        ['numbered names', ['1. The Party', '2. The Visit', '3. The Lake'], '000'],
    ]) assert.equal(placeholderChapters(titles).map(Number).join(''), expected, name);

    const nameRanges = [{ start: 124.5, end: 168 }, { start: 191, end: 309 }, { start: 490, end: 700 }];
    const fixed = { ...input, nameRanges, cues: [[140, 'At the Lake'], [168, 'Private'], [260, 'Another scene'], [500, 'Birthday cake']] };
    for (const ranges of [[], [...nameRanges].reverse(), [{ start: 9, end: 8 }], [{ start: 100, end: 1201 }],
        [{ start: 0, end: 10 }, { start: 9, end: 11 }]]) {
        assert.equal(chapterInput.safeParse({ ...fixed, nameRanges: ranges }).success, false);
    }
    let passes = 0;
    const { generateChapters } = load('lib/server/generate-chapters.ts', {
        '@/lib/navigator-structured-output': { generateNavigatorObject: async ({ prompt, schema }) => {
            const { groups } = JSON.parse(prompt);
            assert.doesNotMatch(prompt, /Another scene|Private/);
            assert.deepEqual(groups.map(([c]) => c.time), ++passes === 1 ? [124.5, 490] : [490]);
            return { output: schema.parse({ scenes: [
                { cue: 1, title: 'At the Lake' }, { cue: 2, title: 'The Lake' },
                { cue: 3, title: passes === 1 ? 'Birthday Betrayal' : 'Birthday Cake' },
            ] }) };
        } },
    });
    const named = await generateChapters({}, fixed, new AbortController().signal);
    assert.deepEqual(JSON.parse(JSON.stringify(named.chapters)), [
        story(124.5, 168, 'At the Lake'), story(490, 700, 'Birthday Cake'),
    ]);
    const silent = await generateChapters({}, { ...fixed, nameRanges: [nameRanges[1]] }, new AbortController().signal);
    assert.equal(silent.chapters.length, 0);
    assert.equal(passes, 2, 'Silent openings need no model call');
    const { cachedChapters } = load('lib/media/chapter-cache.ts', {}, { navigator: {} });
    await assert.rejects(cachedChapters('mismatch', 1200, async () => ({ chapters: [story(124.5, 169, 'At the Lake')] }), nameRanges));
    await assert.rejects(cachedChapters('partial-full', 1200, async () => named));
}

async function mixedMenu(native) {
    const { hooks } = require('./test-support/react-hooks.cjs');
    const host = hooks();
    const settings = { playbackPreferences: { aiChapters: true }, aiProvider: 'gemini' };
    const markers = [{ time: 0, title: 'Recap' }, { time: 60, title: 'Chapter 02' }, { time: 120, title: 'The Bus Stop' },
        { time: 240.25, end: 350.5, title: 'Chapter 4' }, { time: 490, title: 'Chapter 5: The Journey' },
        { time: 1100, title: 'Credits' }, { time: 1180, title: 'After Credits' }];
    const node = new EventTarget();
    if (native) node.controller = { chapters: markers };
    const ref = { current: node };
    const storage = new Map(), requests = [];
    let fail = false;
    const { usePlayerChapters } = load('components/use-player-chapters.ts', {
        react: host.react, '@/contexts/settings-context': { useSettings: () => settings },
        '@/lib/media/chapters': { ...load('lib/media/chapters.ts'), readEmbeddedChapters: async () => markers },
    }, {
        window: native ? { navigatorDesktop: { capabilities: { chapters: true } } } : {},
        navigator: {}, localStorage: { getItem: k => storage.get(k), setItem: (k,v) => storage.set(k,v) },
        fetch: async (_, options) => {
            requests.push(JSON.parse(options.body).chapterRequest);
            const ranges = requests.at(-1).nameRanges;
            return { ok: !fail, json: async () => ({ chapters: ranges.map(({ start, end }) =>
                story(start, end, start === 240.25 ? 'The Picnic' : 'Opening ' + start)) }) };
        },
    });
    const context = { ready: true, transcriptReady: true, scope: 'account:session', segments: input.segments,
        media: { id: 'movie', type: 'movie', name: 'Film' }, subtitles: { snapshot: async () => ({ delay: 0,
            cues: [10, 61, 125, 242, 302, 345, 490, 1190].map(timestamp => ({ timestamp, text: 'The Picnic' })) }) } };
    const render = () => {
        const chapters = host.render(() => usePlayerChapters(ref, 'source', 1200, context));
        host.flush();
        return chapters;
    };
    const tick = () => new Promise(setImmediate);
    render();
    await tick();
    const pending = render();
    assert.equal(pending[3].text, 'Chapter 4');
    await tick();
    const named = render();
    assert.equal(requests.length, 1);
    assert.deepEqual(requests[0].nameRanges, [{ start: 240.25, end: 350.5 }]);
    assert.deepEqual(requests[0].cues.map(c => c[0]), [242]);
    assert.deepEqual(Array.from(named, c => c.text), ['Recap', 'Intro', 'The Bus Stop', 'The Picnic', 'Chapter 5: The Journey', 'Credits', 'After Credits']);
    assert.deepEqual(Array.from(named, c => [c.startTime, c.endTime]), Array.from(pending, c => [c.startTime, c.endTime]));
    assert.doesNotMatch(JSON.stringify([...storage]), /Journey|Bus Stop/);
    settings.playbackPreferences.aiChapters = false;
    const original = render();
    assert.equal(original[1].text, 'Chapter 02');
    assert.equal(original[3].text, 'Chapter 4');
    settings.playbackPreferences.aiChapters = true;
    fail = true;
    markers[3] = { time: 241, end: 350.5 };
    node.dispatchEvent(new Event('chapterschange'));
    assert.equal(render()[3].text, 'Chapter 4', 'Never reuse the old name for a different cut');
    await tick();
    assert.equal(render()[3].text, 'Chapter 4', 'Provider failure leaves original navigation available');
    assert.equal(requests.length, 2);
    markers[3] = { time: 240.25, end: 350.5 };
    node.dispatchEvent(new Event('chapterschange'));
    render();
    await tick();
    assert.equal(render()[3].text, 'The Picnic');
    assert.equal(requests.length, 2, 'Reopening the same chapter layout reuses saved names');
    markers[3] = { time: 240.25, end: 350.5, title: 'Handwritten' };
    node.dispatchEvent(new Event('chapterschange'));
    assert.equal(render()[3].text, 'Handwritten');
    await tick();
    assert.equal(requests.length, 2, 'Local skip labels and authored titles require no model call');
    fail = false;
    markers.splice(0, markers.length, ...Array.from({ length: 65 }, (_, i) => ({ time: i * 15 })));
    context.segments = [];
    context.subtitles = { snapshot: async () => ({ delay: 0, cues: markers.map(({ time }) => ({ timestamp: time, text: 'Opening' })) }) };
    node.dispatchEvent(new Event('chapterschange'));
    render();
    await tick();
    assert.equal(render()[64].text, 'Opening 960');
    assert.deepEqual(requests.slice(2).map(r => [r.nameRanges.length, r.cues.length]), [[64, 64], [1, 1]]);
    host.unmount();
}

Promise.all([fixedNames(), mixedMenu(true), mixedMenu(false)])
    .then(() => console.log('PASS: sparse chapter naming, mixed menus, fixed boundaries, limited excerpts, opt-out and cut-specific caching'))
    .catch(error => { console.error(error); process.exitCode = 1; });
