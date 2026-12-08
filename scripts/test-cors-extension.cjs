const assert = require('node:assert/strict');
const { load } = require('./test-support/react-hooks.cjs');
const { corsExtensionStore } = load('lib/media/cors-extension.ts');

const agents = {
  chrome: 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/156.0.0.0 Safari/537.36',
  edge: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/156.0.0.0 Safari/537.36 Edg/156.0.0.0',
  firefox: 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10.15; rv:150.0) Gecko/20100101 Firefox/150.0',
  safari: 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15',
  iphoneChrome: 'Mozilla/5.0 (iPhone; CPU iPhone OS 26_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) CriOS/156.0 Mobile/15E148 Safari/604.1',
  androidChrome: 'Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/156.0.0.0 Mobile Safari/537.36',
};

assert.equal(corsExtensionStore(agents.chrome).browser, 'Chrome');
assert.match(corsExtensionStore(agents.chrome).url, /chromewebstore\.google\.com\/detail\/lhobafahddgcelffkeicbaginigeejlf$/);
assert.equal(corsExtensionStore(agents.edge).browser, 'Edge', 'Send Edge to its own add-on store');
assert.match(corsExtensionStore(agents.edge).url, /^https:\/\/microsoftedge\.microsoft\.com\//);
assert.equal(corsExtensionStore(agents.firefox).browser, 'Firefox');
assert.match(corsExtensionStore(agents.firefox).url, /^https:\/\/addons\.mozilla\.org\//);
for (const name of ['safari', 'iphoneChrome', 'androidChrome']) {
  assert.equal(corsExtensionStore(agents[name]), undefined, `${name} can't install the extension`);
}
const fs = require('node:fs');
for (const name of ['chrome', 'edge', 'firefox']) {
  const { icon } = corsExtensionStore(agents[name]);
  assert.ok(fs.existsSync(`public${icon}`), `${name} store icon exists`);
}
console.log('CORS extension store tests passed');
