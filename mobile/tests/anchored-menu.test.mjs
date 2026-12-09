import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { anchoredMenuAnchorInOverlay, anchoredMenuLayout } from '../lib/anchored-menu.ts';

const phone = { left: 0, right: 0, top: 62, bottom: 34 };
const tablet = { left: 0, right: 0, top: 24, bottom: 20 };

test('a short menu opens directly below the season heading', () => {
  const layout = anchoredMenuLayout(402, 874, phone, { x: 16, y: 350, width: 110, height: 48 }, 2);
  assert.equal(layout.left, 16);
  assert.equal(layout.top, 402);
  assert.equal(layout.width, 280);
  assert.equal(layout.maxHeight, 148);
  assert.equal(layout.rowHeight, 64);
  assert.equal(layout.opensBelow, true);
  assert.equal(layout.scrollable, false);
});

test('Android uses a compact menu with full-sized touch targets and no overflow for two seasons', () => {
  const layout = anchoredMenuLayout(411, 915, { left: 0, right: 0, top: 24, bottom: 24 }, { x: 16, y: 400, width: 112, height: 48 }, 2, 1, false, 'android');
  assert.equal(layout.width, 240);
  assert.equal(layout.rowHeight, 48);
  assert.equal(layout.padding, 6);
  assert.equal(layout.maxHeight, 108);
  assert.equal(layout.top, 452);
  assert.equal(layout.scrollable, false);
  const long = anchoredMenuLayout(411, 915, { left: 0, right: 0, top: 24, bottom: 24 }, { x: 16, y: 400, width: 112, height: 48 }, 25, 2, false, 'android');
  assert.ok(long.rowHeight > 48);
  assert.equal(long.scrollable, true);
});

test('the anchor is translated from React surface coordinates to the local overlay origin', () => {
  const anchor = { x: 16, y: 400, width: 112, height: 48 };
  const modal = { x: -8, y: -24, width: 411, height: 915 };
  assert.deepEqual(anchoredMenuAnchorInOverlay(anchor, modal), { x: 24, y: 424, width: 112, height: 48 });
});

test('Android anchors below the live touch target even if the scroll measurement is stale', () => {
  const stale = { x: 16, y: 400, width: 112, height: 48 };
  const screen = { x: 0, y: 24, width: 411, height: 915 };
  const anchor = anchoredMenuAnchorInOverlay(stale, screen, { pageX: 46, pageY: 480, locationX: 30, locationY: 18 });
  assert.deepEqual(anchor, { x: 16, y: 438, width: 112, height: 48 });
  const layout = anchoredMenuLayout(screen.width, screen.height, { left: 0, right: 0, top: 24, bottom: 24 }, anchor, 2, 1, false, 'android');
  assert.equal(layout.top, 490);
  assert.ok(layout.top > anchor.y + anchor.height);
  assert.deepEqual(anchoredMenuAnchorInOverlay(stale, screen, { pageX: 0, pageY: 0, locationX: 0, locationY: 0 }), { x: 16, y: 376, width: 112, height: 48 });
});

test('the menu opens above a heading near the bottom of the window', () => {
  const layout = anchoredMenuLayout(402, 874, phone, { x: 16, y: 690, width: 110, height: 48 }, 6);
  assert.equal(layout.top + layout.maxHeight, 686);
  assert.equal(layout.maxHeight, 404);
  assert.equal(layout.opensBelow, false);
});

test('a compact speed menu centers above the circular trigger when all rates fit', () => {
  const anchor = { x: 810, y: 400, width: 48, height: 48 };
  const layout = anchoredMenuLayout(1000, 510, tablet, anchor, 7, 1, false, 'android', 'compact');
  assert.equal(layout.width, 144);
  assert.equal(layout.left + layout.width / 2, anchor.x + anchor.width / 2);
  assert.equal(layout.anchorCenterX, 72);
  assert.equal(layout.maxHeight, 344);
  assert.equal(layout.rowHeight, 48);
  assert.equal(layout.top + layout.maxHeight, anchor.y - 4);
  assert.equal(layout.opensBelow, false);
  assert.equal(layout.scrollable, false);
});

test('a compact speed menu shifts minimally toward the safe window edge to reveal all seven rates', () => {
  const insets = { left: 56, right: 0, top: 24, bottom: 24 };
  const anchor = { x: 837, y: 333, width: 48, height: 48 };
  const layout = anchoredMenuLayout(1000, 449, insets, anchor, 7, 1, false, 'android', 'compact');
  assert.equal(layout.width, 144);
  assert.equal(layout.top, insets.top + 8);
  assert.equal(layout.maxHeight, 7 * layout.rowHeight + 2 * layout.padding);
  assert.ok(layout.top + layout.maxHeight <= 449 - insets.bottom - 8);
  assert.ok(layout.top + layout.maxHeight > anchor.y - 4, 'overlap only because all rates do not fit above');
  assert.equal(layout.scrollable, false);
});

test('a compact speed menu scrolls at larger text sizes on short screens, without lowering touch targets', () => {
  const insets = { left: 40, right: 20, top: 24, bottom: 24 };
  const anchor = { x: 800, y: 244, width: 48, height: 48 };
  const layout = anchoredMenuLayout(880, 340, insets, anchor, 7, 2, false, 'android', 'compact');
  assert.equal(layout.width, 240);
  assert.ok(layout.left + layout.width <= 880 - insets.right - 8);
  assert.ok(layout.top >= insets.top + 8);
  assert.equal(layout.top + layout.maxHeight, anchor.y - 4);
  assert.ok(layout.rowHeight >= 48);
  assert.equal(layout.scrollable, true);
  assert.deepEqual(layout, anchoredMenuLayout(880, 340, insets, anchor, 7, 2, true, 'android', 'compact'));
});

test('a compact speed menu opens below its anchor if that side has room', () => {
  const anchor = { x: 100, y: 100, width: 48, height: 48 };
  const layout = anchoredMenuLayout(390, 800, phone, anchor, 7, 1, false, 'ios', 'compact');
  assert.equal(layout.opensBelow, true);
  assert.equal(layout.top, anchor.y + anchor.height + 4);
  assert.equal(layout.scrollable, false);
  assert.equal(layout.rowHeight, 48);
});

test('a long season list stays scrollable within safe bounds at large text sizes', () => {
  for (const [width, height, insets] of [[320, 600, phone], [1024, 768, tablet], [768, 420, tablet]]) {
    const layout = anchoredMenuLayout(width, height, insets, { x: width - 130, y: height / 2, width: 110, height: 48 }, 30, 2);
    assert.ok(layout.left >= insets.left + 8);
    assert.ok(layout.left + layout.width <= width - insets.right - 8);
    assert.ok(layout.top >= insets.top + 8);
    assert.ok(layout.top + layout.maxHeight <= height - insets.bottom - 8);
    assert.ok(layout.maxHeight < 30 * layout.rowHeight);
    assert.ok(layout.rowHeight > 64);
  }
});

test('right-to-left menus align with the right edge of the heading', () => {
  const layout = anchoredMenuLayout(1024, 768, tablet, { x: 800, y: 300, width: 110, height: 48 }, 2, 1, true);
  assert.equal(layout.left + layout.width, 910);
});

test('the episode rail uses an anchored selector only when there is a choice', () => {
  const menu = readFileSync(new URL('../components/ui/anchored-menu.tsx', import.meta.url), 'utf8');
  const season = readFileSync(new URL('../components/details/season-menu.tsx', import.meta.url), 'utf8');
  const rail = readFileSync(new URL('../components/details/episode-rail.tsx', import.meta.url), 'utf8');
  assert.match(rail, /<SeasonMenu seasons=/);
  assert.doesNotMatch(rail, /BottomSheetModal|FloatingSheet/);
  assert.match(season, /<AnchoredMenu[\s\S]*options=\{seasons\.map\(row => \(\{ value: row\.number, label: row\.name \}\)\)\}/);
  assert.match(season, /value=\{season\} onValueChange=\{onSeason\}/);
  assert.match(season, /staticWhenSingle/);
  assert.match(season, /trigger: 'season-picker', heading: 'season-heading', menu: 'season-menu'/);
  assert.match(menu, /const canChoose = options\.length > \(staticWhenSingle \? 1 : 0\)/);
  assert.match(menu, /if \(!canChoose\) return[\s\S]*testID=\{testIDs\?\.heading\} role="heading"/);
  assert.match(menu, /as=\{ChevronsUpDown\} size=\{20\} strokeWidth=\{2\.25\}/);
  assert.match(menu, /checked: row\.value === value/);
  assert.match(menu, /<ScrollView/);
  assert.match(menu, /onRequestClose=\{close\}/);
});

test('the shared anchored menu also supports string-valued choices in the design system', () => {
  const menu = readFileSync(new URL('../components/ui/anchored-menu.tsx', import.meta.url), 'utf8');
  const preview = readFileSync(new URL('../app/design-system.tsx', import.meta.url), 'utf8');
  assert.match(menu, /AnchoredMenu<Value extends string \| number>/);
  assert.match(menu, /if \(row\.value !== value\) onValueChange\(row\.value\)/);
  assert.match(menu, /const portalName = useId\(\)/);
  assert.doesNotMatch(menu, /season-picker|Choose season|season-option/);
  assert.match(preview, /<AnchoredMenu options=\{\[\{ value: 'newest'/);
  assert.match(preview, /value=\{sort\} onValueChange=\{setSort\}/);
  assert.match(preview, /<PortalHost name=\{menuHost\.name\}/);
});

test('season trigger and options keep their row geometry in static Pressable styles', () => {
  const menu = readFileSync(new URL('../components/ui/anchored-menu.tsx', import.meta.url), 'utf8');
  // NativeWind merges inline style objects but drops Pressable style callbacks.
  assert.doesNotMatch(menu, /style=\{\(\{ pressed \}\)/);
  assert.match(menu, /style=\{styles\.heading\}/);
  assert.match(menu, /style=\{\[styles\.row, android && styles\.androidRow, \{ minHeight: layout\.rowHeight \}/);
  assert.match(menu, /heading: \{[^\n]*minHeight: 48[^\n]*flexDirection: 'row'[^\n]*alignItems: 'center'/);
  assert.match(menu, /row: \{[^\n]*flexDirection: 'row'[^\n]*alignItems: 'center'[^\n]*paddingHorizontal: 16/);
});

test('Android uses a smaller surface, highlighted choice and native ripple instead of an always-visible scrollbar', () => {
  const menu = readFileSync(new URL('../components/ui/anchored-menu.tsx', import.meta.url), 'utf8');
  assert.match(menu, /androidMenuRadius = 20/);
  assert.match(menu, /androidRowRadius = 14/);
  assert.match(menu, /androidMaterial: \{ borderRadius: androidMenuRadius/);
  assert.match(menu, /androidRow: \{ paddingHorizontal: 12, paddingVertical: 8, borderRadius: androidRowRadius/);
  assert.match(menu, /android && row\.value === value && \{ backgroundColor: androidSelectedFill \}/);
  assert.match(menu, /androidSelectedFill = appearance === 'dark' \? '#ffffff1a' : '#0000000f'/);
  assert.match(menu, /android_ripple=\{androidButtonRipple/);
  assert.match(menu, /showsVerticalScrollIndicator=\{\(!android \|\| compact\) && layout\.scrollable\}/);
  assert.match(menu, /overlayHost\.root\.current\?\.measure\(/);
});

test('Android uses a screen-local portal with the same clipped blur material as the drawers', () => {
  const menu = readFileSync(new URL('../components/ui/anchored-menu.tsx', import.meta.url), 'utf8');
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  assert.match(detail, /<PortalHost name=\{menuHost\.name\}/);
  assert.match(menu, /<Portal hostName=\{overlayHost\.name\}/);
  const material = readFileSync(new URL('../components/effects/android-blur-material.tsx', import.meta.url), 'utf8');
  const sheet = readFileSync(new URL('../components/ui/floating-sheet.tsx', import.meta.url), 'utf8');
  assert.match(menu, /<AndroidBlurMaterial blurTarget=\{overlayHost\.blurTarget\} appearance=\{appearance\} style=\{styles\.androidBlur\} \/>/);
  assert.match(sheet, /<AndroidBlurMaterial blurTarget=\{blurTarget\}/);
  assert.match(material, /blurMethod="dimezisBlurViewSdk31Plus" tint=\{appearance\} intensity=\{45\}/);
  assert.match(material, /appearance === 'dark' \? '#171717cc' : '#ffffffcc'/);
  assert.match(material, /Number\(Platform\.Version\) >= 31/);
  assert.match(menu, /androidBlur: \{[^\n]*borderRadius: androidMenuRadius, overflow: 'hidden'/);
  assert.match(menu, /BackHandler\.addEventListener\('hardwareBackPress'/);
  assert.match(menu, /onVisibilityChange\(false\)/);
});

test('the speed menu opts into compact geometry and measures the fixed trigger slot', () => {
  const speed = readFileSync(new URL('../components/playback/player-speed-menu.tsx', import.meta.url), 'utf8');
  const menu = readFileSync(new URL('../components/ui/anchored-menu.tsx', import.meta.url), 'utf8');
  assert.match(speed, /variant="compact"/);
  assert.match(menu, /compact \? undefined : touch/);
  assert.match(menu, /persistentScrollbar=\{android && compact && layout\.scrollable\}/);
  assert.match(menu, /compactOverlay: \{ zIndex: 50 \}/);
});

test('an Android native modal can dismiss an open anchored menu before closing the player', () => {
  const menu = readFileSync(new URL('../components/ui/anchored-menu.tsx', import.meta.url), 'utf8');
  assert.match(menu, /if \(!dismissMenu\.current\) return false;\s*dismissMenu\.current\(\);\s*return true/);
  assert.match(menu, /const unregisterDismiss = registerDismiss\?\.\(close\)/);
  assert.match(menu, /unregisterDismiss\?\.\(\)/);
  assert.match(menu, /if \(dismissMenu\.current === close\) dismissMenu\.current = null/);
});

test('the menu animates from its anchored edge and keeps the modal open until dismissal completes', () => {
  const menu = readFileSync(new URL('../components/ui/anchored-menu.tsx', import.meta.url), 'utf8');
  assert.match(menu, /onShow=\{animateOpen\}/);
  assert.match(menu, /withTiming\(1, \{ duration: 190/);
  assert.match(menu, /withTiming\(0, \{ duration: 130/);
  assert.match(menu, /if \(finished\) scheduleOnRN\(finishClose\)/);
  // Numeric form: the string parser rejects a fractional pixel center.
  assert.match(menu, /transformOrigin: \[compact \? layout\.anchorCenterX : I18nManager\.isRTL \? '100%' : 0, layout\.opensBelow \? 0 : '100%', 0\]/);
  assert.match(menu, /scale: reduceMotion \? 1 :/);
});

test('native glass resolves before presentation and animates independently of the menu content', () => {
  const menu = readFileSync(new URL('../components/ui/anchored-menu.tsx', import.meta.url), 'utf8');
  assert.match(menu, /const glassAvailable = useLiquidGlassSurfaceAvailable\(\)/);
  assert.match(menu, /setGlassAtOpen\(glassAvailable\)/);
  assert.match(menu, /const nativeGlass = glassAtOpen && glassAvailable/);
  assert.match(menu, /<View testID=\{testIDs\?\.menu\}[\s\S]*<GlassView[^>]*glassEffectStyle=\{\{ style: glassShown \? 'regular' : 'none', animate: !reduceMotion,[\s\S]*?\/>\}\s*<Animated.View/);
  assert.doesNotMatch(menu, /<Animated.View testID=\{testIDs\?\.menu\}/);
});


test('season selection uses the iOS native action menu and preserves the Android anchored menu', () => {
  const season = readFileSync(new URL('../components/details/season-menu.tsx', import.meta.url), 'utf8');
  const pkg = JSON.parse(readFileSync(new URL('../package.json', import.meta.url), 'utf8'));
  assert.equal(pkg.dependencies['@expo/ui'], '~56.0.26');
  assert.match(season, /requireOptionalNativeModule\('ExpoUI'\)/);
  assert.match(season, /nativeUIAvailable && Platform.OS === 'ios'\s*\? require\('@expo\/ui\/swift-ui'\)/);
  assert.match(season, /const nativeUIAvailable = Platform.OS === 'ios' && !!requireOptionalNativeModule\('ExpoUI'\)/);
  assert.doesNotMatch(season, /@expo\/ui\/community\/menu|androidMenu|androidOpen/);
  assert.match(season, /seasons.length > 1 && swiftUI && swiftModifiers/);
  assert.match(season, /<Menu testID="season-picker"/);
  assert.match(season, /menuOrder\('fixed'\)/);
  assert.match(season, /<HStack alignment="center" spacing=\{4\}/);
  assert.match(season, /<NativeImage systemName="chevron.up.chevron.down"/);
  assert.doesNotMatch(season, /RNHostView|systemImage=.*checkmark/);
  // The matchContents host is 0x0 until SwiftUI measures. Reserve the row and
  // hide the label until then so it never draws offset or moves the rail.
  assert.match(season, /const SEASON_LABEL_HEIGHT = 48;/);
  assert.match(season, /host: \{ alignSelf: 'flex-start', maxWidth: '100%', minHeight: SEASON_LABEL_HEIGHT \}/);
  assert.match(season, /onLayoutContent=\{\(\{ nativeEvent \}\) => \{ if \(nativeEvent\.width > 0 && nativeEvent\.height > 0\) setMeasured\(true\); \}\}/);
  assert.match(season, /style=\{\[styles\.host, !measured && styles\.unmeasured\]\}/);
  assert.match(season, /frame\(\{ minHeight: SEASON_LABEL_HEIGHT \}\)/);
  assert.match(season, /onPress=\{\(\) => choose\(row.number\)\}/);
  assert.doesNotMatch(season, /<Popover|<Picker/);
  assert.match(season, /if \(value !== season\) onSeason\(value\)/);
  assert.match(season, /return <AnchoredMenu/);
});

test('a page scroll closes the open Android season menu, as on iOS', () => {
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  assert.match(detail, /dismissMenuOnScroll = menuHost\.isOpen \? \(\) => \{ menuHost\.dismiss\(\); \} : undefined/);
  assert.match(detail, /onScrollBeginDrag=\{dismissMenuOnScroll\}/);
});

test('Android drawers blur the screen behind them and own their keyboard lift', () => {
  const sheet = readFileSync(new URL('../components/ui/floating-sheet.tsx', import.meta.url), 'utf8');
  const home = readFileSync(new URL('../components/home/home-sign-in.tsx', import.meta.url), 'utf8');
  const tabs = readFileSync(new URL('../components/navigation/floating-tab-bar.tsx', import.meta.url), 'utf8');
  assert.match(tabs, /<TabScreensBlurTarget\.Provider value=\{blurTarget\}>/);
  assert.match(home, /useContext\(TabScreensBlurTarget\)/);
  assert.match(home, /blurTarget=\{blurTarget\}/);
  // Gorhom ignores the keyboard in resize mode; FloatingSheet reads every event.
  assert.match(sheet, /android_keyboardInputMode=\{android && keyboardClearance > 0 \? 'adjustResize'/);
  assert.match(sheet, /Keyboard\.addListener\('keyboardDidShow', show\)/);
  assert.match(sheet, /Keyboard\.addListener\('keyboardDidHide', \(\) => move\(0\)\)/);
  assert.match(sheet, /androidKeyboardHeight\(event\) \+ amount - bottomInset/);
  assert.match(sheet, /keyboardClearance > 0 && !android && <SheetKeyboardClearance/);
});
