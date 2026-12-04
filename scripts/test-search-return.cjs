const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');

const fresh = () => load('lib/search-return.ts');

{
    const store = fresh();
    store.rememberSearchReturn({ from: '/', query: 'severance', suggestions: [{ id: 'tt1' }] });
    assert.equal(store.takeSearchReturn('/series/tt1', false), null, 'Opening the title keeps the search');
    assert.equal(store.takeSearchReturn('/', true)?.query, 'severance', 'Back to the original page restores the search');
    assert.deepEqual(store.takeSearchReturn('/', true), null, 'A search is restored only once');
}
{
    const store = fresh();
    store.rememberSearchReturn({ from: '/', query: 'severance', suggestions: [] });
    assert.equal(store.takeSearchReturn('/', false), null, 'A new visit to the page, such as the logo link, does not reopen search');
    assert.equal(store.takeSearchReturn('/', true), null, 'A new visit discards the saved search');
}
{
    const store = fresh();
    store.rememberSearchReturn({ from: '/search?q=the+office', query: 'office us', suggestions: [] });
    assert.equal(store.takeSearchReturn('/search?q=other', true), null, 'Other pages do not restore the search');
    assert.equal(store.takeSearchReturn('/search?q=the+office', true)?.query, 'office us', 'The page URL, including its query string, must match');
}
{
    const store = fresh();
    store.rememberSearchReturn({ from: '/', query: '   ', suggestions: [] });
    assert.equal(store.takeSearchReturn('/', true), null, 'An empty query is not saved');
}
console.log('search return tests passed');
