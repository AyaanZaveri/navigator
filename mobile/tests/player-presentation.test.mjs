import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import {
  activeChapterIndex,
  buildPlayerMetadata,
  clampSeekTime,
  doubleTapSeekZone,
  formatEndTime,
  formatPlayerMetadataLine,
  formatPlayerClock,
  formatRemainingTime,
  formatTrackDisplay,
  nextVideoFitMode,
  PLAYER_TIME_GAP,
  playerLayoutMetrics,
  PLAYER_SAFE_AREA_SETTLE_MS,
  playerSafeAreaUpdate,
  playerTimeColumnWidths,
  scrubTooltipOffset,
  scrubPreviewSize,
  seekByDelta,
  shouldAutoHideControls,
  timelineChapterMarks,
  timelineChapterSegment,
} from '../lib/player-presentation.ts';

test('video framing cycles through Fit, Fill, and Stretch', () => {
  assert.equal(nextVideoFitMode('contain'), 'cover');
  assert.equal(nextVideoFitMode('cover'), 'fill');
  assert.equal(nextVideoFitMode('fill'), 'contain');
});

test('seek clamping and delta seek stay inside valid playback bounds', () => {
  assert.equal(clampSeekTime(-5, 120), 0);
  assert.equal(clampSeekTime(150, 120), 119.9);
  assert.equal(clampSeekTime(40, 0), null);
  assert.equal(seekByDelta(25, -10, 120), 15);
  assert.equal(seekByDelta(5, -10, 120), 0);
  assert.equal(seekByDelta(115, 10, 120), 119.9);
  assert.equal(seekByDelta(NaN, 10, 120), null);
});

test('remaining time and end time handle hours, rates, and invalid durations', () => {
  assert.equal(formatRemainingTime(65, 185), '-2:00');
  assert.equal(formatRemainingTime(60, 3725), '-1:01:05');
  assert.equal(formatRemainingTime(3000, 3725), '-0:12:05', 'remaining time keeps the hour field in the last hour');
  assert.equal(formatRemainingTime(10, 0), '-0:00');

  const base = Date.UTC(2026, 10, 29, 20, 0, 0);
  const endNormal = formatEndTime(0, 3600, base, 1);
  const endFast = formatEndTime(0, 3600, base, 2);
  assert.ok(endNormal && endNormal.startsWith('Ends at '));
  assert.ok(endFast && endFast.startsWith('Ends at '));
  assert.notEqual(endNormal, endFast);
  assert.equal(formatEndTime(0, 0, base, 1), null);
  assert.equal(formatEndTime(-1, 100, base, 1), null);
});

test('active chapter tracks the latest chapter at or before playback time', () => {
  const chapters = [
    { title: 'Cold open', time: 0 },
    { title: 'Act 1', time: 120 },
    { title: 'Credits', time: 2400 },
  ];
  assert.equal(activeChapterIndex([], 10), -1);
  assert.equal(activeChapterIndex(chapters, 0), 0);
  assert.equal(activeChapterIndex(chapters, 119), 0);
  assert.equal(activeChapterIndex(chapters, 120), 1);
  assert.equal(activeChapterIndex(chapters, 2500), 2);
});

test('controls auto-hide only during uninterrupted active playback', () => {
  const playing = {
    firstFrame: true,
    isPlaying: true,
    ended: false,
    failed: false,
    isBuffering: false,
    isScrubbing: false,
    hasOpenPanel: false,
    isSpeedBoost: false,
  };
  assert.equal(shouldAutoHideControls(playing), true);
  assert.equal(shouldAutoHideControls({ ...playing, firstFrame: false }), false);
  assert.equal(shouldAutoHideControls({ ...playing, isPlaying: false }), false);
  assert.equal(shouldAutoHideControls({ ...playing, ended: true }), false);
  assert.equal(shouldAutoHideControls({ ...playing, failed: true }), false);
  assert.equal(shouldAutoHideControls({ ...playing, isBuffering: true }), false);
  assert.equal(shouldAutoHideControls({ ...playing, isScrubbing: true }), false);
  assert.equal(shouldAutoHideControls({ ...playing, hasOpenPanel: true }), false);
  assert.equal(shouldAutoHideControls({ ...playing, isSpeedBoost: true }), false);
});

test('double-tap zones separate left rewind, center toggle, and right fast-forward', () => {
  assert.equal(doubleTapSeekZone(80, 400), 'backward');
  assert.equal(doubleTapSeekZone(200, 400), 'center');
  assert.equal(doubleTapSeekZone(340, 400), 'forward');
  assert.equal(doubleTapSeekZone(10, 0), 'center');
});

test('seek preview fits the actual frame and available space', () => {
  assert.deepEqual(scrubPreviewSize(1000, 800, 16, 9), { width: 320, height: 180 });
  assert.deepEqual(scrubPreviewSize(1000, 800, 4, 3), { width: 320, height: 240 });
  assert.deepEqual(scrubPreviewSize(600, 360, 4, 3), { width: 160, height: 120 });
  assert.deepEqual(scrubPreviewSize(100, 800, 2, 1), { width: 100, height: 50 });
});

test('scrub tooltip clamps cleanly within the timeline edges', () => {
  assert.equal(scrubTooltipOffset(0, 300, 120), 0);
  assert.equal(scrubTooltipOffset(0.5, 300, 120), 90);
  assert.equal(scrubTooltipOffset(1, 300, 120), 180);
  assert.equal(scrubTooltipOffset(0.5, 0, 120), 0);
});

test('track labels format primary titles and technical details without duplication', () => {
  assert.deepEqual(
    formatTrackDisplay({ name: 'English', language: 'en', codec: 'eac3' }, 0),
    { label: 'English', detail: 'EN · EAC3' },
  );
  assert.deepEqual(
    formatTrackDisplay({ name: 'en', language: 'en', codec: 'aac' }, 1),
    { label: 'en', detail: 'AAC' },
  );
  assert.deepEqual(formatTrackDisplay({}, 2), { label: 'Track 3', detail: undefined });
});

test('player metadata prioritizes the movie or show name and keeps episode details secondary', () => {
  const movie = buildPlayerMetadata({
    title: 'Dune: Part Two',
    releaseYear: 2024,
    artwork: 'https://example.org/bg.jpg',
    logo: 'https://example.org/logo.png',
  });
  assert.equal(movie.title, 'Dune: Part Two');
  assert.equal(formatPlayerMetadataLine(movie), '2024');

  const episode = buildPlayerMetadata({
    title: 'Severance',
    episodeTitle: 'Good News About Hell',
    episodeCode: 'S1 E1',
    artwork: 'https://example.org/still.jpg',
  });
  assert.equal(episode.title, 'Severance');
  assert.equal(formatPlayerMetadataLine(episode), 'S1 E1 · Good News About Hell');

  const unnamedEpisode = buildPlayerMetadata({
    title: 'Severance',
    episodeCode: 'S1 E2',
  });
  assert.equal(unnamedEpisode.title, 'Severance');
  assert.equal(formatPlayerMetadataLine(unnamedEpisode), 'S1 E2');
  assert.equal(formatPlayerMetadataLine(buildPlayerMetadata({
    title: 'Severance', episodeTitle: 'Severance', episodeCode: 'S1 E2',
  })), 'S1 E2');
});

test('responsive layout adapts compact portrait phones, landscape phones, and tablets', () => {
  const phonePortrait = playerLayoutMetrics(393, 852, { top: 59, bottom: 34, left: 0, right: 0 }, 1);
  assert.equal(phonePortrait.landscape, false);
  assert.equal(phonePortrait.tablet, false);
  assert.equal(phonePortrait.inlineSideTimes, false);
  assert.equal(phonePortrait.gutter, 16);
  assert.equal(phonePortrait.stackTitleAndTools, false, 'the title stays beside the utility circles, just above the bar');
  assert.equal(playerLayoutMetrics(320, 568, { top: 20, bottom: 0, left: 0, right: 0 }, 1).stackTitleAndTools, true);
  assert.equal(playerLayoutMetrics(393, 852, { top: 59, bottom: 34, left: 0, right: 0 }, 1.5).stackTitleAndTools, true);

  const phoneLandscape = playerLayoutMetrics(852, 393, { top: 0, bottom: 21, left: 59, right: 59 }, 1);
  assert.equal(phoneLandscape.landscape, true);
  assert.equal(phoneLandscape.inlineSideTimes, true);
  assert.equal(phoneLandscape.gutter, 32);
  assert.equal(phoneLandscape.leftInset, 59);
  assert.equal(phoneLandscape.rightInset, 59);
  assert.equal(phoneLandscape.stackTitleAndTools, false);
  assert.ok(phoneLandscape.seekButtonSize < phoneLandscape.playButtonSize);
  assert.ok(phoneLandscape.chromeButtonSize <= 36, 'utility circles stay compact, as in Apple TV');

  // A one-sided Android display cutout must not shift the timeline off center.
  const cutoutLandscape = playerLayoutMetrics(1000, 449, { top: 0, bottom: 24, left: 67, right: 0 }, 1);
  assert.equal(cutoutLandscape.leftInset, 67);
  assert.equal(cutoutLandscape.rightInset, 67);
  assert.equal(cutoutLandscape.drawerTopInset, 8);
  assert.equal(cutoutLandscape.drawerBottomInset, 24);
  assert.equal(cutoutLandscape.drawerRightInset, 8);
  assert.equal(cutoutLandscape.drawerTrailingRadius, 24, 'Android keeps the standard drawer radius');
  assert.equal(cutoutLandscape.drawerWidth, 320);

  // iOS reports the island inset on both sides in landscape. The drawer hugs
  // the trailing edge unless the island is there, and follows the display curve.
  const ios = { platform: 'ios' };
  const islandLeft = playerLayoutMetrics(852, 393, { top: 0, bottom: 21, left: 59, right: 59 }, 1, { ...ios, sensorHousing: 'left' });
  assert.equal(islandLeft.drawerTopInset, 8);
  assert.equal(islandLeft.drawerBottomInset, 8, 'the bottom margin matches the top margin');
  assert.equal(islandLeft.drawerRightInset, 8);
  assert.equal(islandLeft.drawerTrailingRadius, 47, '55-point display corner minus the 8-point margin');
  assert.equal(islandLeft.rightInset, 59, 'the player chrome keeps its symmetric margins');
  const unknownSide = playerLayoutMetrics(852, 393, { top: 0, bottom: 21, left: 59, right: 59 }, 1, ios);
  assert.equal(unknownSide.drawerRightInset, 8, 'forced landscape puts the island on the left');
  const islandRight = playerLayoutMetrics(852, 393, { top: 0, bottom: 21, left: 59, right: 59 }, 1, { ...ios, sensorHousing: 'right' });
  assert.equal(islandRight.drawerRightInset, 59);
  assert.equal(islandRight.drawerTrailingRadius, 24);
  const proMax = playerLayoutMetrics(956, 440, { top: 0, bottom: 21, left: 62, right: 62 }, 1, ios);
  assert.equal(proMax.drawerTrailingRadius, 54);
  const iPadLandscape = playerLayoutMetrics(1194, 834, { top: 24, bottom: 20, left: 0, right: 0 }, 1, ios);
  assert.equal(iPadLandscape.drawerBottomInset, 20, 'iPad keeps its home indicator safe area');
  const iosPortrait = playerLayoutMetrics(393, 852, { top: 59, bottom: 34, left: 0, right: 0 }, 1, ios);
  assert.equal(iosPortrait.drawerRightInset, 8);
  assert.equal(iosPortrait.drawerTrailingRadius, 24, 'below the status bar the drawer is not in a display corner');
  const reversedCutout = playerLayoutMetrics(1000, 449, { top: 0, bottom: 24, left: 0, right: 67 }, 1);
  assert.equal(reversedCutout.leftInset, cutoutLandscape.leftInset);
  assert.equal(reversedCutout.rightInset, cutoutLandscape.rightInset);
  assert.equal(reversedCutout.drawerRightInset, 67);

  // The transport cluster fits a compact portrait phone with room to spare.
  const portraitTransport = phonePortrait.seekButtonSize * 2 + phonePortrait.playButtonSize + phonePortrait.transportGap * 2;
  assert.ok(portraitTransport <= 393 - phonePortrait.leftInset - phonePortrait.rightInset);
  const compact = playerLayoutMetrics(280, 640, { top: 0, bottom: 0, left: 0, right: 0 });
  assert.ok(compact.seekButtonSize * 2 + compact.playButtonSize + compact.transportGap * 2 <= 280 - compact.leftInset - compact.rightInset);
  assert.ok(compact.drawerWidth <= 280 - 16);
  assert.equal(phoneLandscape.bottomPadding, 29, 'landscape controls clear the iOS home indicator safe area');
  assert.equal(cutoutLandscape.bottomPadding, 32, 'landscape controls clear the Android gesture bar inset');
  const immersiveAndroidLandscape = playerLayoutMetrics(915, 412, { top: 0, bottom: 0, left: 48, right: 0 }, 1);
  assert.equal(immersiveAndroidLandscape.bottomPadding, 24, 'immersive landscape controls keep a 24dp floor above the bottom edge');
  assert.equal(phonePortrait.bottomPadding, 46, 'portrait controls clear the bottom safe area');
  assert.equal(compact.bottomPadding, 24, 'portrait controls without a bottom inset keep a 24pt floor');

  const ipadLandscape = playerLayoutMetrics(1194, 834, { top: 24, bottom: 20, left: 0, right: 0 }, 1);
  assert.equal(ipadLandscape.tablet, true);
  assert.equal(ipadLandscape.gutter, 40);
  assert.equal(ipadLandscape.titleFontSize, 26);
  assert.equal(ipadLandscape.inlineSideTimes, true);
  assert.equal(ipadLandscape.bottomPadding, 32, 'tablet controls clear the bottom safe area with wide-window breathing room');

  const largeText = playerLayoutMetrics(852, 393, { top: 0, bottom: 21, left: 59, right: 59 }, 1.5);
  assert.equal(largeText.inlineSideTimes, false);
});

test('time labels keep the duration shape for the whole video', () => {
  assert.equal(formatPlayerClock(98, 185), '1:38');
  assert.equal(formatPlayerClock(98, 2700), '01:38');
  assert.equal(formatPlayerClock(98, 6814), '0:01:38');
  assert.equal(formatPlayerClock(6814, 6814), '1:53:34');
  assert.equal(formatPlayerClock(98, 36000), '00:01:38');
  assert.equal(formatPlayerClock(98, 0), '1:38', 'an unknown duration falls back to the plain shape');
  assert.equal(formatPlayerClock(4000, 185), '1:06:40', 'a position past a stale duration keeps every field');
});

test('timeline columns fit their own labels so both sit the same distance from the track', () => {
  assert.deepEqual(playerTimeColumnWidths(185, 1), { elapsed: 31, trailing: 37 });
  assert.deepEqual(playerTimeColumnWidths(6814, 1), { elapsed: 51, trailing: 57 });
  assert.deepEqual(playerTimeColumnWidths(6814, 1.25), { elapsed: 64, trailing: 71 });
  assert.ok(playerTimeColumnWidths(360000, 1).elapsed > playerTimeColumnWidths(6814, 1).elapsed);

  // Every label in a column has one character count and tabular digits, so
  // the space between each label and the track stays constant.
  for (const duration of [185, 2700, 6814]) {
    const widths = playerTimeColumnWidths(duration, 1);
    assert.equal(formatPlayerClock(0, duration).length, formatPlayerClock(duration, duration).length);
    assert.equal(formatRemainingTime(0, duration).length, formatRemainingTime(duration - 1, duration).length);
    assert.ok(widths.trailing > widths.elapsed, 'the trailing column also holds the minus sign');
  }
  assert.equal(PLAYER_TIME_GAP, 8);
});

test('player uses iOS Liquid Glass and inexpensive Android chrome, landscape launch, native speed menu, right drawer, and Maestro testIDs', () => {
  const chromeButton = readFileSync(new URL('../components/playback/player-chrome-button.tsx', import.meta.url), 'utf8');
  const drawer = readFileSync(new URL('../components/playback/player-drawer.tsx', import.meta.url), 'utf8');
  const speedMenu = readFileSync(new URL('../components/playback/player-speed-menu.tsx', import.meta.url), 'utf8');
  const timeline = readFileSync(new URL('../components/playback/player-timeline.tsx', import.meta.url), 'utf8');
  const overlay = readFileSync(new URL('../components/playback/player-overlay.tsx', import.meta.url), 'utf8');
  const icons = readFileSync(new URL('../components/playback/player-icons.tsx', import.meta.url), 'utf8');
  const catalog = readFileSync(new URL('../components/playback/catalog-player.tsx', import.meta.url), 'utf8');

  assert.match(chromeButton, /GlassContainer/);
  assert.match(chromeButton, /style:\s*visible\s*\?\s*'clear'\s*:\s*'none'/);
  assert.match(chromeButton, /isInteractive=\{!inert\}/);
  assert.match(chromeButton, /androidButtonRipple/);
  assert.doesNotMatch(chromeButton, /BlurView|blurTarget|blurActive/, 'Do not sample moving video for each control on Android');
  assert.match(chromeButton, /borderWidth:\s*0/);

  assert.match(drawer, /style:\s*glassShown\s*\?\s*'regular'\s*:\s*'none'/);
  // The glass mounts as regular with the drawer. A later switch from none
  // waits for the JS thread, so the drawer slid in clear.
  assert.match(drawer, /const \[glassShown, setGlassShown\] = useState\(true\);/);
  assert.doesNotMatch(drawer, /setGlassShown\(true\)/);
  assert.doesNotMatch(drawer, /BlurView|blurTarget/, 'Drawer uses a static dark material over video');
  assert.match(drawer, /Gesture\.Pan\(\)/);
  assert.doesNotMatch(drawer, /style=\{\(\{\s*pressed\s*\}\)/, 'drawer rows keep static Pressable styles');
  assert.match(drawer, /playback-audio-select-first/);
  assert.match(drawer, /playback-audio-active/);
  assert.match(drawer, /playback-subtitle-off/);
  assert.match(drawer, /playback-subtitle-select-first/);
  assert.match(drawer, /playback-subtitle-active/);

  assert.match(speedMenu, /@expo\/ui\/swift-ui/);
  assert.match(speedMenu, /AnchoredMenu/);
  assert.match(speedMenu, /blurEnabled=\{false\}/);
  assert.doesNotMatch(speedMenu, /Normal/);

  assert.match(timeline, /catalog-player-timeline/);
  assert.match(timeline, /catalog-player-scrub-preview/);
  assert.match(timeline, /catalog-player-scrub-thumbnail-verified/);
  const scrubPreview = readFileSync(new URL('../lib/scrub-preview.ts', import.meta.url), 'utf8');
  assert.match(timeline, /createScrubPreview/);
  assert.match(scrubPreview, /createPlaybackPreviewPipeline/);
  assert.match(scrubPreview, /onScrubFrame/);
  assert.doesNotMatch(timeline, /GlassView|tooltipFallback|tooltipTime|tooltipChapter|tooltipPendingTint/);
  assert.match(timeline, /contentFit="contain"/);
  assert.match(timeline, /scrubbing && extractThumbnail && trackWidth > 0/);
  assert.match(timeline, /previewOutline: \{[\s\S]*?borderWidth: StyleSheet.hairlineWidth/);
  assert.match(scrubPreview, /selectNearbyScrubPreview/);
  assert.match(timeline, /backgroundColor: 'rgba\(180, 180, 180, 0.24\)'/);
  assert.match(timeline, /transition=\{0\}/);
  assert.match(timeline, /bottom: PREVIEW_BOTTOM/);
  assert.match(timeline, /onBegin/);
  assert.doesNotMatch(timeline, /styles\.thumb/);

  assert.match(icons, /contain:\s*Scan/);
  assert.match(icons, /cover:\s*Crop/);
  assert.match(icons, /fill:\s*MoveHorizontal/);
  assert.match(icons, /key=\{`fit-\$\{mode\}`\}/);
  assert.match(icons, /Seek10Icon/);
  assert.match(icons, /viewBox="0 0 24 24"/);
  assert.doesNotMatch(icons, /RotateCcw|RotateCw/, 'seek glyphs are custom Lucide-grid paths');

  assert.doesNotMatch(overlay, /BlurTargetView|blurTarget|blurActive/);
  assert.match(overlay, /PlayerSpeedMenu/);
  assert.match(overlay, /PlayerDrawer/);
  assert.match(overlay, /catalog-player-engine-aether/);
  assert.match(overlay, /catalog-player-first-frame/);
  assert.match(overlay, /catalog-player-progress/);
  assert.match(overlay, /catalog-player-toggle/);
  assert.match(overlay, /catalog-player-close/);
  assert.match(overlay, /<Icon as=\{X\}/, 'the full-screen player closes with an X, not a Back chevron');
  assert.doesNotMatch(overlay, /ChevronLeft/);
  assert.match(overlay, /<PlayerElapsedTime[^>]*width=\{timeColumns.elapsed\}/);
  assert.match(overlay, /width !== undefined && \{ width, textAlign: 'left' \}/);
  assert.match(overlay, /width=\{layout.inlineSideTimes \? timeColumns.trailing : undefined\}/);
  assert.match(overlay, /width !== undefined && \{ width, alignItems: 'flex-end' \}/);
  assert.match(overlay, /<Icon as=\{FastForward\}[^>]*fill="#ffffff"/);
  assert.match(overlay, /catalog-player-error/);
  assert.match(overlay, /<PlayerSubtitleText/);
  assert.equal([...overlay.matchAll(/style=\{styles\.metadataText\}>\{metadataLine\}<\/Text>\s*\)\}\s*<Text[\s\S]*?\{metadata\.title\}/g)].length, 1,
    'secondary details appear above the primary title only during playback');
  assert.match(overlay, /accessibilityLabel="Audio & subtitles"/);
  assert.match(overlay, /centerTransportLayer/);
  assert.match(overlay, /aboveTimelineRow/);

  assert.match(catalog, /GestureHandlerRootView/);
  assert.match(catalog, /if \(!playerBackHandler.current\?\.\(\)\) handleClose\(\)/);
  assert.match(catalog, /BackHandler.addEventListener/);
  assert.match(catalog, /useAndroidBackPreviewBlocked\(true\)/);
  assert.doesNotMatch(catalog, /<Modal\b/);
  assert.match(overlay, /if \(menuHost.dismiss\(\)\) return true/);
  assert.match(catalog, /GlassAvailabilityProvider/);
  assert.match(catalog, /nativeControls=\{false\}/);
  assert.match(catalog, /surfaceType="surfaceView"/);
  // Pressing Play turns to landscape at once. iOS asks in the first layout pass.
  assert.match(catalog, /setOptions\?\.\(\{ gestureEnabled: false, autoHideHomeIndicator: true, orientation: 'landscape' \}\)/);
  assert.match(catalog, /useState\(Platform.OS !== 'android'\);\n\s*const \[rotationBackgroundReady/);
  assert.match(catalog, /if \(rotationBackgroundReady && !closing\) setRotationRequested\(true\)/);
  // The light artwork cover shows at once. Starting the video engine holds the
  // main thread, so playback mounts only after the window has turned.
  assert.match(catalog, /\{!playbackReady && !closing && \(\s*<View style=\{StyleSheet.absoluteFill\}>\s*<PlayerLoadingArtwork metadata=\{resolvedMetadata\} visible still \/>/);
  assert.match(catalog, /\{playbackReady && !closing && \(\s*<GlassAvailabilityProvider>/);
  assert.match(catalog, /bounds.width <= bounds.height\) return;\s*let paintFrame = 0;/);
  assert.match(catalog, /setTimeout\(\(\) => setPlaybackReady\(true\), 1200\)/);
  assert.doesNotMatch(catalog, /initialLandscape|setTimeout\(\(\) => setPlaybackReady\(true\), 180\)/,
    'no settle delay after the turn');
  // The only timed animation is the fade to black when the iOS route closes.
  assert.equal(catalog.match(/withTiming\(/g)?.length, 1, 'no fade on open');
  assert.match(catalog, /<PlayerInstantLoaderContext.Provider value>/);
  assert.match(overlay, /useSharedValue\(visible && \(still \|\| instant\) \? 1 : 0\)/);
  assert.match(overlay, /loadingLogoStill: \{ opacity: 0.72, transform: \[\{ scale: 0.985 \}\] \}/);
  // Closing the player returns to the app orientation: portrait on phones.
  assert.match(catalog, /screenOrientation=\{restoringOrientation \? appOrientation : 'landscape'\}/);
  assert.match(catalog, /navigation.setOptions\?\.\(\{ orientation: appOrientation \}\)/);
  assert.match(catalog, /<StatusBar style="light" hidden=\{!closing\} \/>/);
  assert.match(catalog, /<Screen activityState=\{2\} statusBarHidden=\{!closing\} navigationBarHidden=\{!closing\}/);
  assert.match(catalog, /autoHideHomeIndicator: true/);
  assert.match(catalog, /autoHideHomeIndicator: false/);
  // Closing shows the title page at once. The rotation is the transition.
  assert.match(catalog, /styles.playerRoot, !closing && styles.playerRootOpaque/);
  assert.match(catalog, /onCoveredChangeRef.current\?\.\(!closing\)/);
  assert.match(catalog, /SystemUI\.setBackgroundColorAsync\('#000000'\)/);
  assert.match(catalog, /SystemUI\.getBackgroundColorAsync\(\)/);
  assert.match(catalog, /SystemUI\.setBackgroundColorAsync\(previousBackground\)/);
  assert.match(catalog, /requestAnimationFrame\(\(\) => \{\s*paintFrame = requestAnimationFrame\(\(\) => setRestoringOrientation\(true\)\)/);
  assert.match(catalog, /requestAnimationFrame\(\(\) => \{\s*paintFrame = requestAnimationFrame\(\(\) => onCloseRef.current\(\)\)/);
  assert.match(catalog, /onFirstFrameRender=\{\(\) => setFirstFrame\(true\)\}/);
  assert.equal([...catalog.matchAll(/setFirstFrame\(true\)/g)].length, 1, 'Only the rendered-frame callback may dismiss the loader');
  assert.match(overlay, /visible=\{!controller.firstFrame && !controller.failed\}/);
  assert.match(overlay, /duration: visible \? 180 : 240/);
  assert.doesNotMatch(overlay, /Loading stream…|loadingCopy|loadingStatusRow/);
  // Match the web loader: a breathing wordmark with an indeterminate bar below it.
  assert.match(overlay, /reducedMotion \? styles.loadingLogoReduced : styles.loadingLogo/);
  assert.match(overlay, /reducedMotion \? styles.loadingBarReduced : styles.loadingBar/);
  assert.match(overlay, /animationDuration: 2880/);
  assert.match(overlay, /slot=\{loadingWordmarkSlot\(width, height\)\}/);
  assert.match(overlay, /width: Math.min\(Math.max\(shortSide \* 0.8, width \* 0.55\), 560\)/);
  assert.match(overlay, /height: Math.min\(height \* 0.26, 140\)/);
  assert.match(overlay, /'50%': \{ opacity: 0.95, transform: \[\{ scale: 1.015 \}\] \}/);
});


test('Android playback popovers use opaque surfaces without live blur', () => {
  const drawer = readFileSync(new URL('../components/playback/player-drawer.tsx', import.meta.url), 'utf8');
  const speed = readFileSync(new URL('../components/playback/player-speed-menu.tsx', import.meta.url), 'utf8');
  assert.match(drawer, /backgroundColor: '#141418'/);
  assert.doesNotMatch(drawer, /<BlurView/);
  assert.match(speed, /blurEnabled=\{false\}/);
});

test('Android playback hides covered artwork from native tree preparation without unmounting it', () => {
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  assert.match(detail, /<BlurTargetView[^>]*display: android && playback && playerCovering \? 'none' : 'flex'/);
  assert.match(detail, /height: toolbar.toolbarHeight, display: android && playback && playerCovering \? 'none' : 'flex'/);
  assert.match(detail, /onCoveredChange=\{setPlayerCovering\}/);
  assert.match(detail, /<GestureDetector gesture=\{scrollGesture\}>\{detailScroll\}<\/GestureDetector>/);
});

test('iOS presents the player as its own landscape modal so the title page keeps its portrait layout', () => {
  const layout = readFileSync(new URL('../app/_layout.tsx', import.meta.url), 'utf8');
  const route = readFileSync(new URL('../app/player.tsx', import.meta.url), 'utf8');
  const player = readFileSync(new URL('../components/playback/catalog-player.tsx', import.meta.url), 'utf8');
  const detail = readFileSync(new URL('../components/details/media-detail-screen.tsx', import.meta.url), 'utf8');
  const selector = readFileSync(new URL('../components/details/stream-selector.tsx', import.meta.url), 'utf8');
  const results = readFileSync(new URL('../components/details/stream-results-screen.tsx', import.meta.url), 'utf8');
  assert.match(layout, /<Stack.Screen name="player" options=\{\{ presentation: 'fullScreenModal', orientation: 'landscape', animation: 'fade'/);
  assert.match(route, /<CatalogPlayer\s+presentation="screen"/);
  // The player is black by now, so the route fades from black to the title page.
  assert.match(route, /const close = useCallback\(\(\) => router\.back\(\), \[router\]\)/);
  assert.doesNotMatch(route, /animation: 'none'/);
  assert.match(route, /if \(router\.canGoBack\(\)\) router\.back\(\);\s*else router\.replace\('\/'\)/);
  // The route owns the orientation. The overlay still turns its own screen.
  assert.match(player, /const ownsOrientation = presentation === 'overlay'/);
  assert.match(player, /if \(Platform.OS !== 'ios' \|\| !ownsOrientation\) return;\s*navigation\.setOptions\?\.\(\{ gestureEnabled: false, autoHideHomeIndicator: true, orientation: 'landscape' \}\)/);
  // Fade the video to black first, so the window turns behind a black screen.
  assert.match(player, /if \(ownsOrientation\) \{\s*setClosing\(true\);\s*return;\s*\}/);
  assert.match(player, /contentOpacity\.set\(withTiming\(0, \{ duration: 150, easing: Easing\.out\(Easing\.cubic\) \}, finished => \{\s*if \(finished\) scheduleOnRN\(setClosing, true\);/);
  assert.match(player, /<Animated\.View pointerEvents="box-none" style=\{\[StyleSheet\.absoluteFill, contentStyle\]\}>/);
  // The stream screen stays until the modal covers the page.
  assert.match(detail, /selection\.kind === 'native' && Platform\.OS === 'ios'[\s\S]*?setPlayerLaunch\(/);
  assert.match(detail, /addListener\('transitionEnd', event => \{\s*if \(event\.data\.closing\) done\(\);/);
  assert.match(detail, /const fallback = setTimeout\(done, 1500\)/);
  assert.match(selector, /const handoff = playback \? onSelect\(playback\) : undefined;\s*if \(handoff\) void handoff\.finally\(finish\);\s*else finish\(\);/);
  // Covered artwork stays composed, so neither page reloads its backdrop.
  assert.match(results, /holdOnBlur onError/);
  assert.match(detail, /holdOnBlur=\{playerRouteOpen\}/);
  assert.match(detail, /if \(focused && !wasFocused\.current\) setPlayerRouteOpen\(false\)/);
});

test('playback clock ticks do not recreate Android track and speed menus or the surface gesture', () => {
  const catalog = readFileSync(new URL('../components/playback/catalog-player.tsx', import.meta.url), 'utf8');
  const overlay = readFileSync(new URL('../components/playback/player-overlay.tsx', import.meta.url), 'utf8');
  const drawer = readFileSync(new URL('../components/playback/player-drawer.tsx', import.meta.url), 'utf8');
  const speed = readFileSync(new URL('../components/playback/player-speed-menu.tsx', import.meta.url), 'utf8');
  assert.match(catalog, /const audioTracks = useMemo/);
  assert.match(catalog, /const subtitleTracks = useMemo/);
  assert.match(drawer, /export const PlayerDrawer = memo/);
  assert.match(speed, /export const PlayerSpeedMenu = memo/);
  assert.match(overlay, /currentChapter=\{openDrawer === 'chapters' \? activeChapterIndex/);
  assert.match(overlay, /onSelectSpeed=\{selectSpeed\}/);
  assert.match(overlay, /const performSeekBy = useCallback\(\(delta: number\) => \{\s*const controller = latestController.current/);
  assert.match(overlay, /\[bumpAutoHide, flashSeekFeedback\]/);
});


test('scrub clock notifies only subscribed labels and ignores duplicate targets', async () => {
  const { createScrubClock } = await import('../lib/player-scrub-clock.ts');
  const clock = createScrubClock();
  const observed = [];
  const unsubscribe = clock.subscribe(() => observed.push(clock.getSnapshot()));
  assert.equal(clock.getSnapshot(), null);
  clock.publish(5);
  clock.publish(5);
  clock.publish(22);
  clock.publish(null);
  unsubscribe();
  clock.publish(30);
  assert.deepEqual(observed, [5, 22, null]);
  assert.equal(clock.getSnapshot(), 30);
});

test('scrubbing translates a fixed fill and coalesces React clock and thumbnail updates', () => {
  const timeline = readFileSync(new URL('../components/playback/player-timeline.tsx', import.meta.url), 'utf8');
  const overlay = readFileSync(new URL('../components/playback/player-overlay.tsx', import.meta.url), 'utf8');
  assert.match(timeline, /const fillStyle = useAnimatedStyle\(\(\) => \{[\s\S]*?transform: \[\{ translateX: offset \}\]/);
  assert.match(timeline, /progress: \{[\s\S]*?left: 0,\s*right: 0,/);
  const scrubPreview = readFileSync(new URL('../lib/scrub-preview.ts', import.meta.url), 'utf8');
  assert.match(scrubPreview, /function dispatch\(time: number\) \{[\s\S]*?lastDispatch = now\(\);\s*options.onTarget\?\.\(time\)/);
  assert.match(timeline, /onTarget: time => onScrubStateChangeRef.current\(true, time\)/);
  const update = timeline.slice(timeline.indexOf('const handleScrubSecondChange'), timeline.indexOf('const handleHoldEnd'));
  assert.match(update, /previewsRef.current\?\.move\(target\)/);
  assert.doesNotMatch(update, /setPreviewTime|onScrubStateChange/);
  assert.match(overlay, /scrubClock.publish\(active \? time : null\);\s*if \(scrubActive.current === active\) return;/);
  assert.match(overlay, /useSyncExternalStore\(clock.subscribe, clock.getSnapshot, clock.getSnapshot\)/);
  assert.match(overlay, /onSeek=\{seekTimeline\}/);
});

test('scrubbing ticks once for each chapter notch the finger crosses', () => {
  const chapters = [{ time: 0, title: 'Intro' }, { time: 300, title: 'Middle' }, { time: 120, title: 'Early' }, { time: 999, title: 'Credits' }];
  // The chapter at 0 and the one in the last 1.5% draw no notch and give no tick.
  const marks = timelineChapterMarks(chapters, 1000);
  assert.deepEqual(marks, [0.12, 0.3]);
  assert.deepEqual(timelineChapterMarks([{ time: 0, title: 'Only' }], 1000), []);
  assert.deepEqual(timelineChapterMarks(chapters, 0), []);
  assert.equal(timelineChapterSegment(0, marks), 0);
  assert.equal(timelineChapterSegment(0.119, marks), 0);
  assert.equal(timelineChapterSegment(0.12, marks), 1);
  assert.equal(timelineChapterSegment(0.5, marks), 2);
});

test('the timeline uses the carousel rail haptics: a firm press and light chapter ticks', () => {
  const timeline = readFileSync(new URL('../components/playback/player-timeline.tsx', import.meta.url), 'utf8');
  assert.match(timeline, /triggerHaptic\('rail-press'\)/);
  assert.match(timeline, /segment !== chapterSegmentSV\.get\(\)\) \{\s*chapterSegmentSV\.set\(segment\);\s*scheduleOnRN\(triggerHaptic, 'rail-dot'\)/);
  // The press haptic replaces the touch-down selection tick.
  assert.doesNotMatch(timeline, /hapticFiredOnHold\.current = true;\s*triggerHaptic\('selection'\)/);
});

test('the player presents a rotated frame only with its own insets', () => {
  const portrait = { frame: { width: 402, height: 874 }, insets: { top: 62, right: 0, bottom: 34, left: 0 } };
  const landscape = { frame: { width: 874, height: 402 }, insets: { top: 0, right: 62, bottom: 20, left: 62 } };
  assert.equal(playerSafeAreaUpdate(portrait, { ...portrait }), 'keep');
  // iOS reports the turned frame one event before its insets.
  assert.equal(playerSafeAreaUpdate(portrait, { frame: landscape.frame, insets: portrait.insets }), 'wait');
  assert.equal(playerSafeAreaUpdate(landscape, { frame: portrait.frame, insets: landscape.insets }), 'wait');
  assert.equal(playerSafeAreaUpdate(portrait, landscape), 'apply');
  assert.equal(playerSafeAreaUpdate(landscape, portrait), 'apply');
  // A resize without a turn, such as iPad multitasking, applies at once.
  assert.equal(playerSafeAreaUpdate(landscape, { frame: { width: 700, height: 402 }, insets: landscape.insets }), 'apply');
  // Insets that change alone, such as a hidden home indicator, apply at once.
  assert.equal(playerSafeAreaUpdate(portrait, { frame: portrait.frame, insets: { ...portrait.insets, bottom: 0 } }), 'apply');
  // Displays with equal insets in both orientations still turn after a short wait.
  assert.ok(PLAYER_SAFE_AREA_SETTLE_MS > 0 && PLAYER_SAFE_AREA_SETTLE_MS <= 300);
});

test('the drawer reads the iOS sensor housing side only while the landscape chrome is visible', () => {
  const overlay = readFileSync(new URL('../components/playback/player-overlay.tsx', import.meta.url), 'utf8');
  const probe = readFileSync(new URL('../components/playback/sensor-housing-probe.tsx', import.meta.url), 'utf8');
  assert.match(overlay, /Platform\.OS === 'ios' && layout\.landscape && !layout\.tablet && controlsVisible && \(\s*<SensorHousingProbe/);
  assert.match(probe, /useAnimatedSensor\(SensorType\.GRAVITY, \{ interval: 500 \}\)/);
  assert.match(probe, /HOUSING_LEFT = 90/);
  assert.match(probe, /HOUSING_RIGHT = 270/);
});
