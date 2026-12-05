import assert from 'node:assert/strict';
import { test } from 'node:test';
import { CARD_MENU_PREVIEW_INSET, cardPreviewSize, hostInsets, cardMenuLayout, cardMenuMetrics, cardMenuTriggerStyle, posterCardMenu, resumeCardMenu, titleShareUrl } from '../lib/card-menu.ts';

const frame = { width: 400, height: 800 };
const insets = { top: 40, bottom: 20, left: 0, right: 0 };

test('poster and resume menus use Navigator nouns and share only IMDb titles', () => {
  assert.deepEqual(posterCardMenu({ id: 'tt0111161', type: 'movie' }).map(action => action.label), ['Go to Movie', 'Share']);
  assert.deepEqual(posterCardMenu({ id: 'kitsu:1', type: 'series' }).map(action => action.label), ['Go to Series']);
  assert.equal(titleShareUrl('tt0111161'), 'https://www.imdb.com/title/tt0111161/');
  assert.equal(titleShareUrl('tt1/../x'), undefined);
  const resume = resumeCardMenu({ id: 'tt1', type: 'series', caption: 'S2 • E3', duration: 1800, position: 300 });
  assert.deepEqual(resume.map(action => action.id), ['resume', 'details', 'share', 'remove']);
  assert.equal(resume[0].subtitle, 'S2 • E3 · 25 min left');
  assert.equal(resume.at(-1).destructive, true);
  assert.equal(resumeCardMenu({ id: 'tt1', type: 'movie', duration: 0, position: 5 })[0].subtitle, undefined);
});

test('menu rows keep a 48-point minimum and grow with text size', () => {
  const actions = resumeCardMenu({ id: 'tt1', type: 'movie', duration: 600, position: 60 });
  const regular = cardMenuMetrics(actions, 1);
  assert.equal(regular.rowHeight(actions[1]), 48);
  assert.ok(regular.rowHeight(actions[0]) > 48);
  assert.ok(cardMenuMetrics(actions, 2).height > regular.height);
});

test('the menu opens below, then above, then moves the card up to fit', () => {
  const menu = { menuWidth: 248, menuHeight: 200 };
  const below = cardMenuLayout({ frame, insets, anchor: { x: 16, y: 100, width: 140, height: 240 }, ...menu });
  assert.equal(below.opensBelow, true);
  assert.equal(below.previewY, 100);
  assert.equal(below.menuTop, 352);
  const above = cardMenuLayout({ frame, insets, anchor: { x: 16, y: 500, width: 140, height: 240 }, ...menu });
  assert.equal(above.opensBelow, false);
  assert.equal(above.menuTop, 288);
  const tall = cardMenuLayout({ frame, insets, anchor: { x: 16, y: 260, width: 140, height: 400 }, ...menu });
  assert.equal(tall.opensBelow, true);
  assert.ok(tall.previewY < 260 && tall.previewY >= insets.top + 12);
  assert.ok(tall.menuTop + 200 <= frame.height - insets.bottom - 12);
});

test('the menu stays inside the side margins and follows the reading direction', () => {
  const menu = { menuWidth: 248, menuHeight: 120 };
  const edge = cardMenuLayout({ frame, insets, anchor: { x: 300, y: 100, width: 140, height: 200 }, ...menu });
  assert.equal(edge.menuLeft, 400 - 12 - 248);
  const rtl = cardMenuLayout({ frame, insets, anchor: { x: 200, y: 100, width: 140, height: 200 }, rtl: true, ...menu });
  assert.equal(rtl.menuLeft, 200 + 140 - 248);
  const narrow = cardMenuLayout({ frame: { width: 200, height: 800 }, insets, anchor: { x: 20, y: 100, width: 100, height: 150 }, ...menu });
  assert.equal(narrow.menuWidth, 176);
});

test('iOS uses the native Expo Router context menu; Android uses the shared blurred menu', async () => {
  const { readFileSync } = await import('node:fs');
  const source = file => readFileSync(new URL(`../${file}`, import.meta.url), 'utf8');
  const menu = source('components/media/card-menu.tsx');
  assert.match(menu, /if \(Platform\.OS !== 'ios' \|\| !actions\.length\) return <Link href=\{href\} push asChild>\{children\}<\/Link>/);
  // Trigger, Preview and Menu must be direct Link children: Expo Router matches them by element type.
  assert.match(menu, /<Link\.Trigger>\{children\}<\/Link\.Trigger>\s*\{preview && size && <Link\.Preview style=\{size\}><CardPreviewPanel preview=\{preview\} size=\{size\} \/><\/Link\.Preview>\}\s*<Link\.Menu>/);
  assert.match(menu, /const commit = \{ unstable_onPreviewCommit: onPreviewCommit \} as object;/);
  assert.match(menu, /<Link\.MenuAction key=\{action\.id\} icon=\{CARD_MENU_SYMBOLS\[action\.id\]\} destructive=\{action\.destructive\}/);
  assert.match(menu, /if \(Platform\.OS !== 'android'\) return children;/);
  // Same public-API blur materials as the Android anchored menu.
  assert.match(menu, /blurMethod="dimezisBlurViewSdk31Plus" tint=\{appearance\} intensity=\{45\}/);
  assert.match(menu, /dark \? '#171717cc' : '#ffffffcc'/);
  assert.match(menu, /const MENU_RADIUS = 20;\nconst ROW_RADIUS = 14;/);
  assert.match(menu, /useAndroidBackPreviewBlocked\(true\)/);
  assert.match(menu, /BackHandler\.addEventListener\('hardwareBackPress'/);
  assert.match(menu, /accessibilityViewIsModal/);
  for (const card of ['components/media/media-card.tsx', 'components/home/continue-watching.tsx']) {
    assert.match(source(card), /delayLongPress=\{400\} onLongPress=\{cardMenu \? \(\) => cardMenu\(/);
  }
  const home = source('app/(tabs)/index.tsx');
  const search = source('app/(tabs)/search.tsx');
  assert.match(home, /<CardMenuHost onOpenChange=\{setCardMenuOpen\}>\{Platform\.OS === 'android'/);
  assert.match(search, /<CardMenuHost onOpenChange=\{setCardMenuOpen\}>\s*<View testID="search-page"/);
  // The finger that opened the menu must not scroll the page or a rail under it.
  assert.match(home, /removeClippedSubviews=\{false\} scrollEnabled=\{!cardMenuOpen\}/);
  assert.match(search, /scrollEnabled=\{!cardMenuOpen\}/);
  assert.match(source('components/media/horizontal-rail.tsx'), /scrollEnabled=\{!menuOpen\}/);
  // Dim the page like iOS; only the menu surface is frosted.
  assert.match(menu, /backgroundColor: dark \? '#0000008c' : '#00000059'/);
  assert.equal(menu.match(/<BlurView /g).length, 1);
});

test('iOS cards keep their footprint while giving the native lift mask a clear inset', () => {
  assert.deepEqual(cardMenuTriggerStyle(144, 'android'), { width: 144 });
  const ios = cardMenuTriggerStyle(144, 'ios');
  assert.equal(ios.width + 2 * ios.margin, 144);
  assert.equal(ios.padding, CARD_MENU_PREVIEW_INSET);
  // Two neighbors together may only reach across the smallest 12-point gap.
  assert.ok(CARD_MENU_PREVIEW_INSET * 2 <= 12);
});

test('the Android menu passes a numeric transform origin', async () => {
  const { readFileSync } = await import('node:fs');
  const menu = readFileSync(new URL('../components/media/card-menu.tsx', import.meta.url), 'utf8');
  // React Native's string parser reads "70.5px" as two values and then rejects "bottom".
  assert.match(menu, /transformOrigin: \[originX, layout\.opensBelow \? 0 : '100%', 0\]/);
  assert.doesNotMatch(menu, /transformOrigin: `\$\{originX\}px/);
  for (const card of ['components/media/media-card.tsx', 'components/home/continue-watching.tsx']) {
    assert.match(readFileSync(new URL(`../${card}`, import.meta.url), 'utf8'), /style=\{\{ \.\.\.cardMenuTriggerStyle\(width, Platform\.OS\), zIndex:/);
  }
});

test('the iOS rich preview fits the card artwork and grows with text size', () => {
  assert.deepEqual(cardPreviewSize(144, 216, 1), { width: 172, height: 14 * 2 + 216 + 10 + 20 + 2 + 18 });
  assert.ok(cardPreviewSize(144, 216, 1.5).height > cardPreviewSize(144, 216, 1).height);
  assert.equal(cardPreviewSize(300.4, 168.9, 1).width, 328);
});

test('a card under the bottom edge moves into view before the menu is placed', () => {
  const menu = { menuWidth: 248, menuHeight: 200 };
  const layout = cardMenuLayout({ frame, insets, anchor: { x: 16, y: 650, width: 140, height: 240 }, ...menu });
  assert.equal(layout.previewY, 800 - 20 - 12 - 240);
  assert.equal(layout.opensBelow, false);
  assert.equal(layout.menuTop, layout.previewY - 12 - 200);
});

test('only the safe-area insets that overlap the host count', () => {
  const window = { width: 400, height: 900 };
  // A tab screen ending 80 points above the window bottom: the 24-point system inset is already outside it.
  assert.deepEqual(hostInsets({ top: 40, bottom: 24, left: 0, right: 0 }, window, { x: 0, y: 0, width: 400, height: 820 }), { top: 40, bottom: 0, left: 0, right: 0 });
  assert.deepEqual(hostInsets({ top: 40, bottom: 24, left: 0, right: 0 }, window, { x: 0, y: 0, width: 400, height: 900 }).bottom, 24);
});
