const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');
const context = { exports: {}, require: () => ({}), URL };
vm.runInNewContext(ts.transpileModule(fs.readFileSync('lib/media/external-players.ts', 'utf8'), {
    compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS },
}).outputText, context);
const { availableExternalPlayers, browserPlatform, externalPlayerLink, shareableStreamUrl } = context.exports;
const ids = players => Array.from(players, player => player.id);

const nav = (userAgent, platform, maxTouchPoints = 0) => ({ userAgent, platform, maxTouchPoints });
assert.equal(browserPlatform(nav('Mozilla/5.0 (Macintosh; Intel Mac OS X 15_0)', 'MacIntel')), 'macos');
assert.equal(browserPlatform(nav('Mozilla/5.0 (Macintosh; Intel Mac OS X 15_0)', 'MacIntel', 5)), 'ios', 'iPadOS reports a Mac platform with touch points');
assert.equal(browserPlatform(nav('Mozilla/5.0 (Windows NT 10.0; Win64; x64)', 'Win32')), 'windows');
assert.equal(browserPlatform(nav('Mozilla/5.0 (Linux; Android 15)', 'Linux armv8l')), 'android');
assert.equal(browserPlatform({ ...nav('', ''), userAgentData: { platform: 'Windows' } }), 'windows');
assert.equal(browserPlatform(nav('Mozilla/5.0 (X11; Linux x86_64)', 'Linux x86_64')), 'other');

assert.deepEqual(ids(availableExternalPlayers(undefined, 'macos')), ['iina', 'infuse', 'mpv']);
assert.deepEqual(ids(availableExternalPlayers(undefined, 'other')), []);
assert.deepEqual(ids(availableExternalPlayers({ capabilities: { externalPlayers: ['vlc', 'unknown', 'mpc-hc'] } }, 'macos')), ['vlc', 'mpc-hc'],
    'The desktop app list wins, and unknown players are ignored');
assert.deepEqual(ids(availableExternalPlayers({ capabilities: {} }, 'macos')), [], 'Older desktop builds cannot open other players');
assert.deepEqual(Array.from(availableExternalPlayers({ capabilities: { externalPlayers: ['vlc', 'mpc-hc'] } }, 'windows'), player => player.logo), ['/logo/players/vlc.webp', '/logo/players/mpc-hc.webp'], 'Windows players show their own marks');
assert.deepEqual(ids(availableExternalPlayers({ capabilities: { externalPlayers: ['potplayer', 'vlc'] } }, 'windows')), ['vlc'], 'PotPlayer is no longer offered');
assert.deepEqual(ids(availableExternalPlayers(undefined, 'windows')), [], 'Windows browsers have no scheme players');

const base = 'https://navigator.test/watch';
assert.equal(shareableStreamUrl('/api/stream/1.mkv', base), 'https://navigator.test/api/stream/1.mkv');
assert.equal(shareableStreamUrl('blob:https://navigator.test/1', base), null);
assert.equal(shareableStreamUrl('', base), null);

const stream = 'https://cdn.example/Movie (2024).mkv?api_key=a&b=c';
const parsed = new URL(stream).href;
assert.equal(externalPlayerLink('iina', parsed, 'macos'), `iina://weblink?url=${encodeURIComponent(parsed)}`);
assert.equal(externalPlayerLink('infuse', parsed, 'macos'), `infuse://x-callback-url/play?url=${encodeURIComponent(parsed)}`);
assert.equal(externalPlayerLink('vlc', parsed, 'ios'), `vlc-x-callback://x-callback-url/stream?url=${encodeURIComponent(parsed)}`);
assert.equal(externalPlayerLink('vlc', parsed, 'android'),
    'intent://cdn.example/Movie%20(2024).mkv?api_key=a&b=c#Intent;scheme=https;action=android.intent.action.VIEW;type=video/*;package=org.videolan.vlc;end');
assert.equal(externalPlayerLink('mpv', parsed, 'macos'), `mpv://${parsed}`, 'mpv.app strips the mpv:// prefix and plays the rest');
assert.equal(externalPlayerLink('mpv', parsed, 'windows'), null, 'Windows mpv registers no link');
console.log('external player tests passed');
