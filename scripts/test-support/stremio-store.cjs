const { load } = require('./react-hooks.cjs');

/** The real sync store over one Stremio account, using the test's `fetch`.
 * Fixtures that mock api.strem.io exercise the same backend as production. */
function stremioStore({ fetch, authKey = 'fixture', user = { _id: 'fixture-user', email: 'fixture@example.invalid' } } = {}) {
    const globals = { fetch: (...args) => fetch(...args), AbortSignal, console: { error() {} } };
    const types = load('lib/server/sync/types.ts', {}, globals);
    const merge = load('lib/server/sync/merge.ts', { './types': types }, globals);
    const fanout = load('lib/server/sync/fanout.ts', { './types': types }, globals);
    const api = load('lib/server/sync/stremio/api.ts', { '../types': types }, globals);
    const backend = load('lib/server/sync/stremio/backend.ts', { '../types': types, './api': api }, globals).stremioBackend(authKey);
    const session = { user, issuedAt: 1, scopeKey: `scope-${authKey}`, primary: 'stremio', stremio: { authKey, user, issuedAt: 1 }, nuvio: null, backends: [backend] };
    const getAuthData = async () => session;
    const store = load('lib/server/sync/store.ts', {
        '@/lib/server/auth': { getAuthData }, './fanout': fanout, './merge': merge, './types': types,
    }, globals);
    return { store, types, merge, fanout, getAuthData, session };
}

module.exports = { stremioStore };
