const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');
const { listsOnHome } = load('lib/home-catalogs.ts');

assert.equal(listsOnHome({}), true);
assert.equal(listsOnHome({ extra: [] }), true);
assert.equal(listsOnHome({ extra: [{ name: 'skip' }, { name: 'genre', isRequired: false }] }), true);
assert.equal(listsOnHome({ extra: [{ name: 'search', isRequired: true }, { name: 'skip' }] }), false, 'required search');
assert.equal(listsOnHome({ extra: [{ name: 'genre', isRequired: true }] }), false, 'required genre');
console.log('PASS: home skips catalogs that need extra input');
