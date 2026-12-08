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

(async () => {
  const flush = () => new Promise(resolve => setImmediate(resolve));
  const tick = () => new Promise(resolve => setTimeout(resolve, 5));
  const focus = new EventTarget();
  const { watchCrossOriginRead } = load('lib/media/cors-extension.ts', {}, { setTimeout, clearTimeout, AbortController, globalThis: { fetch() {}, window: undefined } });
  {
    // Blocked reads keep checking; the first readable one reports once and stops.
    let allowed = false, requests = [], readable = 0;
    const stop = watchCrossOriginRead('https://cdn.example/file.mkv', () => readable++, {
      intervalMs: 1, maxChecks: 50, focusTarget: focus,
      fetch: async (url, init) => {
        requests.push({ url, range: init.headers.Range, cache: init.cache });
        if (!allowed) throw new TypeError('Failed to fetch');
        return { ok: false, status: 206, body: { cancel: async () => {} } };
      },
    });
    await tick(); await tick();
    assert.ok(requests.length >= 1);
    assert.equal(readable, 0);
    assert.deepEqual({ ...requests[0], url: requests[0].url }, { url: 'https://cdn.example/file.mkv', range: 'bytes=0-0', cache: 'no-store' });
    allowed = true;
    await tick(); await flush();
    assert.equal(readable, 1);
    const count = requests.length;
    focus.dispatchEvent(new Event('focus'));
    await tick();
    assert.equal(requests.length, count, 'Stop checking after the extension turns on');
    stop();
  }
  {
    // Returning to the window checks at once.
    let requests = 0;
    const stop = watchCrossOriginRead('https://cdn.example/file.mkv', () => {}, {
      intervalMs: 60_000, focusTarget: focus, fetch: async () => { requests++; throw new TypeError('Failed to fetch'); },
    });
    focus.dispatchEvent(new Event('focus'));
    await flush();
    assert.equal(requests, 1);
    stop();
    focus.dispatchEvent(new Event('focus'));
    await flush();
    assert.equal(requests, 1, 'Stop removes the focus check');
  }
  {
    // Checks are capped.
    let requests = 0;
    watchCrossOriginRead('https://cdn.example/file.mkv', () => {}, {
      intervalMs: 1, maxChecks: 3, focusTarget: focus, fetch: async () => { requests++; throw new TypeError('Failed to fetch'); },
    });
    for (let i = 0; i < 10; i++) await tick();
    assert.equal(requests, 3);
  }
  console.log('CORS extension watch tests passed');
})().catch(error => { console.error(error); process.exit(1); });
