import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { androidButtonRipple, hapticAction, pressScale } from '../lib/interaction-policy.ts';
import { floatingTabBarClearance, floatingTabBarOffset } from '../lib/floating-tab-bar.ts';

const css = readFileSync(new URL('../global.css', import.meta.url), 'utf8');
const theme = readFileSync(new URL('../lib/theme.ts', import.meta.url), 'utf8');

test('mobile Tomatometer artwork matches the web SVG assets', () => {
  for (const name of ['tomatometer-fresh.svg', 'tomatometer-rotten.svg']) {
    const mobile = readFileSync(new URL(`../assets/images/${name}`, import.meta.url));
    const web = readFileSync(new URL(`../../public/logo/${name}`, import.meta.url));
    assert.deepEqual(mobile, web);
  }
});

test('Android draws a floating tab bar with the loaded label font and Lucide icons', () => {
  const tabs = readFileSync(new URL('../app/(tabs)/_layout.tsx', import.meta.url), 'utf8');
  const bar = readFileSync(new URL('../components/navigation/floating-tab-bar.tsx', import.meta.url), 'utf8');
  const root = readFileSync(new URL('../app/_layout.tsx', import.meta.url), 'utf8');
  assert.match(tabs, /Platform\.OS === 'android' \? <FloatingTabs \/> : <IosTabs \/>/);
  assert.match(bar, /fontFamily: 'SunghyunSans-Medium'/);
  assert.match(root, /'SunghyunSans-Medium': require\(/);
  assert.match(bar, /import \{ House, Search, Settings, type LucideIcon \} from 'lucide-react-native';/);
  for (const name of ['home', 'search', 'settings']) assert.match(bar, new RegExp(`testID="tab-${name}"`));
  // NativeWind's Pressable drops function styles, which collapsed every tab to its label.
  assert.doesNotMatch(bar, /style=\{\(\{ pressed \}\)/);
  // Every tab screen ends its content clear of the floating bar.
  for (const screen of ['index', 'search', 'settings']) {
    assert.match(readFileSync(new URL(`../app/(tabs)/${screen}.tsx`, import.meta.url), 'utf8'), /useTabBarClearance\(\)/);
  }
});

test('the floating tab bar clears the system navigation inset', () => {
  assert.equal(floatingTabBarOffset(0), 16);
  assert.equal(floatingTabBarOffset(24), 32);
  assert.equal(floatingTabBarOffset(48), 56);
  assert.equal(floatingTabBarClearance(24), 32 + 64 + 16);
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
