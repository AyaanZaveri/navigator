const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');
const tick = () => new Promise(resolve => setImmediate(resolve));
const deferred = () => { let resolve, reject; const promise = new Promise((yes, no) => { resolve = yes; reject = no; }); return { promise, resolve, reject }; };
const { createTitlePlaybackWarmup, titleWarmupKey, TITLE_WARMUP_TTL } = load('lib/media/title-playback-warmup.ts');

(async () => {
    let now = 0;
    const prepares = [], warms = [];
    const owner = createTitlePlaybackWarmup({
        now: () => now,
        prepare(media, signal) { const work = deferred(); prepares.push({ media, signal, ...work }); return work.promise; },
        warm(media, signal) {
            const preload = { claimed: false, disposed: false, claim() { this.claimed = true; media.nativePreload = { url: 'http://127.0.0.1/preload', source: media.streamUrl, expires: 1 }; }, dispose() { this.disposed = true; } };
            warms.push({ media, signal, preload }); return Promise.resolve(preload);
        },
    });
    const movie = { id: 'tt1', type: 'movie', name: 'Movie', resumePositionTicks: 600 };

    owner.warm(movie); owner.warm({ ...movie });
    assert.equal(prepares.length, 1, 'Dwell and hover share one preparation per title');
    assert.equal(owner.take(movie), undefined, 'Play does not wait for an unfinished preparation');
    prepares[0].resolve({ ...movie, streamUrl: 'https://cdn.test/movie.mkv', streamRequest: { promise: Promise.resolve([]) } });
    await tick(); await tick();
    assert.equal(warms.length, 1, 'The chosen stream is warmed after it is picked');
    assert.equal(warms[0].media.streamUrl, 'https://cdn.test/movie.mkv');

    const started = owner.take({ ...movie, resumePositionTicks: 0 });
    assert.equal(started.streamUrl, 'https://cdn.test/movie.mkv', 'Play starts the prepared stream');
    assert.equal(started.resumePositionTicks, 0, 'Play from start keeps its own position');
    assert.equal(started.streamRequest, undefined, 'The speculative stream request is not handed to playback');
    assert.equal(started.nativePreload?.source, 'https://cdn.test/movie.mkv', 'The claim adopts the warmed bytes before the copy');
    assert.equal(warms[0].preload.claimed, true);
    assert.equal(warms[0].preload.disposed, false, 'Claimed bytes stay for playback');
    assert.equal(prepares[0].signal.aborted, true, 'Unfinished warm work stops once Play takes the media');
    assert.equal(owner.take(movie), undefined, 'Prepared media is used once');

    owner.warm(movie);
    prepares[1].resolve({ ...movie, streamUrl: 'https://cdn.test/again.mkv' });
    await tick(); await tick();
    owner.warm({ id: 'tt2', type: 'movie', name: 'Other' });
    assert.equal(prepares[1].signal.aborted, true, 'Another title cancels the previous warmup');
    assert.equal(warms[1].preload.disposed, true, 'Unclaimed bytes are released');

    prepares[2].resolve({ id: 'tt2', type: 'movie', streamUrl: 'https://cdn.test/other.mkv' });
    await tick(); await tick();
    now += TITLE_WARMUP_TTL + 1;
    assert.equal(owner.take({ id: 'tt2', type: 'movie' }), undefined, 'An expired stream is resolved again');

    owner.warm({ id: 'tt3', type: 'movie' });
    prepares[3].reject(new Error('No streams'));
    await tick(); await tick();
    assert.equal(owner.take({ id: 'tt3', type: 'movie' }), undefined, 'A failed preparation leaves Play to resolve normally');
    owner.cancel();
    assert.equal(prepares[3].signal.aborted, true, 'Leaving the page cancels the warmup');

    owner.warm({ id: 'tt4', type: 'movie' });
    owner.cancel({ id: 'tt5', type: 'movie' });
    assert.equal(prepares[4].signal.aborted, false, 'Leaving another title keeps this warmup');
    owner.cancel({ id: 'tt4', type: 'movie' });
    assert.equal(prepares[4].signal.aborted, true, 'Leaving this title stops its warmup');
    assert.notEqual(titleWarmupKey({ id: 'tt4', type: 'movie', streamUrl: 'https://a.test/1.mkv' }),
        titleWarmupKey({ id: 'tt4', type: 'movie', streamUrl: 'https://a.test/2.mkv' }), 'Two stream rows of one title warm separately');

    assert.equal(titleWarmupKey({ id: 'tt9', seriesId: 's1', type: 'series', mediaSourceId: 's1:1:2', resumePositionTicks: 5 }),
        titleWarmupKey({ id: 'tt9', seriesId: 's1', type: 'series', mediaSourceId: 's1:1:2' }), 'The resume position does not change the stream');
    console.log('PASS: title pages prepare the Play stream once, hand it to Play with its warmed bytes, and release it otherwise');
})().catch(error => { console.error(error); process.exit(1); });
