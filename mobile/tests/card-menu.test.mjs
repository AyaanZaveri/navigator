import assert from 'node:assert/strict';
import { test } from 'node:test';
import { CARD_LIFT_PADDING, CARD_LIFT_POSTER_BOTTOM_PADDING, cardMenuPose, cardMenuSurfacePose, cardMenuAlphas, CARD_MENU_PREVIEW_INSET, CARD_MENU_GAP, CARD_MENU_SEPARATOR, CARD_PREVIEW_PADDING, cardPreviewFit, cardPreviewSize, hostInsets, cardMenuLayout, cardMenuMetrics, cardMenuTriggerStyle, cardTriggerZIndex, posterCardMenu, resumeCardMenu } from '../lib/card-menu.ts';

const frame = { width: 400, height: 800 };
const insets = { top: 40, bottom: 20, left: 0, right: 0 };

test('poster and resume menus use Navigator nouns and offer Play instead of Share', () => {
  assert.deepEqual(posterCardMenu({ id: 'tt0111161', type: 'movie' }).map(action => action.label), ['Go to Movie', 'Play']);
  assert.deepEqual(posterCardMenu({ id: 'kitsu:1', type: 'series' }).map(action => action.label), ['Go to Series', 'Play']);
  const resume = resumeCardMenu({ id: 'tt1', type: 'series', caption: 'S2 • E3', duration: 1800, position: 300 });
  assert.deepEqual(resume.map(action => action.id), ['resume', 'details', 'remove']);
  assert.equal(resume[0].subtitle, 'S2 • E3 · 25m left');
  assert.equal(resumeCardMenu({ id: 'tt2', type: 'movie', duration: 7200, position: 1080 })[0].subtitle, '1h 42m left');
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

test('the destructive divider spans the menu interior while action rows stay inset', async () => {
  const { readFileSync } = await import('node:fs');
  const menu = readFileSync(new URL('../components/media/card-menu.tsx', import.meta.url), 'utf8');
  assert.match(menu, /contentContainerStyle=\{\{ paddingVertical: CARD_MENU_PADDING \}\}/);
  assert.match(menu, /row: \{ marginHorizontal: CARD_MENU_PADDING,/);
  assert.match(menu, /separator: \{ height: CARD_MENU_SEPARATOR, justifyContent: 'center' \}/);
});

test('the card lifts in place and the menu opens below, then above, then moves the card up to fit', () => {
  const menu = { menuWidth: 256, menuHeight: 200 };
  const card = { x: 24, y: 100, width: 140, height: 240 };
  const below = cardMenuLayout({ frame, insets, anchor: card, ...menu });
  // At rest the plate sits centered on the held card, so the copy lands exactly on it.
  assert.deepEqual(below.plate, plated(card));
  assert.deepEqual(below.from, { x: 0, y: 0 });
  assert.equal(below.opensBelow, true);
  assert.equal(below.menuTop, 100 + 240 + CARD_LIFT_PADDING + CARD_MENU_GAP);
  const above = cardMenuLayout({ frame, insets, anchor: { x: 16, y: 500, width: 140, height: 240 }, ...menu });
  assert.equal(above.opensBelow, false);
  assert.equal(above.menuTop, 500 - CARD_LIFT_PADDING - CARD_MENU_GAP - 200);
  const tall = cardMenuLayout({ frame, insets, anchor: { x: 16, y: 260, width: 140, height: 400 }, ...menu });
  assert.equal(tall.opensBelow, true);
  assert.ok(tall.plate.y < 260 - CARD_LIFT_PADDING && tall.plate.y >= insets.top + 8);
  assert.ok(tall.from.y > 0);
  assert.ok(tall.menuTop + 200 <= frame.height - insets.bottom - 8);
});

test('a measured multiline menu keeps a 16-point gap above and below the card throughout the lift', () => {
  assert.equal(CARD_MENU_GAP, 16);
  for (const anchor of [
    { x: 24, y: 100, width: 264, height: 149 },
    { x: 24, y: 570, width: 264, height: 149 },
    { x: 0, y: 540, width: 400, height: 225 },
  ]) {
    // Actual height includes wrapped destructive text, subtitle and borders.
    const menuHeight = 223;
    const layout = cardMenuLayout({ frame, insets, anchor, menuWidth: 256, menuHeight });
    assert.equal(layout.menuHeight, menuHeight);
    for (const progress of [0, 0.25, 0.6, 1, 1.04]) for (const dismissal of [0, 0.25, 0.75, 1]) {
      const pose = cardMenuPose(layout, 0.96, progress, dismissal);
      const menu = cardMenuSurfacePose(layout, pose, progress, dismissal);
      const centerY = layout.plate.y + layout.plate.height / 2 + pose.y;
      const edge = centerY + (layout.opensBelow ? 1 : -1) * layout.plate.height * pose.scale / 2;
      const near = layout.menuTop + menu.y + (layout.opensBelow ? 0 : layout.menuHeight);
      assert.ok(Math.abs((layout.opensBelow ? near - edge : edge - near) - CARD_MENU_GAP) < 1e-8);
    }
  }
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

test('short landscape windows retain room for a scrollable menu', () => {
  const layout = cardMenuLayout({ frame: { width: 800, height: 300 }, insets, anchor: { x: 24, y: 60, width: 220, height: 330 }, menuWidth: 256, menuHeight: 220 });
  assert.ok(layout.scale < 1);
  assert.ok(layout.menuHeight >= 48 + 2 * 6);
  assert.ok(layout.menuTop + layout.menuHeight <= 300 - insets.bottom - 8);
});

test('iOS uses the native Expo Router context menu; Android uses the shared blurred menu', async () => {
  const { readFileSync } = await import('node:fs');
  const source = file => readFileSync(new URL(`../${file}`, import.meta.url), 'utf8');
  const menu = source('components/media/card-menu.tsx');
  assert.match(menu, /if \(Platform\.OS !== 'ios' \|\| !actions\.length\) return <Link href=\{href\} push asChild>\{children\}<\/Link>/);
  // Trigger, Preview and Menu must be direct Link children: Expo Router matches them by element type.
  assert.match(menu, /<Link\.Trigger>\{children\}<\/Link\.Trigger>\s*\{preview && measured && size && <Link\.Preview style=\{size\}><CardPreviewPanel preview=\{\{ \.\.\.measured, content: preview\.content \}\} size=\{size\} \/><\/Link\.Preview>\}\s*<Link\.Menu>/);
  // A rotation measures every card again. Only the link reads the new size,
  // so the card does not render a second time after each rotation.
  assert.match(menu, /export function useCardPreviewLayout\(\): CardPreviewLayout \{\n  const \[layout\] = useState<CardPreviewLayout>\(\(\) => \{/);
  assert.match(menu, /const measured = useSyncExternalStore\(preview\?\.layout\.subscribe \?\? noPreviewSubscription, preview\?\.layout\.getSize \?\? noPreviewSize\);/);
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
  assert.match(source('app/(tabs)/_layout.tsx'), /<CardMenuHost>{Platform\.OS === 'android' \? <FloatingTabs \/> : <IosTabs \/>}<\/CardMenuHost>/);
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
  assert.match(menu, /backgroundColor: plate, borderColor: hairline \}, chromeStyle\]/);
  assert.match(menu, /maxHeight: layout\.maxHeight, backgroundColor: plate, borderColor: hairline \}, menuStyle\]/);
  // A springy lift, with a plain fade for Reduce Motion.
  assert.match(menu, /const liftSpring = \{ mass: 1, stiffness: 420, damping: 29\.5 \};/);
  assert.match(menu, /reduceMotion \? withTiming\(1, \{ duration: 140, easing: Easing\.linear \}\) : withSpring\(1, liftSpring\)/);
  // Tapping the lifted card does what a tap on the card does.
  assert.match(menu, /onPress=\{\(\) => close\(primary\?\.run\)\}/);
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
  assert.match(menu, /\{ translateX: originX \}, \{ translateY: originY \}, \{ scale: menuPose.scale \}, \{ translateX: -originX \}, \{ translateY: -originY \}/);
  for (const card of ['components/media/media-card.tsx', 'components/home/continue-watching.tsx']) {
    assert.match(readFileSync(new URL(`../${card}`, import.meta.url), 'utf8'), /style=\{\{ \.\.\.cardMenuTriggerStyle\(width, Platform\.OS\), zIndex:/);
  }
});

test('the iOS preview uses the measured card size, including wrapped captions and resume metadata', () => {
  assert.deepEqual(cardPreviewSize({ width: 144, height: 256 }), { width: 172, height: 284 });
  assert.deepEqual(cardPreviewSize({ width: 360, height: 203 }), { width: 388, height: 231 });
  assert.equal(cardPreviewSize({ width: 300.4, height: 168.9 }).width, 329);
  assert.ok(cardPreviewSize({ width: 144, height: 300 }).height > cardPreviewSize({ width: 144, height: 256 }).height);
});

test('the native preview fits the entire card in UIKit bounds without distorting it', () => {
  for (const card of [{ width: 144, height: 256 }, { width: 360, height: 203 }, { width: 144, height: 320 }, { width: 264, height: 220 }]) {
    const preferred = cardPreviewSize(card);
    assert.deepEqual(cardPreviewFit(card, preferred).scale, 1);
    for (const bounds of [preferred, { width: 343, height: 203 }, { width: 170, height: 200 }, { width: 100, height: 500 }]) {
      const fit = cardPreviewFit(card, bounds);
      const left = fit.left + card.width * (1 - fit.scale) / 2;
      const top = fit.top + card.height * (1 - fit.scale) / 2;
      assert.ok(fit.scale > 0 && fit.scale <= 1);
      assert.ok(left >= CARD_PREVIEW_PADDING - 1e-8);
      assert.ok(top >= CARD_PREVIEW_PADDING - 1e-8);
      assert.ok(left + card.width * fit.scale <= bounds.width - CARD_PREVIEW_PADDING + 1e-8);
      assert.ok(top + card.height * fit.scale <= bounds.height - CARD_PREVIEW_PADDING + 1e-8);
    }
  }
});

test('a card under the bottom edge moves into view before the menu is placed', () => {
  const layout = cardMenuLayout({ frame, insets, anchor: { x: 16, y: 650, width: 140, height: 240 }, menuWidth: 256, menuHeight: 200 });
  assert.equal(layout.plate.y + layout.plate.height, 800 - 20 - 8);
  assert.equal(layout.opensBelow, false);
  assert.equal(layout.menuTop, layout.plate.y - CARD_MENU_GAP - 200);
  assert.ok(layout.from.y > 0);
});

test('only the safe-area insets that overlap the host count', () => {
  const window = { width: 400, height: 900 };
  // A tab screen ending 80 points above the window bottom: the 24-point system inset is already outside it.
  assert.deepEqual(hostInsets({ top: 40, bottom: 24, left: 0, right: 0 }, window, { x: 0, y: 0, width: 400, height: 820 }), { top: 40, bottom: 0, left: 0, right: 0 });
  assert.deepEqual(hostInsets({ top: 40, bottom: 24, left: 0, right: 0 }, window, { x: 0, y: 0, width: 400, height: 900 }).bottom, 24);
});

test('the Android menu measures its final bounds and commits scroll locking before the lift', async () => {
  const { readFileSync } = await import('node:fs');
  const source = file => readFileSync(new URL(`../${file}`, import.meta.url), 'utf8');
  const menu = source('components/media/card-menu.tsx');
  assert.match(menu, /export const CARD_MENU_HOLD = 350;\nconst CARD_MENU_PREPARE = 120;/);
  assert.match(menu, /timer\.current = setTimeout\(prepare, CARD_MENU_PREPARE\);/);
  assert.match(menu, /if \(prepared.current && !opened.current\) host\?\.cancel\(prepared.current\)/);
  // Measured at prepare time from an untransformed wrapper, so the press scale is not in it.
  for (const card of ['components/media/media-card.tsx', 'components/home/continue-watching.tsx']) {
    assert.match(source(card), /<View ref=\{card\} collapsable=\{false\} onLayout=\{previewLayout.onLayout\}><Animated.View style=\{zoomEnabled \? undefined : motion.style\}>/);
  }
  // The lift starts on the UI thread from the card's live scale.
  assert.match(menu, /scheduleOnUI\(\(\) => \{\s+'worklet';\s+start\.set\(reduceMotion \|\| !cardScale \? 1 : Math\.min\(1, Math\.max\(0\.5, cardScale\.get\(\)\)\)\);/);
  assert.match(menu, /cardMenuPose\(layout, start.get\(\), progress.get\(\), dismissal.get\(\)\)/);
  assert.match(menu, /setMenuOpen\(true\);/);
  assert.match(menu, /if \(measuredMenuHeight === undefined\) return;\s+onReady/);
  assert.match(menu, /menuHeight: measuredMenuHeight \?\? metrics.height/);
  assert.match(menu, /setMeasuredMenuHeight\(previous => previous === height \? previous : height\)/);
  assert.match(menu, /if \(!menuOpen\) return;[\s\S]*?requestAnimationFrame\([\s\S]*?requestAnimationFrame\([\s\S]*?handle.current.show\(\)/);
  assert.match(menu, /const PREPARE_ALPHA = 1 \/ 255;/);
  assert.match(menu, /needsOffscreenAlphaCompositing renderToHardwareTextureAndroid/);
  // The copy is not clipped: a rounded clip cut into the caption.
  assert.doesNotMatch(menu, /picture: \{/);
  // A hidden copy does not take touches, Back or accessibility focus.
  assert.match(menu, /pointerEvents=\{shown \? 'auto' : 'none'\} importantForAccessibility=\{shown \? 'auto' : 'no-hide-descendants'\}/);
  assert.match(menu, /useAndroidBackPreviewBlocked\(shown\);/);
  // One steady curve while held.
  assert.match(source('lib/use-card-press-motion.ts'), /withTiming\(hold\.scale, \{ duration: hold\.duration, easing: Easing\.out\(Easing\.quad\) \}\)/);
});

test('the floating tab bar pauses its blur for the entire outer blur lifetime', async () => {
  const { readFileSync } = await import('node:fs');
  const source = file => readFileSync(new URL(`../${file}`, import.meta.url), 'utf8');
  const menu = source('components/media/card-menu.tsx');
  const tabs = source('components/navigation/floating-tab-bar.tsx');
  assert.match(menu, /<CardMenuPreparedContext.Provider value=\{menu !== null\}>[\s\S]*?\{menu && <AndroidCardMenu/);
  assert.match(tabs, /function FloatingTabBlur[\s\S]*?const menuPrepared = useCardMenuPrepared\(\)/);
  assert.match(tabs, /const liveBlur = canBlur && !menuPrepared;/);
  assert.match(tabs, /blurMethod=\{liveBlur \? 'dimezisBlurViewSdk31Plus' : 'none'\}/);
  // The tint does not depend on liveBlur, so the bar keeps its veil while the outer blur is prepared.
  assert.match(tabs, /tint=\{dark \? 'systemUltraThinMaterialDark' : 'systemChromeMaterial'\} intensity=\{70\}/);
});

test('iOS previews reuse the real card content and measure the native viewport', async () => {
  const { readFileSync } = await import('node:fs');
  const source = file => readFileSync(new URL(`../${file}`, import.meta.url), 'utf8');
  const menu = source('components/media/card-menu.tsx');
  assert.match(menu, /const fit = cardPreviewFit\(preview, bounds\)/);
  assert.match(menu, /style=\{\[StyleSheet.absoluteFill,[\s\S]*?onLayout=\{/);
  assert.match(menu, /transform: \[\{ scale: fit.scale \}\]/);
  assert.match(menu, /\{preview.content\}/);
  for (const [file, content] of [
    ['components/media/media-card.tsx', /\{poster\(true\)\}\{caption\}/],
    ['components/home/continue-watching.tsx', /\{face\(current \? \[current\] : \[\], true\)\}/],
  ]) {
    const card = source(file);
    assert.match(card, content);
    assert.match(card, /preview=\{\{ layout: previewLayout, content: previewContent \}\}/);
    assert.match(card, /onLayout=\{previewLayout.onLayout\}/);
  }
});

test('only poster cards get extra breathing room below their captions', async () => {
  assert.equal(CARD_LIFT_POSTER_BOTTOM_PADDING, CARD_LIFT_PADDING + 4);
  const anchor = { x: 24, y: 100, width: 140, height: 240 };
  const options = { frame, insets, anchor, menuWidth: 256, menuHeight: 200 };
  const resume = cardMenuLayout(options);
  const poster = cardMenuLayout({ ...options, bottomPadding: CARD_LIFT_POSTER_BOTTOM_PADDING });
  assert.equal(resume.plate.height, anchor.height + 24);
  assert.equal(poster.plate.height, anchor.height + 28);
  assert.equal(poster.plate.y, resume.plate.y);
  assert.equal(poster.menuTop - resume.menuTop, 4);
  const { readFileSync } = await import('node:fs');
  const source = file => readFileSync(new URL(`../${file}`, import.meta.url), 'utf8');
  assert.match(source('components/media/media-card.tsx'), /bottomPadding: CARD_LIFT_POSTER_BOTTOM_PADDING/);
  assert.doesNotMatch(source('components/home/continue-watching.tsx'), /bottomPadding:/);
  assert.match(source('components/media/card-menu.tsx'), /bottomPadding: request.bottomPadding/);
});

test('the lifted artwork aligns at the held size and at full size on return', () => {
  for (const bottomPadding of [CARD_LIFT_PADDING, CARD_LIFT_POSTER_BOTTOM_PADDING]) for (const anchor of [
    { x: 24, y: 100, width: 140, height: 240 },
    { x: 0, y: 650, width: 400, height: 225 },
    { x: 0, y: 400, width: 140, height: 400 },
  ]) {
    const layout = cardMenuLayout({ frame, insets, anchor, menuWidth: 256, menuHeight: 200, bottomPadding });
    const held = 0.93;
    const center = pose => ({
      x: layout.plate.x + layout.plate.width / 2 + pose.x,
      y: layout.plate.y + layout.plate.height / 2 + pose.y + layout.previewOffsetY * pose.scale,
    });
    const expected = { x: anchor.x + anchor.width / 2, y: anchor.y + anchor.height / 2 };
    const opening = cardMenuPose(layout, held, 0, 0);
    assert.equal(opening.scale, held);
    for (const axis of ['x', 'y']) assert.ok(Math.abs(center(opening)[axis] - expected[axis]) < 1e-8);
    for (const progress of [0.15, 0.6, 1, 1.04]) {
      // Interrupting the entrance does not jump position or scale.
      const atClose = cardMenuPose(layout, held, progress, 0);
      const next = cardMenuPose(layout, held, progress, 0.00001);
      assert.ok(Math.abs(atClose.scale - next.scale) < 0.001);
      const landed = cardMenuPose(layout, held, progress, 1);
      assert.equal(landed.scale, 1);
      for (const axis of ['x', 'y']) assert.ok(Math.abs(center(landed)[axis] - expected[axis]) < 1e-8);
    }
  }
});

test('the preview stays opaque while returning, then fades only after the chrome and blur are gone', () => {
  for (const dismissal of [0, 0.25, 0.5, 0.75, 1]) {
    const opacity = cardMenuAlphas(1, dismissal, 0, false);
    assert.equal(opacity.preview, 1);
    assert.equal(opacity.chrome, 1 - dismissal);
    assert.equal(opacity.backdrop, 1 - dismissal);
  }
  assert.deepEqual(cardMenuAlphas(1, 1, 0.5, false), { preview: 0.5, chrome: 0, backdrop: 0 });
  assert.deepEqual(cardMenuAlphas(1, 1, 1, false), { preview: 0, chrome: 0, backdrop: 0 });
  assert.equal(cardMenuAlphas(1, 0.5, 0, true).preview, 0.5);
  // The closing spring overshoots. The material stays gone, not negative.
  assert.deepEqual(cardMenuAlphas(1, 1.04, 0, false), { preview: 1, chrome: 0, backdrop: 0 });
});

test('the Android close runs the return and final handoff on the UI thread', async () => {
  const { readFileSync } = await import('node:fs');
  const menu = readFileSync(new URL('../components/media/card-menu.tsx', import.meta.url), 'utf8');
  assert.match(menu, /cancelAnimation\(progress\);\s+if \(cardScale\) cardScale.set\(1\);/);
  assert.match(menu, /dismissal.set\(reduceMotion \? withTiming\(1, \{ duration: 110, easing: closeEase \}, settle\) : withSpring\(1, liftSpring, settle\)\);/);
  assert.match(menu, /handoff.set\(withTiming\(1, \{ duration: 40, easing: Easing.linear \}, done => \{\s+if \(done\) scheduleOnRN\(finishClose\);/);
  // The plate's rim is outside the copy's layout and cannot shift its pixels.
  assert.match(menu, /previewCopy: \{ position: 'absolute', left: CARD_LIFT_PADDING, top: CARD_LIFT_PADDING \}/);
  assert.match(menu, /plateChrome: \{ \.\.\.StyleSheet.absoluteFill,[^\n]+borderWidth: StyleSheet.hairlineWidth/);
});

test('the lifted menu defers navigation, playback and removal until the card is back', async () => {
  const { readFileSync } = await import('node:fs');
  const menu = readFileSync(new URL('../components/media/card-menu.tsx', import.meta.url), 'utf8');
  assert.match(menu, /pendingAction.current = action;/);
  assert.match(menu, /onPress=\{\(\) => close\(action.run\)\}/);
  assert.match(menu, /const finishClose = useCallback\(\(\) => \{[\s\S]*?onClosed\(\);[\s\S]*?action\?\.\(\);/);
});

test('a card menu Play opens the title with its stream list', async () => {
  const { readFileSync } = await import('node:fs');
  const source = file => readFileSync(new URL(`../${file}`, import.meta.url), 'utf8');
  assert.match(source('components/media/media-card.tsx'), /router\.push\(action\.id === 'play' \? \{ \.\.\.href, params: \{ \.\.\.href\.params, play: '1' \} \} : href\);/);
  assert.match(source('app/movie/[id].tsx'), /autoPlay=\{play === '1'\}/);
  assert.match(source('app/series/[id]/index.tsx'), /autoPlay=\{play === '1'\}/);
  // The same target as the title's Play button, once, after episodes and saved progress are known.
  assert.match(source('components/details/media-detail-screen.tsx'), /if \(!autoPlay \|\| autoPlayed\.current \|\| !streamTarget \|\| resumePending\) return;\s+autoPlayed\.current = true;\s+openStreams\(streamTarget\);/);
  for (const card of ["components/media/media-card.tsx", "components/home/continue-watching.tsx"]) assert.doesNotMatch(source(card), /shareTitle|titleShareUrl/);
});

test('iOS context menu cards never reorder their trigger inside the native link', async () => {
  // Expo Router's NativeLinkPreviewView holds only the trigger as a subview.
  // Reordering it by zIndex later unmounts at a missing index and aborts.
  assert.equal(cardTriggerZIndex(true, 'ios', 2), undefined);
  assert.equal(cardTriggerZIndex(true, 'ios', 0), 1);
  assert.equal(cardTriggerZIndex(true, 'android', 2), 1);
  assert.equal(cardTriggerZIndex(false, 'android', 2), undefined);
  const { readFileSync } = await import('node:fs');
  for (const card of ['components/media/media-card.tsx', 'components/home/continue-watching.tsx']) {
    const source = readFileSync(new URL(`../${card}`, import.meta.url), 'utf8');
    assert.match(source, /zIndex: cardTriggerZIndex\(zoomLayer\.raised, Platform\.OS, actions\.length\)/);
    assert.doesNotMatch(source, /zIndex: zoomLayer\.raised \?/);
  }
});

test('card rails size their cards from a deferred viewport after a rotation', async () => {
  const { readFileSync } = await import('node:fs');
  const source = file => readFileSync(new URL(`../${file}`, import.meta.url), 'utf8');
  const viewport = source('lib/use-rail-viewport.ts');
  for (const value of ['width', 'fontScale', 'left', 'right']) assert.match(viewport, new RegExp(`${value}: useDeferredValue\\(${value}\\)`));
  // The screen layout commits first. The cards render after it in the background.
  for (const rail of ['components/media/media-section.tsx', 'components/home/continue-watching.tsx', 'components/details/related-title-sections.tsx', 'components/details/episode-rail.tsx']) {
    const code = source(rail);
    assert.match(code, /= useRailViewport\(\);/);
    assert.doesNotMatch(code, /useWindowDimensions|useSafeAreaInsets/);
  }
});
