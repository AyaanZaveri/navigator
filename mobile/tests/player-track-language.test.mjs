import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { trackLanguage } from '../../lib/media/track-label.ts';
import {
  canonicalTrackLanguage,
  formatLanguageTrack,
  playerTrackFlag,
} from '../lib/player-track-language.ts';

const webFlags = new URL('../../public/flags/3x2/', import.meta.url);
const localFlags = new URL('../assets/track-flags/', import.meta.url);

test('mobile flags contain the exact web artwork and license without extra language copies', () => {
  const { flags, languages } = JSON.parse(readFileSync(new URL('flags.json', localFlags), 'utf8'));
  for (const file of readdirSync(webFlags).filter(name => name.endsWith('.svg'))) {
    assert.equal(flags[file.slice(0, -4)], readFileSync(new URL(file, webFlags), 'utf8'), file);
  }
  for (const file of readdirSync(new URL('language/', webFlags)).filter(name => name.endsWith('.svg'))) {
    const language = languages[file.slice(0, -4)];
    assert.equal(flags[language.country], readFileSync(new URL(`language/${file}`, webFlags), 'utf8'), file);
  }
  assert.equal(languages.en.country, 'GB');
  assert.equal(readFileSync(new URL('LICENSE', localFlags), 'utf8'), readFileSync(new URL('LICENSE', webFlags), 'utf8'));
});

test('mobile flags match web representatives and use only explicit region metadata', () => {
  for (const code of ['en', 'eng', 'en_US', 'fr-CA', 'pt-BR', 'pob', 'zh-Hant-TW', 'es-MX', 'ca', 'scc', 'tl']) {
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
  assert.match(drawer, /testID=\{selected \? selectedTestID : undefined\}/);
  assert.doesNotMatch(drawer, /Audio track selected|Subtitle track selected/);
});
