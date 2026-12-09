import { useLiquidGlassSurfaceAvailable } from '@/components/effects/glass-surface';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { triggerHaptic } from '@/lib/haptics';
import { androidButtonRipple } from '@/lib/interaction-policy';
import { formatPlaybackTime, type PlaybackChapter } from '@/lib/playback-fixtures';
import type { PlayerTrack } from '@/lib/player-presentation';
import { playerTrackFlag, sortLanguageTracks } from '@/lib/player-track-language';
import { GlassView } from 'expo-glass-effect';
import { Image } from 'expo-image';
import { CaptionsOff, Check, CircleHelp, Clapperboard, Globe2, type LucideIcon } from 'lucide-react-native';
import { memo, useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { Platform, Pressable, ScrollView, StyleSheet, View, type LayoutChangeEvent, type NativeScrollEvent, type NativeSyntheticEvent } from 'react-native';
import { Gesture, GestureDetector } from 'react-native-gesture-handler';
import Animated, {
  Easing,
  ReduceMotion,
  useAnimatedStyle,
  useReducedMotion,
  useSharedValue,
  withSpring,
  withTiming,
} from 'react-native-reanimated';
import { scheduleOnRN } from 'react-native-worklets';
import { SvgXml } from 'react-native-svg';
import type { PlayerDrawerPanel } from './player-types';
import type { ChapterImage } from './use-chapter-previews';

const DRAWER_EASE = Easing.bezier(0.23, 1, 0.32, 1);
const FLAG_SIZE = 20;
const NO_CHAPTER_IMAGES: ReadonlyMap<number, ChapterImage> = new Map();

/** Web sizes chapter images to a quarter of the drawer, from 56 to 96 points. */
function chapterThumbnailWidth(drawerWidth: number) {
  return Math.round(Math.min(96, Math.max(56, drawerWidth * 0.25)));
}

/** A 16:9 chapter frame. A clapperboard holds the place until the frame loads. */
function ChapterThumbnail({ image, width, reveal }: { image?: ChapterImage; width: number; reveal: boolean }) {
  return (
    <View style={[styles.chapterThumbnail, { width, height: Math.round(width * 9 / 16) }]}>
      {image ? (
        <Image
          source={image}
          style={StyleSheet.absoluteFill}
          contentFit="cover"
          transition={reveal ? { duration: 150, effect: 'cross-dissolve' } : 0}
          accessible={false}
        />
      ) : (
        <Icon as={Clapperboard} size={16} color="rgba(255, 255, 255, 0.5)" />
      )}
      <View pointerEvents="none" style={styles.chapterThumbnailEdge} />
    </View>
  );
}

const DRAWER_TITLES: Record<PlayerDrawerPanel, string> = {
  tracks: 'Audio & subtitles',
  chapters: 'Chapters',
};

function DrawerRow({
  testID,
  selectedTestID,
  label,
  detail,
  language,
  languageTrack = false,
  icon,
  leading,
  selected,
  onPress,
  onLayout,
}: {
  testID?: string;
  selectedTestID?: string;
  label: string;
  detail?: string;
  language?: string;
  languageTrack?: boolean;
  icon?: LucideIcon;
  /** Replaces the flag or icon slot, such as a chapter image. */
  leading?: ReactNode;
  selected: boolean;
  onPress: () => void;
  onLayout?: (event: LayoutChangeEvent) => void;
}) {
  const android = Platform.OS === 'android';
  const flag = useMemo(() => languageTrack ? playerTrackFlag(language) : undefined, [language, languageTrack]);
  // Match web: a flag for known languages, a globe without one, and a help
  // icon only when the language is unknown.
  const leadingIcon = icon ?? (languageTrack ? language ? Globe2 : CircleHelp : undefined);
  return (
    <Pressable
      testID={testID}
      accessibilityRole="radio"
      accessibilityLabel={detail ? `${label}, ${detail}` : label}
      accessibilityState={{ checked: selected, selected }}
      android_ripple={android ? androidButtonRipple(Platform.OS, true) : undefined}
      className={android ? undefined : 'active:bg-white/10'}
      onPress={() => {
        triggerHaptic('selection');
        onPress();
      }}
      onLayout={onLayout}
      style={[
        styles.row,
        !!leading && styles.mediaRow,
        android && styles.androidRow,
        selected && styles.rowSelected,
      ]}
    >
      {leading ? (
        <View accessible={false} importantForAccessibility="no-hide-descendants">
          {leading}
        </View>
      ) : (flag || leadingIcon) && (
        <View accessible={false} importantForAccessibility="no-hide-descendants" style={styles.leadingSlot}>
          {flag ? (
            <View style={styles.flagClip}>
              <SvgXml xml={flag} width={FLAG_SIZE} height={FLAG_SIZE} accessible={false} />
              <View pointerEvents="none" style={styles.flagEdge} />
            </View>
          ) : leadingIcon ? (
            <Icon as={leadingIcon} size={18} color="rgba(255, 255, 255, 0.62)" />
          ) : null}
        </View>
      )}
      <View style={styles.rowText}>
        <Text numberOfLines={2} style={[styles.rowLabel, selected && styles.rowLabelSelected]}>{label}</Text>
        {!!detail && <Text numberOfLines={1} style={styles.rowDetail}>{detail}</Text>}
      </View>
      <View
        testID={selected ? selectedTestID : undefined}
        collapsable={false}
        style={styles.rowCheck}
      >
        {selected && <Icon as={Check} size={17} color="#ffffff" />}
      </View>
    </Pressable>
  );
}

/** Right-side floating drawer matching Navigator web's player selection drawer. */
export const PlayerDrawer = memo(function PlayerDrawer({
  panel,
  width,
  topInset,
  bottomInset,
  rightInset,
  trailingRadius = 24,
  audioTracks,
  subtitleTracks,
  activeAudioTrackId,
  activeSubtitleTrackId,
  chapters,
  currentChapter,
  chapterImages = NO_CHAPTER_IMAGES,
  onVisibleChapters,
  onSelectAudio,
  onSelectSubtitle,
  onSelectChapter,
  onClose,
}: {
  panel: PlayerDrawerPanel;
  width: number;
  topInset: number;
  bottomInset: number;
  rightInset: number;
  trailingRadius?: number;
  audioTracks: readonly PlayerTrack[];
  subtitleTracks: readonly PlayerTrack[];
  activeAudioTrackId: string | null;
  activeSubtitleTrackId: string | null;
  chapters: readonly PlaybackChapter[];
  currentChapter: number;
  /** Chapter frames keyed by chapter start. */
  chapterImages?: ReadonlyMap<number, ChapterImage>;
  /** The chapter starts whose rows are on screen, so their frames load first. */
  onVisibleChapters?: (times: readonly number[]) => void;
  onSelectAudio: (id: string) => void;
  onSelectSubtitle: (id: string | null) => void;
  onSelectChapter: (time: number) => void;
  onClose: () => void;
}) {
  const nativeGlass = useLiquidGlassSurfaceAvailable();
  // Only the trailing corners follow the display curve; the leading corners,
  // over the video, keep the standard radius. The last row clears the curve.
  const cornerInset = Math.max(0, Math.round((trailingRadius - 24) / 4));
  // Without a display curve the base styles apply, including Android's 22-point surface.
  const corner = cornerInset > 0 ? { borderTopRightRadius: trailingRadius, borderBottomRightRadius: trailingRadius } : undefined;
  const sortedAudioTracks = useMemo(() => sortLanguageTracks(audioTracks), [audioTracks]);
  const sortedSubtitleTracks = useMemo(() => sortLanguageTracks(subtitleTracks), [subtitleTracks]);
  const reduceMotion = useReducedMotion();
  const android = Platform.OS === 'android';

  // Mount the glass as regular in the same commit as the drawer. A switch from
  // none in a later render waits for the JS thread, while the slide runs on
  // the UI thread, so the drawer slid in clear and the glass arrived late.
  // The slide is the entrance; only the exit dematerializes the glass.
  const [glassShown, setGlassShown] = useState(true);

  // Frames already loaded when the drawer opens appear at once, as on web.
  // Frames that arrive later fade in. The fade changes only opacity, so it
  // stays with Reduce Motion.
  const [initialChapterImages] = useState(chapterImages);
  const thumbnailWidth = chapterThumbnailWidth(width);
  const chapterRows = useRef(new Map<number, { y: number; height: number }>());
  const chapterListY = useRef(0);
  const viewport = useRef({ offset: 0, height: 0 });
  const visibleFrame = useRef<number | null>(null);
  const reportVisibleChapters = useCallback(() => {
    if (visibleFrame.current !== null || !onVisibleChapters) return;
    visibleFrame.current = requestAnimationFrame(() => {
      visibleFrame.current = null;
      const { offset, height } = viewport.current;
      if (height <= 0) return;
      const times: number[] = [];
      for (const chapter of chapters) {
        const row = chapterRows.current.get(chapter.time);
        const top = row ? chapterListY.current + row.y : NaN;
        if (row && top + row.height > offset && top < offset + height) times.push(chapter.time);
      }
      onVisibleChapters(times);
    });
  }, [chapters, onVisibleChapters]);
  useEffect(() => () => {
    if (visibleFrame.current !== null) cancelAnimationFrame(visibleFrame.current);
    onVisibleChapters?.([]);
  }, [onVisibleChapters]);
  const handleScroll = useCallback((event: NativeSyntheticEvent<NativeScrollEvent>) => {
    viewport.current.offset = event.nativeEvent.contentOffset.y;
    reportVisibleChapters();
  }, [reportVisibleChapters]);
  const handleViewportLayout = useCallback((event: LayoutChangeEvent) => {
    viewport.current.height = event.nativeEvent.layout.height;
    reportVisibleChapters();
  }, [reportVisibleChapters]);
  const closingRef = useRef(false);

  const slideOffset = width + rightInset + 24;
  const translateX = useSharedValue(reduceMotion ? 0 : slideOffset);
  const backdropOpacity = useSharedValue(reduceMotion ? 1 : 0);

  useEffect(() => {
    if (reduceMotion) {
      translateX.set(0);
      backdropOpacity.set(1);
      return;
    }
    translateX.set(withTiming(0, { duration: 240, easing: DRAWER_EASE, reduceMotion: ReduceMotion.System }));
    backdropOpacity.set(withTiming(1, { duration: 200, easing: DRAWER_EASE, reduceMotion: ReduceMotion.System }));
  }, [backdropOpacity, reduceMotion, translateX]);

  const dismiss = useCallback((velocityX = 0) => {
    if (closingRef.current) return;
    closingRef.current = true;
    setGlassShown(false);
    if (reduceMotion) {
      onClose();
      return;
    }
    backdropOpacity.set(withTiming(0, { duration: 150, easing: DRAWER_EASE, reduceMotion: ReduceMotion.System }));
    if (velocityX > 200) {
      translateX.set(
        withSpring(slideOffset, { duration: 260, dampingRatio: 1, velocity: velocityX, reduceMotion: ReduceMotion.System }, finished => {
          if (finished) scheduleOnRN(onClose);
        }),
      );
    } else {
      translateX.set(
        withTiming(slideOffset, { duration: 180, easing: DRAWER_EASE, reduceMotion: ReduceMotion.System }, finished => {
          if (finished) scheduleOnRN(onClose);
        }),
      );
    }
  }, [backdropOpacity, onClose, reduceMotion, slideOffset, translateX]);

  const swipeGesture = useMemo(() => Gesture.Pan()
    .activeOffsetX(12)
    .failOffsetY([-18, 18])
    .onUpdate(event => {
      translateX.set(Math.max(0, event.translationX));
      const progress = Math.max(0, Math.min(1, 1 - event.translationX / Math.max(1, width)));
      backdropOpacity.set(progress);
    })
    .onEnd(event => {
      if (event.translationX > width * 0.28 || event.velocityX > 650) {
        scheduleOnRN(dismiss, event.velocityX);
      } else {
        translateX.set(withSpring(0, { duration: 280, dampingRatio: 0.9, velocity: event.velocityX, reduceMotion: ReduceMotion.System }));
        backdropOpacity.set(withTiming(1, { duration: 160, easing: DRAWER_EASE, reduceMotion: ReduceMotion.System }));
      }
    }), [backdropOpacity, dismiss, reduceMotion, translateX, width]);

  const backdropStyle = useAnimatedStyle(() => ({ opacity: backdropOpacity.get() }));
  const drawerMotionStyle = useAnimatedStyle(() => ({
    transform: [{ translateX: translateX.get() }],
  }));

  return (
    <View style={styles.root} pointerEvents="box-none">
      <Animated.View style={[styles.backdrop, backdropStyle]}>
        <Pressable
          testID="player-drawer-dismiss"
          accessibilityRole="button"
          accessibilityLabel={`Dismiss ${DRAWER_TITLES[panel]}`}
          onPress={() => dismiss()}
          style={[StyleSheet.absoluteFill, { right: width + rightInset }]}
        />
        {/* The drawer covers this second press target except at the outer margins. */}
        <Pressable
          accessible={false}
          importantForAccessibility="no-hide-descendants"
          onPress={() => dismiss()}
          style={{ position: 'absolute', top: 0, bottom: 0, right: 0, width: width + rightInset }}
        />
      </Animated.View>

      <GestureDetector gesture={swipeGesture}>
        <Animated.View
          testID={`player-drawer-${panel}`}
          accessibilityViewIsModal
          onAccessibilityEscape={() => dismiss()}
          style={[
            styles.drawerShell,
            corner,
            {
              width,
              top: topInset,
              bottom: bottomInset,
              right: rightInset,
            },
            drawerMotionStyle,
          ]}
        >
          {nativeGlass ? (
            <GlassView
              pointerEvents="none"
              colorScheme="dark"
              tintColor="rgba(16, 16, 20, 0.34)"
              glassEffectStyle={{
                style: glassShown ? 'regular' : 'none',
                animate: !reduceMotion,
                animationDuration: glassShown ? 0.2 : 0.15,
              }}
              style={[styles.glassBackdrop, corner]}
            />
          ) : (
            <View pointerEvents="none" style={[styles.fallbackSurface, corner, android && styles.androidSurface]} />
          )}

          <View style={[styles.drawerInner, corner]}>
            <View style={styles.header}>
              <Text
                accessibilityRole="header"
                accessibilityActions={[{ name: 'dismiss', label: `Dismiss ${DRAWER_TITLES[panel]}` }]}
                onAccessibilityAction={event => {
                  if (event.nativeEvent.actionName === 'dismiss') dismiss();
                }}
                style={styles.headerTitle}
              >
                {DRAWER_TITLES[panel]}
              </Text>
            </View>

            <ScrollView
              bounces={!android}
              showsVerticalScrollIndicator={!android}
              contentContainerStyle={[styles.scrollBody, cornerInset > 0 && { paddingBottom: 8 + cornerInset }]}
              onLayout={panel === 'chapters' ? handleViewportLayout : undefined}
              onScroll={panel === 'chapters' ? handleScroll : undefined}
              scrollEventThrottle={panel === 'chapters' ? 100 : undefined}
            >
              {panel === 'tracks' && (
                <>
                  {audioTracks.length > 0 && (
                    <View style={styles.section}>
                      <Text style={styles.sectionLabel}>Audio</Text>
                      <View style={styles.sectionList}>
                        {sortedAudioTracks.map((track, index) => (
                          <DrawerRow
                            key={track.id}
                            testID={index === 0 ? 'playback-audio-select-first' : `playback-audio-select-${index}`}
                            selectedTestID="playback-audio-active"
                            label={track.label}
                            detail={track.detail}
                            languageTrack
                            language={track.language}
                            selected={activeAudioTrackId === track.id}
                            onPress={() => onSelectAudio(track.id)}
                          />
                        ))}
                      </View>
                    </View>
                  )}

                  {subtitleTracks.length > 0 && (
                    <View style={styles.section}>
                      <Text style={styles.sectionLabel}>Subtitles</Text>
                      <View style={styles.sectionList}>
                        <DrawerRow
                          testID="playback-subtitle-off"
                          label="Off"
                          icon={CaptionsOff}
                          selected={activeSubtitleTrackId === null}
                          onPress={() => onSelectSubtitle(null)}
                        />
                        {sortedSubtitleTracks.map((track, index) => (
                          <DrawerRow
                            key={track.id}
                            testID={index === 0 ? 'playback-subtitle-select-first' : `playback-subtitle-select-${index}`}
                            selectedTestID="playback-subtitle-active"
                            label={track.label}
                            detail={track.detail}
                            languageTrack
                            language={track.language}
                            selected={activeSubtitleTrackId === track.id}
                            onPress={() => onSelectSubtitle(track.id)}
                          />
                        ))}
                      </View>
                    </View>
                  )}

                  {audioTracks.length === 0 && subtitleTracks.length === 0 && (
                    <Text style={styles.empty}>No audio or subtitle tracks are available for this stream.</Text>
                  )}
                </>
              )}

              {panel === 'chapters' && (
                <View
                  style={styles.sectionList}
                  onLayout={event => {
                    chapterListY.current = event.nativeEvent.layout.y;
                    reportVisibleChapters();
                  }}
                >
                  {chapters.map((chapter, index) => (
                    <DrawerRow
                      key={`${chapter.time}-${index}`}
                      label={chapter.title || `Chapter ${index + 1}`}
                      detail={formatPlaybackTime(chapter.time)}
                      leading={(
                        <ChapterThumbnail
                          image={chapterImages.get(chapter.time)}
                          width={thumbnailWidth}
                          reveal={!initialChapterImages.has(chapter.time)}
                        />
                      )}
                      onLayout={event => {
                        const { y, height } = event.nativeEvent.layout;
                        chapterRows.current.set(chapter.time, { y, height });
                        reportVisibleChapters();
                      }}
                      selected={currentChapter === index}
                      onPress={() => {
                        onSelectChapter(chapter.time);
                        dismiss();
                      }}
                    />
                  ))}
                </View>
              )}
            </ScrollView>
          </View>
        </Animated.View>
      </GestureDetector>
    </View>
  );
});

const styles = StyleSheet.create({
  root: {
    ...StyleSheet.absoluteFill,
    zIndex: 40,
  },
  backdrop: {
    ...StyleSheet.absoluteFill,
    backgroundColor: 'rgba(0, 0, 0, 0.3)',
  },
  drawerShell: {
    position: 'absolute',
    borderRadius: 24,
    borderCurve: 'continuous',
  },
  glassBackdrop: {
    ...StyleSheet.absoluteFill,
    borderRadius: 24,
    borderCurve: 'continuous',
  },
  fallbackSurface: {
    ...StyleSheet.absoluteFill,
    borderRadius: 24,
    borderCurve: 'continuous',
    backgroundColor: '#141418',
    boxShadow: '0 16px 40px rgba(0, 0, 0, 0.45)',
  },
  androidSurface: {
    borderRadius: 22,
  },
  drawerInner: {
    flex: 1,
    borderRadius: 24,
    borderCurve: 'continuous',
    overflow: 'hidden',
  },
  header: {
    justifyContent: 'center',
    minHeight: 44,
    paddingLeft: 18,
    paddingRight: 18,
    paddingVertical: 8,
  },
  headerTitle: {
    color: '#ffffff',
    fontSize: 17,
    lineHeight: 22,
    fontFamily: 'SunghyunSans-SemiBold',
  },
  scrollBody: { paddingHorizontal: 8, paddingTop: 2, paddingBottom: 8, gap: 10 },
  section: { gap: 4 },
  sectionLabel: {
    color: 'rgba(255, 255, 255, 0.58)',
    fontSize: 12,
    lineHeight: 16,
    fontFamily: 'SunghyunSans-SemiBold',
    paddingHorizontal: 10,
  },
  sectionList: { gap: 2 },
  row: {
    minHeight: 48,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 10,
    paddingHorizontal: 10,
    paddingVertical: 6,
    borderRadius: 12,
    borderCurve: 'continuous',
  },
  // Inset leading media equally on the left, top and bottom so its corner
  // stays concentric with the row's corner.
  mediaRow: { paddingLeft: 6, gap: 12 },
  androidRow: { borderRadius: 12, overflow: 'hidden' },
  rowSelected: { backgroundColor: 'rgba(255, 255, 255, 0.14)' },
  leadingSlot: { width: FLAG_SIZE, flexShrink: 0, alignItems: 'center', justifyContent: 'center' },
  flagClip: { width: FLAG_SIZE, height: FLAG_SIZE, borderRadius: FLAG_SIZE / 2, overflow: 'hidden' },
  // Web draws a 10% white inset edge so dark flags keep their shape on glass.
  flagEdge: {
    ...StyleSheet.absoluteFill,
    borderRadius: FLAG_SIZE / 2,
    borderWidth: 1,
    borderColor: 'rgba(255, 255, 255, 0.1)',
  },
  // Concentric with the row: a 12-point row corner less its 6-point inset.
  chapterThumbnail: {
    alignItems: 'center',
    justifyContent: 'center',
    borderRadius: 6,
    borderCurve: 'continuous',
    overflow: 'hidden',
    backgroundColor: 'rgba(255, 255, 255, 0.08)',
  },
  // The same 10% white inset edge as the flags, so dark frames keep their shape on glass.
  chapterThumbnailEdge: {
    ...StyleSheet.absoluteFill,
    borderRadius: 6,
    borderCurve: 'continuous',
    borderWidth: 1,
    borderColor: 'rgba(255, 255, 255, 0.1)',
  },
  rowText: { flex: 1, minWidth: 0, gap: 2 },
  rowLabel: { color: 'rgba(255, 255, 255, 0.92)', fontSize: 15, lineHeight: 20, fontFamily: 'SunghyunSans-Medium' },
  // As on web, selection keeps the weight: the fill and checkmark mark it,
  // and a heavier face would rewrap a long label.
  rowLabelSelected: { color: '#ffffff' },
  rowDetail: { color: 'rgba(255, 255, 255, 0.58)', fontSize: 13, lineHeight: 18, fontVariant: ['tabular-nums'] },
  rowCheck: { width: 20, alignItems: 'center', justifyContent: 'center' },
  empty: { color: 'rgba(255, 255, 255, 0.65)', fontSize: 14, lineHeight: 20, padding: 12 },
});
