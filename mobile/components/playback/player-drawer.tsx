import { useLiquidGlassSurfaceAvailable } from '@/components/effects/glass-surface';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { triggerHaptic } from '@/lib/haptics';
import { androidButtonRipple } from '@/lib/interaction-policy';
import { formatPlaybackTime, type PlaybackChapter } from '@/lib/playback-fixtures';
import { activeChapterIndex, type PlayerTrack } from '@/lib/player-presentation';
import { BlurView } from 'expo-blur';
import { GlassView } from 'expo-glass-effect';
import { Check, X } from 'lucide-react-native';
import { useCallback, useEffect, useMemo, useRef, useState, type RefObject } from 'react';
import { Platform, Pressable, ScrollView, StyleSheet, View } from 'react-native';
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
import type { PlayerDrawerPanel } from './player-types';

const DRAWER_EASE = Easing.bezier(0.23, 1, 0.32, 1);

const DRAWER_TITLES: Record<PlayerDrawerPanel, string> = {
  tracks: 'Audio & subtitles',
  chapters: 'Chapters',
};

function DrawerRow({
  testID,
  label,
  detail,
  selected,
  onPress,
}: {
  testID?: string;
  label: string;
  detail?: string;
  selected: boolean;
  onPress: () => void;
}) {
  const android = Platform.OS === 'android';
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
      style={[
        styles.row,
        android && styles.androidRow,
        selected && styles.rowSelected,
      ]}
    >
      <View style={styles.rowText}>
        <Text numberOfLines={2} style={[styles.rowLabel, selected && styles.rowLabelSelected]}>{label}</Text>
        {!!detail && <Text numberOfLines={1} style={styles.rowDetail}>{detail}</Text>}
      </View>
      <View style={styles.rowCheck}>
        {selected && <Icon as={Check} size={17} color="#ffffff" />}
      </View>
    </Pressable>
  );
}

/** Right-side floating drawer matching Navigator web's player selection drawer. */
export function PlayerDrawer({
  panel,
  width,
  topInset,
  bottomInset,
  rightInset,
  blurTarget,
  audioTracks,
  subtitleTracks,
  activeAudioTrackId,
  activeSubtitleTrackId,
  chapters,
  currentTime,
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
  blurTarget?: RefObject<View | null>;
  audioTracks: readonly PlayerTrack[];
  subtitleTracks: readonly PlayerTrack[];
  activeAudioTrackId: string | null;
  activeSubtitleTrackId: string | null;
  chapters: readonly PlaybackChapter[];
  currentTime: number;
  onSelectAudio: (id: string) => void;
  onSelectSubtitle: (id: string | null) => void;
  onSelectChapter: (time: number) => void;
  onClose: () => void;
}) {
  const nativeGlass = useLiquidGlassSurfaceAvailable();
  const reduceMotion = useReducedMotion();
  const android = Platform.OS === 'android';
  const canBlur = android && Number(Platform.Version) >= 31 && !!blurTarget;

  const [glassShown, setGlassShown] = useState(!!reduceMotion);
  const closingRef = useRef(false);

  const slideOffset = width + rightInset + 24;
  const translateX = useSharedValue(reduceMotion ? 0 : slideOffset);
  const backdropOpacity = useSharedValue(reduceMotion ? 1 : 0);

  useEffect(() => {
    setGlassShown(true);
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

  const currentChapter = activeChapterIndex(chapters, currentTime);

  return (
    <View style={styles.root} pointerEvents="box-none">
      <Animated.View style={[styles.backdrop, backdropStyle]}>
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={`Dismiss ${DRAWER_TITLES[panel]}`}
          onPress={() => dismiss()}
          style={StyleSheet.absoluteFill}
        />
      </Animated.View>

      <GestureDetector gesture={swipeGesture}>
        <Animated.View
          testID={`player-drawer-${panel}`}
          accessibilityViewIsModal
          onAccessibilityEscape={() => dismiss()}
          style={[
            styles.drawerShell,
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
              style={styles.glassBackdrop}
            />
          ) : canBlur ? (
            <View pointerEvents="none" style={styles.androidBlurWrap}>
              <BlurView
                blurTarget={blurTarget}
                blurMethod="dimezisBlurViewSdk31Plus"
                tint="dark"
                intensity={55}
                style={StyleSheet.absoluteFill}
              />
              <View style={styles.androidBlurTint} />
            </View>
          ) : (
            <View pointerEvents="none" style={[styles.fallbackSurface, android && styles.androidSurface]} />
          )}

          <View style={styles.drawerInner}>
            <Pressable
              accessibilityRole="button"
              accessibilityLabel={`Close ${DRAWER_TITLES[panel]}`}
              android_ripple={android ? androidButtonRipple(Platform.OS, true) : undefined}
              onPress={() => {
                triggerHaptic('selection');
                dismiss();
              }}
              style={styles.header}
            >
              <Text accessibilityRole="header" style={styles.headerTitle}>{DRAWER_TITLES[panel]}</Text>
              <View style={styles.closeIconWrap}>
                <Icon as={X} size={18} color="rgba(255, 255, 255, 0.82)" />
              </View>
            </Pressable>

            <ScrollView
              bounces={!android}
              showsVerticalScrollIndicator={!android}
              contentContainerStyle={styles.scrollBody}
            >
              {panel === 'tracks' && (
                <>
                  {audioTracks.length > 0 && (
                    <View style={styles.section}>
                      <Text style={styles.sectionLabel}>Audio</Text>
                      <View style={styles.sectionList}>
                        {audioTracks.map((track, index) => (
                          <DrawerRow
                            key={track.id}
                            testID={index === 0 ? 'playback-audio-select-first' : `playback-audio-select-${index}`}
                            label={track.label}
                            detail={track.detail}
                            selected={activeAudioTrackId === track.id}
                            onPress={() => onSelectAudio(track.id)}
                          />
                        ))}
                      </View>
                      {activeAudioTrackId !== null && (
                        <Text testID="playback-audio-active" style={styles.activeHint}>Audio track selected</Text>
                      )}
                    </View>
                  )}

                  {subtitleTracks.length > 0 && (
                    <View style={styles.section}>
                      <Text style={styles.sectionLabel}>Subtitles</Text>
                      <View style={styles.sectionList}>
                        <DrawerRow
                          testID="playback-subtitle-off"
                          label="Off"
                          selected={activeSubtitleTrackId === null}
                          onPress={() => onSelectSubtitle(null)}
                        />
                        {subtitleTracks.map((track, index) => (
                          <DrawerRow
                            key={track.id}
                            testID={index === 0 ? 'playback-subtitle-select-first' : `playback-subtitle-select-${index}`}
                            label={track.label}
                            detail={track.detail}
                            selected={activeSubtitleTrackId === track.id}
                            onPress={() => onSelectSubtitle(track.id)}
                          />
                        ))}
                      </View>
                      {activeSubtitleTrackId !== null && (
                        <Text testID="playback-subtitle-active" style={styles.activeHint}>Subtitle track selected</Text>
                      )}
                    </View>
                  )}

                  {audioTracks.length === 0 && subtitleTracks.length === 0 && (
                    <Text style={styles.empty}>No audio or subtitle tracks are available for this stream.</Text>
                  )}
                </>
              )}

              {panel === 'chapters' && (
                <View style={styles.sectionList}>
                  {chapters.map((chapter, index) => (
                    <DrawerRow
                      key={`${chapter.time}-${index}`}
                      label={chapter.title || `Chapter ${index + 1}`}
                      detail={formatPlaybackTime(chapter.time)}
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
}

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
  androidBlurWrap: {
    ...StyleSheet.absoluteFill,
    borderRadius: 22,
    overflow: 'hidden',
  },
  androidBlurTint: {
    ...StyleSheet.absoluteFill,
    backgroundColor: 'rgba(18, 18, 22, 0.72)',
  },
  fallbackSurface: {
    ...StyleSheet.absoluteFill,
    borderRadius: 24,
    borderCurve: 'continuous',
    backgroundColor: 'rgba(20, 20, 24, 0.94)',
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
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    minHeight: 52,
    paddingLeft: 18,
    paddingRight: 12,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: 'rgba(255, 255, 255, 0.1)',
  },
  headerTitle: {
    color: '#ffffff',
    fontSize: 16,
    lineHeight: 22,
    fontFamily: 'SunghyunSans-SemiBold',
  },
  closeIconWrap: {
    width: 34,
    height: 34,
    borderRadius: 17,
    alignItems: 'center',
    justifyContent: 'center',
  },
  scrollBody: { padding: 10, gap: 14 },
  section: { gap: 6 },
  sectionLabel: {
    color: 'rgba(255, 255, 255, 0.58)',
    fontSize: 12,
    lineHeight: 16,
    fontFamily: 'SunghyunSans-SemiBold',
    paddingHorizontal: 12,
    paddingTop: 2,
    textTransform: 'uppercase',
    letterSpacing: 0.5,
  },
  sectionList: { gap: 4 },
  row: {
    minHeight: 48,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 10,
    paddingHorizontal: 14,
    paddingVertical: 10,
    borderRadius: 16,
    borderCurve: 'continuous',
  },
  androidRow: { borderRadius: 14, overflow: 'hidden' },
  rowSelected: { backgroundColor: 'rgba(255, 255, 255, 0.14)' },
  rowText: { flex: 1, minWidth: 0, gap: 2 },
  rowLabel: { color: 'rgba(255, 255, 255, 0.92)', fontSize: 15, lineHeight: 20, fontFamily: 'SunghyunSans-Medium' },
  rowLabelSelected: { color: '#ffffff', fontFamily: 'SunghyunSans-SemiBold' },
  rowDetail: { color: 'rgba(255, 255, 255, 0.58)', fontSize: 12, lineHeight: 16, fontVariant: ['tabular-nums'] },
  rowCheck: { width: 20, alignItems: 'center', justifyContent: 'center' },
  activeHint: { color: 'rgba(255, 255, 255, 0.52)', fontSize: 12, lineHeight: 16, paddingHorizontal: 12 },
  empty: { color: 'rgba(255, 255, 255, 0.65)', fontSize: 14, lineHeight: 20, padding: 12 },
});
