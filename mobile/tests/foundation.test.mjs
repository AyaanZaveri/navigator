import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { androidButtonRipple, hapticAction, pressScale } from '../lib/interaction-policy.ts';

const css = readFileSync(new URL('../global.css', import.meta.url), 'utf8');
const theme = readFileSync(new URL('../lib/theme.ts', import.meta.url), 'utf8');

test('mobile Tomatometer artwork matches the web SVG assets', () => {
  for (const name of ['tomatometer-fresh.svg', 'tomatometer-rotten.svg']) {
    const mobile = readFileSync(new URL(`../assets/images/${name}`, import.meta.url));
    const web = readFileSync(new URL(`../../public/logo/${name}`, import.meta.url));
    assert.deepEqual(mobile, web);
  }
});

test('native tabs use the loaded Android label font and density-aware Lucide icons', () => {
  const tabs = readFileSync(new URL('../app/(tabs)/_layout.tsx', import.meta.url), 'utf8');
  const root = readFileSync(new URL('../app/_layout.tsx', import.meta.url), 'utf8');
  assert.match(tabs, /Platform\.OS === 'android' \? \{[\s\S]*?labelStyle: \{ fontFamily: 'SunghyunSans-Medium' \}/);
  assert.match(root, /'SunghyunSans-Medium': require\(/);
  assert.doesNotMatch(tabs, /\bmd=/);
  for (const name of ['home', 'search', 'settings']) {
    assert.ok(tabs.includes(`src={require('@/assets/images/tab-icons/${name}.png')}`));
    for (const scale of [1, 2, 3, 4]) {
      const suffix = scale === 1 ? '' : `@${scale}x`;
      const png = readFileSync(new URL(`../assets/images/tab-icons/${name}${suffix}.png`, import.meta.url));
      assert.equal(png.toString('ascii', 12, 16), 'IHDR');
      assert.equal(png.readUInt32BE(16), 24 * scale);
      assert.equal(png.readUInt32BE(20), 24 * scale);
      assert.equal(png[25], 6); // RGBA, for native icon tinting.
    }
  }
});

test('Android action buttons stay at full size while selection controls retain press motion', () => {
  assert.equal(pressScale('android', false), 1);
  assert.equal(pressScale('android', false, 'scale'), 0.95);
  assert.equal(pressScale('android', true, 'scale'), 1);
  assert.equal(pressScale('ios', false), 0.97);
  assert.equal(pressScale('android', true), 1);
  assert.equal(pressScale('ios', true), 1);
});

test('Android buttons use a bounded native ripple with contrast for the surface', () => {
  assert.deepEqual(androidButtonRipple('android', true), { color: '#ffffff1f', foreground: true, borderless: false });
  assert.deepEqual(androidButtonRipple('android', false), { color: '#0000001f', foreground: true, borderless: false });
  assert.equal(androidButtonRipple('ios', true), undefined);
  assert.equal(androidButtonRipple('web', false), undefined);
});

test('system haptic dispatch policy is platform-specific and opt-in', () => {
  for (const platform of ['android', 'ios', 'web']) assert.equal(hapticAction(platform, 'none'), null);
  assert.equal(hapticAction('android', 'selection'), 'android-selection');
  assert.equal(hapticAction('android', 'impact'), 'android-impact');
  assert.equal(hapticAction('android', 'carousel'), 'android-carousel');
  assert.equal(hapticAction('ios', 'selection'), 'ios-selection');
  assert.equal(hapticAction('ios', 'impact'), 'ios-impact');
  assert.equal(hapticAction('ios', 'carousel'), 'ios-selection');
  assert.equal(hapticAction('web', 'impact'), null);
});

test('native navigation and NativeWind palettes remain synchronized', () => {
  const paletteBlocks = [...css.matchAll(/(?:\.dark:root|:root) \{([^}]+)\}/g)];
  assert.equal(paletteBlocks.length, 2);
  for (const [index, [, block]] of paletteBlocks.entries()) {
    const mode = index === 0 ? 'light' : 'dark';
    const themeBlock = theme.match(new RegExp(`  ${mode}: \\{([\\s\\S]*?)\\n  \\},`))?.[1];
    assert.ok(themeBlock);
    const values = [...block.matchAll(/--([\w-]+): ([\d.]+) ([\d.]+%) ([\d.]+%);/g)];
    assert.ok(values.length >= 20);
    for (const [, key, h, s, l] of values) {
      const camel = key.replace(/-(\w)/g, (_, char) => char.toUpperCase());
      assert.ok(themeBlock.includes(`${camel}: 'hsl(${h}, ${s}, ${l})'`), `${mode}.${key}`);
    }
  }
});

test('rail press and dot crossings use distinct native feedback', () => {
  assert.equal(hapticAction('ios', 'rail-press'), 'ios-soft-impact');
  assert.equal(hapticAction('ios', 'rail-dot'), 'ios-selection');
  assert.equal(hapticAction('android', 'rail-press'), 'android-carousel');
  assert.equal(hapticAction('android', 'rail-dot'), 'android-rail-dot');
  assert.equal(hapticAction('web', 'rail-press'), null);
  assert.equal(hapticAction('web', 'rail-dot'), null);
});
