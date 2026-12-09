import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { trackLanguage } from '../../lib/media/track-label.ts';
import {
  canonicalTrackLanguage,
  formatLanguageTrack,
  playerTrackFlag,
  sortLanguageTracks,
} from '../lib/player-track-language.ts';

const webFlags = new URL('../../public/flags/circle/', import.meta.url);
const localFlags = new URL('../assets/track-flags/', import.meta.url);

test('mobile flags contain the exact web circle artwork and license', () => {
  const { flags, languages } = JSON.parse(readFileSync(new URL('flags.json', localFlags), 'utf8'));
  const files = readdirSync(webFlags).filter(name => name.endsWith('.svg'));
  assert.equal(Object.keys(flags).length, files.length);
  for (const file of files) {
    assert.equal(flags[file.slice(0, -4).toUpperCase()], readFileSync(new URL(file, webFlags), 'utf8'), file);
  }
  for (const [language, { country }] of Object.entries(languages)) assert.ok(flags[country], language);
  assert.equal(languages.en.country, 'GB');
  assert.equal(readFileSync(new URL('LICENSE', localFlags), 'utf8'), readFileSync(new URL('LICENSE', webFlags), 'utf8'));
});

test('mobile flags match web representatives and use only explicit region metadata', () => {
  for (const code of ['en', 'eng', 'ENG', 'ara', 'en_US', 'fr-CA', 'pt-BR', 'pob', 'zh-Hant-TW', 'es-MX', 'ca', 'scc', 'tl', 'ta', 'ur']) {
    const web = trackLanguage(code);
    assert.ok(web.flag, code);
    const svg = readFileSync(new URL(`../../public${web.flag}`, import.meta.url), 'utf8');
    assert.equal(playerTrackFlag(code), svg, code);
  }
  for (const code of [undefined, '', 'unknown', 'und', 'und-US', 'mul', 'zxx', 'not a locale', 'qaa-US']) {
    assert.equal(playerTrackFlag(code), undefined, code);
  }
  assert.equal(canonicalTrackLanguage(' EN_us '), 'en-US');
  assert.equal(canonicalTrackLanguage('pob'), 'pt-BR');
});

test('three-letter codes map to two-letter languages when Intl keeps them, as Hermes does on iOS', () => {
  const original = Intl.getCanonicalLocales;
  Intl.getCanonicalLocales = locales => [String(locales).toLowerCase()];
  try {
    assert.equal(canonicalTrackLanguage('ENG'), 'en');
    assert.equal(canonicalTrackLanguage('spa'), 'es');
  } finally {
    Intl.getCanonicalLocales = original;
  }
});

test('track labels prioritize the language and preserve technical and accessibility details', () => {
  assert.deepEqual(formatLanguageTrack({ name: 'DTS-HD MA 5.1', language: 'eng' }, 0), {
    label: 'English', detail: 'DTS-HD MA 5.1', language: 'en',
  });
  assert.deepEqual(formatLanguageTrack({ label: 'English SDH', language: 'en' }, 0), {
    label: 'English', detail: 'SDH', language: 'en',
  });
  assert.deepEqual(formatLanguageTrack({ name: 'en', label: 'English', language: 'en', codec: 'aac' }, 0), {
    label: 'English', detail: 'AAC', language: 'en',
  });
  assert.deepEqual(formatLanguageTrack({ label: 'Commentary' }, 0), {
    label: 'Commentary', detail: undefined,
  });
});

test('engine-generated names do not repeat the language or codec', () => {
  assert.deepEqual(formatLanguageTrack({ name: 'ENG (eac3)', language: 'ENG', codec: 'eac3' }, 0), {
    label: 'English', detail: 'Dolby Digital Plus', language: 'en',
  });
  assert.deepEqual(formatLanguageTrack({ name: 'ENG (srt)', language: 'eng', codec: 'srt' }, 0), {
    label: 'English', detail: 'SRT', language: 'en',
  });
  assert.deepEqual(formatLanguageTrack({ name: 'SDH', language: 'eng', codec: 'srt' }, 0), {
    label: 'English', detail: 'SDH · SRT', language: 'en',
  });
  assert.deepEqual(formatLanguageTrack({ name: 'ARA (srt)', language: 'ara', codec: 'srt' }, 0), {
    label: 'Arabic', detail: 'SRT', language: 'ar',
  });
  assert.deepEqual(formatLanguageTrack({ name: 'Commentary (ac3)', language: 'eng', codec: 'ac3' }, 0), {
    label: 'English', detail: 'Commentary · Dolby Digital', language: 'en',
  });
  assert.deepEqual(formatLanguageTrack({ name: 'Track (pgs)', codec: 'hdmv_pgs_subtitle' }, 1), {
    label: 'Track (pgs)', detail: 'PGS',
  });
});

test('tracks sort like web: known languages, English first, then by name', () => {
  const sorted = sortLanguageTracks([
    { id: '0', label: 'Arabic', language: 'ar' },
    { id: '1', label: 'Commentary' },
    { id: '2', label: 'English', language: 'eng' },
    { id: '3', label: 'Danish', language: 'da' },
    { id: '4', label: 'English', language: 'en' },
  ]);
  assert.deepEqual(sorted.map(track => track.id), ['2', '4', '0', '3', '1']);
});

test('track drawer has borderless heading, accessible dismissals, decorative flags and 48-point rows', () => {
  const drawer = readFileSync(new URL('../components/playback/player-drawer.tsx', import.meta.url), 'utf8');
  assert.doesNotMatch(drawer, /closeIconWrap|borderBottomWidth|<Icon as=\{X\}/);
  assert.match(drawer, /testID="player-drawer-dismiss"/);
  assert.match(drawer, /right: width \+ rightInset/);
  assert.match(drawer, /onAccessibilityEscape/);
  assert.match(drawer, /accessibilityActions=/);
  assert.match(drawer, /Gesture\.Pan\(\)/);
  assert.match(drawer, /minHeight: 48/);
  assert.match(drawer, /<SvgXml xml=\{flag\}[^>]*accessible=\{false\}/);
  assert.match(drawer, /label="Off"\s+icon=\{CaptionsOff\}/);
  assert.match(drawer, /testID=\{selected \? selectedTestID : undefined\}/);
  assert.doesNotMatch(drawer, /Audio track selected|Subtitle track selected/);
});
