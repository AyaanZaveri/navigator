import assert from 'node:assert/strict';
import { test } from 'node:test';
import { CARD_LIFT_PADDING, CARD_MENU_PREVIEW_INSET, CARD_MENU_SEPARATOR, cardPreviewSize, hostInsets, cardMenuLayout, cardMenuMetrics, cardMenuTriggerStyle, posterCardMenu, resumeCardMenu } from '../lib/card-menu.ts';

const frame = { width: 400, height: 800 };
const insets = { top: 40, bottom: 20, left: 0, right: 0 };

test('poster and resume menus use Navigator nouns and offer Play instead of Share', () => {
  assert.deepEqual(posterCardMenu({ id: 'tt0111161', type: 'movie' }).map(action => action.label), ['Go to Movie', 'Play']);
  assert.deepEqual(posterCardMenu({ id: 'kitsu:1', type: 'series' }).map(action => action.label), ['Go to Series', 'Play']);
  const resume = resumeCardMenu({ id: 'tt1', type: 'series', caption: 'S2 • E3', duration: 1800, position: 300 });
  assert.deepEqual(resume.map(action => action.id), ['resume', 'details', 'remove']);
  assert.equal(resume[0].subtitle, 'S2 • E3 · 25 min left');
  assert.equal(resume.at(-1).destructive, true);
  assert.equal(resumeCardMenu({ id: 'tt1', type: 'movie', duration: 0, position: 5 })[0].subtitle, undefined);
});

test('menu rows keep a 48-point minimum, grow with text size and separate the destructive action', () => {
  const actions = resumeCardMenu({ id: 'tt1', type: 'movie', duration: 600, position: 60 });
  const regular = cardMenuMetrics(actions, 1);
  assert.equal(regular.rowHeight(actions[1]), 48);
  assert.ok(regular.rowHeight(actions[0]) > 48);
  assert.equal(regular.height, 12 + CARD_MENU_SEPARATOR + actions.reduce((sum, action) => sum + regular.rowHeight(action), 0));
  assert.equal(cardMenuMetrics(posterCardMenu({ id: 'tt1', type: 'movie' }), 1).height, 12 + 48 * 2);
  assert.ok(cardMenuMetrics(actions, 2).height > regular.height);
});

const plated = anchor => ({ x: anchor.x - CARD_LIFT_PADDING, y: anchor.y - CARD_LIFT_PADDING, width: anchor.width + 2 * CARD_LIFT_PADDING, height: anchor.height + 2 * CARD_LIFT_PADDING });

test('the card lifts in place and the menu opens below, then above, then moves the card up to fit', () => {
  const menu = { menuWidth: 256, menuHeight: 200 };
  const card = { x: 24, y: 100, width: 140, height: 240 };
  const below = cardMenuLayout({ frame, insets, anchor: card, ...menu });
  // At rest the plate sits centered on the held card, so the copy lands exactly on it.
  assert.deepEqual(below.plate, plated(card));
  assert.deepEqual(below.from, { x: 0, y: 0 });
  assert.equal(below.opensBelow, true);
  assert.equal(below.menuTop, 100 - CARD_LIFT_PADDING + 240 + 2 * CARD_LIFT_PADDING + 10);
  const above = cardMenuLayout({ frame, insets, anchor: { x: 16, y: 500, width: 140, height: 240 }, ...menu });
  assert.equal(above.opensBelow, false);
  assert.equal(above.menuTop, 500 - CARD_LIFT_PADDING - 10 - 200);
  const tall = cardMenuLayout({ frame, insets, anchor: { x: 16, y: 260, width: 140, height: 400 }, ...menu });
  assert.equal(tall.opensBelow, true);
  assert.ok(tall.plate.y < 260 - CARD_LIFT_PADDING && tall.plate.y >= insets.top + 8);
  assert.ok(tall.from.y > 0);
  assert.ok(tall.menuTop + 200 <= frame.height - insets.bottom - 8);
});

test('the menu hangs off the nearer edge and stays inside the side margins', () => {
  const menu = { menuWidth: 256, menuHeight: 120 };
  const left = cardMenuLayout({ frame, insets, anchor: { x: 16, y: 100, width: 140, height: 200 }, ...menu });
  assert.equal(left.alignEnd, false);
  assert.equal(left.menuLeft, 12);
  const right = cardMenuLayout({ frame, insets, anchor: { x: 236, y: 100, width: 140, height: 200 }, ...menu });
  assert.equal(right.alignEnd, true);
  assert.equal(right.menuLeft, 236 + 140 + CARD_LIFT_PADDING - 256);
  const narrow = cardMenuLayout({ frame: { width: 200, height: 800 }, insets, anchor: { x: 20, y: 100, width: 100, height: 150 }, ...menu });
  assert.equal(narrow.menuWidth, 176);
});

test('a plate wider than the screen scales down to clear the edges', () => {
  const wide = cardMenuLayout({ frame, insets, anchor: { x: 0, y: 100, width: 400, height: 225 }, menuWidth: 256, menuHeight: 120 });
  assert.equal(wide.scale, (400 - 24) / (400 + 2 * CARD_LIFT_PADDING));
  assert.equal(wide.plate.x + wide.plate.width / 2, 200);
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
  // One heavy public-API blur of the page; the plates are translucent over it.
  assert.match(menu, /blurMethod="dimezisBlurViewSdk31Plus" tint=\{dark \? 'systemUltraThinMaterialDark' : 'systemUltraThinMaterial'\} intensity=\{100\}/);
  assert.match(menu, /const ROW_RADIUS = 14;/);
  assert.match(menu, /useAndroidBackPreviewBlocked\(shown\)/);
  assert.match(menu, /BackHandler\.addEventListener\('hardwareBackPress'/);
  assert.match(menu, /accessibilityViewIsModal/);
  for (const card of ['components/media/media-card.tsx', 'components/home/continue-watching.tsx']) {
    // The held card keeps shrinking until the menu opens, as on iOS.
    assert.match(source(card), /useCardPressMotion\([^\n]+hasMenu \? \{ scale: 0\.9\d+, duration: CARD_MENU_HOLD \}/);
    assert.match(source(card), /\{\.\.\.menuPress\}/);
  }
  const home = source('app/(tabs)/index.tsx');
  const search = source('app/(tabs)/search.tsx');
  // One host around the tab navigator, so the tab bar blurs with the page.
  assert.match(source('app/(tabs)/_layout.tsx'), /<CardMenuHost>\s*<NativeTabs/);
  for (const screen of [home, search]) {
    assert.match(screen, /const cardMenuOpen = useCardMenuOpen\(\);/);
    assert.doesNotMatch(screen, /<CardMenuHost/);
  }
  // The finger that opened the menu must not scroll the page or a rail under it.
  assert.match(home, /removeClippedSubviews=\{false\} scrollEnabled=\{!cardMenuOpen\}/);
  assert.match(search, /scrollEnabled=\{!cardMenuOpen\}/);
  assert.match(source('components/media/horizontal-rail.tsx'), /scrollEnabled=\{!menuOpen\}/);
  // The card and its menu share one frosted plate over the blurred page.
  assert.equal(menu.match(/<BlurView /g).length, 1);
  assert.match(menu, /backgroundColor: plate, borderColor: hairline \}, plateStyle\]/);
  assert.match(menu, /maxHeight: layout\.maxHeight, backgroundColor: plate, borderColor: hairline \}, menuStyle\]/);
  // A springy lift, with a plain fade for Reduce Motion.
  assert.match(menu, /const liftSpring = \{ mass: 1, stiffness: 420, damping: 29\.5 \};/);
  assert.match(menu, /reduceMotion \? withTiming\(1, \{ duration: 140, easing: Easing\.linear \}\) : withSpring\(1, liftSpring\)/);
  // Tapping the lifted card does what a tap on the card does.
  assert.match(menu, /onPress=\{\(\) => \{ if \(close\(\)\) primary\?\.run\(\); \}\}/);
});

test('iOS cards keep their footprint while giving the native lift mask a clear inset', () => {
  assert.deepEqual(cardMenuTriggerStyle(144, 'android'), { width: 144 });
  const ios = cardMenuTriggerStyle(144, 'ios');
  assert.equal(ios.width + 2 * ios.margin, 144);
  assert.equal(ios.padding, CARD_MENU_PREVIEW_INSET);
  // Two neighbors together may only reach across the smallest 12-point gap.
  assert.ok(CARD_MENU_PREVIEW_INSET * 2 <= 12);
});

test('the Android menu grows from the corner nearest the card without a string transform origin', async () => {
  const { readFileSync } = await import('node:fs');
  const menu = readFileSync(new URL('../components/media/card-menu.tsx', import.meta.url), 'utf8');
  // React Native's string parser reads "70.5px" as two values and then rejects "bottom".
  assert.doesNotMatch(menu, /transformOrigin: `/);
  assert.match(menu, /const originX = \(layout\.alignEnd \? layout\.menuWidth : 0\) - layout\.menuWidth \/ 2;/);
  assert.match(menu, /\{ translateX: originX \}, \{ translateY: originY \}, \{ scale: 0\.55 \+ 0\.45 \* p \}, \{ translateX: -originX \}, \{ translateY: -originY \}/);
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
  const layout = cardMenuLayout({ frame, insets, anchor: { x: 16, y: 650, width: 140, height: 240 }, menuWidth: 256, menuHeight: 200 });
  assert.equal(layout.plate.y + layout.plate.height, 800 - 20 - 8);
  assert.equal(layout.opensBelow, false);
  assert.equal(layout.menuTop, layout.plate.y - 10 - 200);
  assert.ok(layout.from.y > 0);
});

test('only the safe-area insets that overlap the host count', () => {
  const window = { width: 400, height: 900 };
  // A tab screen ending 80 points above the window bottom: the 24-point system inset is already outside it.
  assert.deepEqual(hostInsets({ top: 40, bottom: 24, left: 0, right: 0 }, window, { x: 0, y: 0, width: 400, height: 820 }), { top: 40, bottom: 0, left: 0, right: 0 });
  assert.deepEqual(hostInsets({ top: 40, bottom: 24, left: 0, right: 0 }, window, { x: 0, y: 0, width: 400, height: 900 }).bottom, 24);
});

test('the Android copy is ready during the hold and the lift never waits for a render', async () => {
  const { readFileSync } = await import('node:fs');
  const source = file => readFileSync(new URL(`../${file}`, import.meta.url), 'utf8');
  const menu = source('components/media/card-menu.tsx');
  assert.match(menu, /export const CARD_MENU_HOLD = 350;\nconst CARD_MENU_PREPARE = 120;/);
  assert.match(menu, /timer\.current = setTimeout\(prepare, CARD_MENU_PREPARE\);/);
  // Measured at prepare time from an untransformed wrapper, so the press scale is not in it.
  for (const card of ['components/media/media-card.tsx', 'components/home/continue-watching.tsx']) {
    assert.match(source(card), /<View ref=\{card\} collapsable=\{false\}><Animated.View style=\{zoomEnabled \? undefined : motion.style\}>/);
  }
  // The lift starts on the UI thread from the card's live scale.
  assert.match(menu, /scheduleOnUI\(\(\) => \{\s+'worklet';\s+start\.set\(reduceMotion \|\| !cardScale \? 1 : Math\.min\(1, Math\.max\(0\.5, cardScale\.get\(\)\)\)\);/);
  assert.match(menu, /\{ scale: s0 \+ \(scale - s0\) \* p \}/);
  assert.match(menu, /startTransition\(\(\) => setMenuOpen\(true\)\);/);
  // The copy is not clipped: a rounded clip cut into the caption.
  assert.doesNotMatch(menu, /picture: \{/);
  // A hidden copy does not take touches, Back or accessibility focus.
  assert.match(menu, /pointerEvents=\{shown \? 'auto' : 'none'\} importantForAccessibility=\{shown \? 'auto' : 'no-hide-descendants'\}/);
  assert.match(menu, /useAndroidBackPreviewBlocked\(shown\);/);
  // One steady curve while held.
  assert.match(source('lib/use-card-press-motion.ts'), /withTiming\(hold\.scale, \{ duration: hold\.duration, easing: Easing\.out\(Easing\.quad\) \}\)/);
});

test('the iOS preview panel fits the bounds UIKit gives it', async () => {
  const { readFileSync } = await import('node:fs');
  const menu = readFileSync(new URL('../components/media/card-menu.tsx', import.meta.url), 'utf8');
  assert.match(menu, /previewPanel: \{ padding: CARD_PREVIEW_PADDING, maxWidth: '100%', maxHeight: '100%' \}/);
  assert.match(menu, /previewArtwork: \{ alignSelf: 'stretch', flexShrink: 1, minHeight: 0,/);
});

test('the Android copy lands back on the full-size card when the menu closes', async () => {
  const { readFileSync } = await import('node:fs');
  const menu = readFileSync(new URL('../components/media/card-menu.tsx', import.meta.url), 'utf8');
  assert.match(menu, /closing\.current = true;[\s\S]{0,200}start\.set\(1\);\s+progress\.set\(withTiming\(0,/);
});

test('a card menu Play opens the title with its stream list', async () => {
  const { readFileSync } = await import('node:fs');
  const source = file => readFileSync(new URL(`../${file}`, import.meta.url), 'utf8');
  assert.match(source('components/media/media-card.tsx'), /router\.push\(action\.id === 'play' \? \{ \.\.\.href, params: \{ \.\.\.href\.params, play: '1' \} \} : href\);/);
  assert.match(source('app/movie/[id].tsx'), /autoPlay=\{play === '1'\}/);
  assert.match(source('app/series/[id]/index.tsx'), /autoPlay=\{play === '1'\}/);
  // The same target as the title's Play button, once, after episodes are known.
  assert.match(source('components/details/media-detail-screen.tsx'), /if \(!autoPlay \|\| autoPlayed\.current \|\| !streamTarget\) return;\s+autoPlayed\.current = true;\s+openStreams\(streamTarget\);/);
  for (const card of ["components/media/media-card.tsx", "components/home/continue-watching.tsx"]) assert.doesNotMatch(source(card), /shareTitle|titleShareUrl/);
});
