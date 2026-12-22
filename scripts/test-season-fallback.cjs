const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');

const native = [{ id: 'tmdb:1:2:1', season: 2, episode: 1 }];
const cinemeta = [{ id: 'tmdb:1:2:1', season: 2, episode: 1, title: 'From Cinemeta' }];
function route({ tmdb, fallback }) {
    const calls = [];
    const { GET } = load('app/api/series/episodes/route.ts', {
        '@/lib/tmdb-discovery': { getTMDBEpisodes: async () => { calls.push('tmdb'); if (!tmdb) throw new Error('TMDB is down'); return tmdb; } },
        '@/lib/server/metadata-provider': { getMetadataProvider: async () => 'auto', getPreferAddonMetadata: async () => false },
        '@/app/actions/tv-shows': { fetchEpisodes: async () => { calls.push('fallback'); return fallback; } },
    }, { Request, Response, URL, Number });
    return { calls, get: () => GET(new Request('http://localhost/api/series/episodes?id=tmdb:1&season=2')) };
}

(async () => {
    const healthy = route({ tmdb: native, fallback: cinemeta });
    const ok = await healthy.get();
    assert.deepEqual(await ok.json(), native);
    assert.deepEqual(healthy.calls, ['tmdb']);
    assert.match(ok.headers.get('cache-control'), /max-age=300/);

    const down = route({ fallback: cinemeta });
    const saved = await down.get();
    assert.equal(saved.status, 200, 'one failed TMDB answer does not empty the season');
    assert.deepEqual(await saved.json(), cinemeta);
    assert.equal(saved.headers.get('cache-control'), 'no-store', 'the next visit asks TMDB again');

    const failed = await route({ fallback: [] }).get();
    assert.equal(failed.status, 502, 'the page shows its error only when nothing has the season');
    console.log('season fallback ok');
})().catch(error => { console.error(error); process.exit(1); });
