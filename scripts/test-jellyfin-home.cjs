// Jellyfin-only mode: Home, Search and Libraries read the person's own server.
const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');

const plain = value => JSON.parse(JSON.stringify(value));
const artwork = load('lib/artwork.ts');
const pure = load('lib/jellyfin-library.ts', { '@/lib/artwork': artwork });
const page = load('lib/library-page.ts', {}, { URLSearchParams });

// Library kinds and chips follow the Swift app's LibraryBrowse.swift.
assert.equal(pure.libraryKind('movies'), 'movies');
assert.equal(pure.libraryKind(' TVShows '), 'tvshows');
for (const value of [undefined, '', 'mixed', 'folders', 'unknown']) assert.equal(pure.libraryKind(value), 'mixed', String(value));
for (const value of ['music', 'books', 'boxsets', 'livetv', 'playlists', 'homevideos']) assert.equal(pure.libraryKind(value), null, value);
const views = [
    { Id: 'm1', Name: 'Movies', CollectionType: 'movies' },
    { Id: 'music', Name: 'Music', CollectionType: 'music' },
    { Id: 's1', Name: 'TV Shows', CollectionType: 'tvshows' },
    { Id: 'm2', Name: '4K Movies', CollectionType: 'movies' },
    { Id: 'm2', Name: 'Duplicate', CollectionType: 'movies' },
    { Id: 'x', Name: '  ', CollectionType: 'movies' },
    { Id: 'b', Name: 'Collections', CollectionType: 'boxsets' },
];
assert.deepEqual(plain(pure.libraryChips(views)).map(chip => chip.id), ['all-movies', 'm1', 's1', 'm2'],
    'Two movie libraries add the merged Movies chip. One show library does not.');
assert.equal(pure.libraryItemTypes({ kind: 'mixed' }), 'Movie,Series');

// Cards use IMDb IDs first, then TMDB. Items Navigator can't open are left out.
const titles = new Map([['series-1', ['tmdb:1399', 'tt0944947']]]);
const cards = plain(pure.jellyfinMediaItems([
    { Id: 'a', Type: 'Movie', Name: 'Heat', ProductionYear: 1995, CommunityRating: 8.27, ProviderIds: { Tmdb: '949', Imdb: 'tt0113277' } },
    { Id: 'b', Type: 'Series', Name: 'Only TMDB', ProviderIds: { Tmdb: '42' } },
    { Id: 'c', Type: 'Movie', Name: 'Home video' },
    { Id: 'd', Type: 'Movie', Name: 'Missing file', LocationType: 'Virtual', ProviderIds: { Imdb: 'tt1' } },
    { Id: 'e', Type: 'Episode', Name: 'Winter Is Coming', SeriesId: 'series-1', SeriesName: 'Game of Thrones', ParentIndexNumber: 1, IndexNumber: 1 },
    { Id: 'f', Type: 'Episode', Name: 'Second new episode', SeriesId: 'series-1', SeriesName: 'Game of Thrones', ParentIndexNumber: 1, IndexNumber: 2 },
    { Id: 'g', Type: 'Episode', Name: 'Unknown show', SeriesId: 'nowhere', SeriesName: 'Nowhere' },
    { Id: 'h', Type: 'MusicAlbum', Name: 'Album', ProviderIds: { Imdb: 'tt2' } },
], titles));
assert.deepEqual(cards.map(card => `${card.type}:${card.id}`), ['movie:tt0113277', 'series:tmdb:42', 'series:tt0944947']);
assert.equal(cards[0].poster, 'https://images.metahub.space/poster/small/tt0113277/img');
assert.equal(cards[0].communityRating, 8.3);
assert.equal(cards[0].year, 1995);
assert.equal(cards[1].poster, undefined, 'A TMDB-only title has no Cinemeta art');
assert.equal(cards[2].name, 'Game of Thrones', 'An episode becomes its show');
assert.equal(cards[2].seasonNumber, 1);
assert.equal(pure.nextUpLabel({ seasonNumber: 2, episodeNumber: 5 }), 'S2 · E5');
assert.equal(pure.nextUpLabel({ seasonNumber: 0, episodeNumber: 3 }), 'Special 3');
assert.equal(pure.nextUpLabel({}), undefined);

// The library grid sorts Jellyfin titles by their community rating.
const rated = page.selectLibraryPage([
    { id: 'tt1', type: 'movie', name: 'Low', communityRating: 5 },
    { id: 'tt2', type: 'movie', name: 'High', communityRating: 9 },
], { ...page.INITIAL_LIBRARY_QUERY, sort: 'rating', order: 'desc' });
assert.equal(rated.items[0].id, 'tt2');

(async () => {
    // The server module, with a fake Jellyfin server.
    class JellyfinError extends Error { constructor(message, status) { super(message); this.status = status; } }
    const calls = [];
    let legacy = false, account = null, latestEmpty = false;
    const server = async (_session, path, request = {}) => {
        calls.push({ path, query: request.query ?? {} });
        if (legacy && !path.startsWith('/Users/') && path !== '/Items' && path !== '/Shows/NextUp') throw new JellyfinError('missing', 404);
        if (path === '/UserViews' || path.endsWith('/Views')) return { Items: views };
        if (path.endsWith('/Items/Latest')) return latestEmpty ? [] : [
            { Id: 'e', Type: 'Episode', Name: 'New', SeriesId: 'series-1', SeriesName: 'Game of Thrones', ParentIndexNumber: 8, IndexNumber: 1 },
            { Id: 'a', Type: 'Movie', Name: 'Heat', ProviderIds: { Imdb: 'tt0113277' } },
        ];
        if (path === '/Shows/NextUp') return { Items: [
            { Id: 'e', Type: 'Episode', Name: 'Next', SeriesId: 'series-1', SeriesName: 'Game of Thrones', ParentIndexNumber: 2, IndexNumber: 3 },
            { Id: 'n', Type: 'Episode', Name: 'Pilot', SeriesId: 'unindexed', SeriesName: 'Brooklyn Nine-Nine', ParentIndexNumber: 1, IndexNumber: 1 },
        ] };
        if (path === '/Items') {
            if (request.query.ids) return { Items: [{ Id: 'unindexed', Type: 'Series', Name: 'Brooklyn Nine-Nine', ProviderIds: { Imdb: 'tt2467372' } }] };
            if (request.query.sortBy?.startsWith('DateCreated')) return { Items: [{ Id: 'a', Type: 'Movie', Name: 'Heat', ProviderIds: { Imdb: 'tt0113277' } }] };
            if (request.query.searchTerm) return { Items: [{ Id: 'a', Type: 'Movie', Name: 'Heat', ProviderIds: { Imdb: 'tt0113277' } }] };
            return { Items: Array.from({ length: 60 }, (_, index) => ({ Id: `m${index}`, Type: 'Movie', Name: `Movie ${String(index).padStart(2, '0')}`, Overview: 'Long text', ProviderIds: { Imdb: `tt${1000 + index}` } })) };
        }
        throw new Error(`Unexpected ${path}`);
    };
    const session = { server: 'http://nas:8096', userId: 'u1', serverName: 'Home', token: 'secret' };
    const library = load('lib/server/jellyfin/library.ts', {
        '@/lib/server/auth': { getAuthData: async () => { if (!account) throw new Error('Not authenticated'); return account; } },
        '@/lib/server/media-artwork': { resolveArtworkList: async items => items.map(item => item.poster ? item : { ...item, poster: 'https://image.tmdb.org/t/p/w500/p.jpg' }) },
        '@/lib/library-page': page,
        '@/lib/jellyfin-library': pure,
        './api': { jellyfin: server, JellyfinError },
        './streams': { jellyfinTitleIds: async () => titles },
    }, { AbortSignal, Map, Set, Date, JSON, Promise, Error });

    // Only a Jellyfin-only account gets the library mode. Stremio and Nuvio accounts are unchanged.
    account = { primary: 'stremio', jellyfin: session };
    assert.equal(await library.jellyfinOnlySession(), null);
    account = { primary: 'nuvio', jellyfin: null };
    assert.equal(await library.jellyfinOnlySession(), null);
    account = null;
    assert.equal(await library.jellyfinOnlySession(), null, 'Guests keep the public Home');
    account = { primary: 'jellyfin', jellyfin: session };
    assert.equal(await library.jellyfinOnlySession(), session);

    assert.deepEqual(plain(await library.loadJellyfinLibraries(session)).map(chip => chip.id), ['all-movies', 'm1', 's1', 'm2']);
    legacy = true;
    assert.equal((await library.loadJellyfinLibraries(session)).length, 4, 'Servers before 10.9 use /Users/{id}/Views');
    assert.equal((await library.loadJellyfinRecentlyAdded(session)).length, 2, 'Servers before 10.9 use /Users/{id}/Items/Latest');
    legacy = false;

    const recent = plain(await library.loadJellyfinRecentlyAdded(session));
    assert.deepEqual(recent.map(card => card.id), ['tt0944947', 'tt0113277'], 'A show with new episodes is new');
    latestEmpty = true;
    assert.deepEqual(plain(await library.loadJellyfinRecentlyAdded(session)).map(card => card.id), ['tt0113277'],
        'An empty Latest answer, as AIOMetadata gives, falls back to the date added');
    latestEmpty = false;
    const nextUp = plain(await library.loadJellyfinNextUp(session));
    assert.deepEqual(nextUp.map(card => card.id), ['tt0944947', 'tt2467372'], 'A show outside the library index is looked up');
    assert.equal(nextUp[0].episodeNumber, 3);

    calls.length = 0;
    const row = await library.loadJellyfinLibraryRow(session, { id: 'm1', name: 'Movies', kind: 'movies' });
    assert.equal(row.length, 60);
    assert.equal(calls[0].query.parentId, 'm1');
    assert.equal(calls[0].query.includeItemTypes, 'Movie');

    calls.length = 0;
    const first = await library.loadJellyfinLibraryPage(session, 'm1', page.INITIAL_LIBRARY_QUERY);
    const second = await library.loadJellyfinLibraryPage(session, 'm1', { ...page.INITIAL_LIBRARY_QUERY, page: 2 });
    assert.equal(first.library.name, 'Movies');
    assert.equal(first.totalLibraryCount, 60);
    assert.equal(first.items.length, 48);
    assert.equal(second.items.length, 12);
    assert.equal(first.items[0].description, undefined, 'Pages carry only card metadata');
    assert.match(first.items[0].logo, /^https:\/\/images\.metahub\.space\/logo\//, 'Cards keep the logo for the landscape view');
    assert.equal(calls.filter(call => call.path === '/Items').length, 1, 'Paging reuses one library read');
    const merged = calls.length;
    await library.loadJellyfinLibraryPage(session, 'all-movies', page.INITIAL_LIBRARY_QUERY);
    assert.equal(calls.slice(merged).find(call => call.path === '/Items').query.parentId, undefined, 'The Movies chip lists every movie');
    await assert.rejects(library.loadJellyfinLibraryPage(session, 'music', page.INITIAL_LIBRARY_QUERY), library.JellyfinLibraryNotFound);

    const search = plain(await library.jellyfinOnlySearchPage(session, 'heat', undefined, 1));
    assert.deepEqual(search.results.map(card => card.id), ['tt0113277']);
    assert.equal(search.provider, 'Cinemeta', 'People stay hidden');
    assert.equal((await library.jellyfinOnlySearchPage(session, 'heat', 'person', 1)).results.length, 0);
    assert.equal((await library.jellyfinOnlySearchPage(session, 'heat', undefined, 2)).results.length, 0);
    assert.equal((await library.searchJellyfinLibrary(session, '   ', undefined)).length, 0);

    console.log('Jellyfin-only Home, Search and Libraries tests passed');
})().catch(error => { console.error(error); process.exit(1); });
