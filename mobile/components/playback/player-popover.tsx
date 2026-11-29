import { useLiquidGlassSurfaceAvailable } from '@/components/effects/glass-surface';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { triggerHaptic } from '@/lib/haptics';
import { androidButtonRipple } from '@/lib/interaction-policy';
import { formatPlaybackTime, type PlaybackChapter } from '@/lib/playback-fixtures';
import { activeChapterIndex, PLAYER_SPEEDS, type PlayerTrack } from '@/lib/player-presentation';
import { GlassView } from 'expo-glass-effect';
import { Check, X } from 'lucide-react-native';
import { useEffect, useState } from 'react';
import { Platform, Pressable, ScrollView, StyleSheet, View } from 'react-native';
import Animated, { Easing, ReduceMotion, useAnimatedStyle, useReducedMotion, useSharedValue, withTiming } from 'react-native-reanimated';
import type { PlayerPanel } from './player-types';

const POPOVER_EASE = Easing.bezier(0.23, 1, 0.32, 1);

const PANEL_TITLES: Record<PlayerPanel, string> = {
  tracks: 'Audio & subtitles',
  chapters: 'Chapters',
  speed: 'Playback speed',
};

function PopoverRow({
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
      onPress={() => {
        triggerHaptic('selection');
        onPress();
      }}
      style={({ pressed }) => [
        styles.row,
        android && styles.androidRow,
        selected && styles.rowSelected,
        !android && pressed && styles.rowPressed,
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

export function PlayerPopover({
  panel,
  width,
  maxHeight,
  audioTracks,
  subtitleTracks,
  activeAudioTrackId,
  activeSubtitleTrackId,
  chapters,
  currentTime,
  playbackRate,
  onSelectAudio,
  onSelectSubtitle,
  onSelectChapter,
  onSelectSpeed,
  onClose,
}: {
  panel: PlayerPanel;
  width: number;
  maxHeight: number;
  audioTracks: readonly PlayerTrack[];
  subtitleTracks: readonly PlayerTrack[];
  activeAudioTrackId: string | null;
  activeSubtitleTrackId: string | null;
  chapters: readonly PlaybackChapter[];
  currentTime: number;
  playbackRate: number;
  onSelectAudio: (id: string) => void;
  onSelectSubtitle: (id: string | null) => void;
  onSelectChapter: (time: number) => void;
  onSelectSpeed: (rate: number) => void;
  onClose: () => void;
}) {
  const nativeGlass = useLiquidGlassSurfaceAvailable();
  const reduceMotion = useReducedMotion();
  const android = Platform.OS === 'android';
  const [glassShown, setGlassShown] = useState(!!reduceMotion);
  const reveal = useSharedValue(reduceMotion ? 1 : 0);

  useEffect(() => {
    setGlassShown(true);
    reveal.set(reduceMotion ? 1 : withTiming(1, { duration: 190, easing: POPOVER_EASE, reduceMotion: ReduceMotion.System }));
  }, [reduceMotion, reveal]);

  const contentAnimation = useAnimatedStyle(() => {
    const progress = reveal.get();
    return {
      opacity: progress,
      transform: [{ scale: reduceMotion ? 1 : 0.95 + 0.05 * progress }],
    };
  });

  const currentChapter = activeChapterIndex(chapters, currentTime);

  return (
    <View
      testID={`player-popover-${panel}`}
      accessibilityViewIsModal
      onAccessibilityEscape={onClose}
      style={[styles.shell, { width, maxHeight }]}
    >
      {/* Apple HIG: use regular Liquid Glass for text-heavy popovers over media,
          and let UIKit animate the material independently of the content view. */}
      {nativeGlass && (
        <GlassView
          pointerEvents="none"
          colorScheme="dark"
          tintColor="rgba(16, 16, 20, 0.34)"
          glassEffectStyle={{
            style: glassShown ? 'regular' : 'none',
            animate: !reduceMotion,
            animationDuration: 0.19,
          }}
          style={styles.glassBackdrop}
        />
      )}

      <Animated.View
        style={[
          styles.content,
          !nativeGlass && (android ? styles.androidSurface : styles.iosFallbackSurface),
          { maxHeight },
          contentAnimation,
        ]}
      >
        <View style={styles.header}>
          <Text accessibilityRole="header" style={styles.headerTitle}>{PANEL_TITLES[panel]}</Text>
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={`Close ${PANEL_TITLES[panel]}`}
            hitSlop={8}
            android_ripple={android ? androidButtonRipple(Platform.OS, true) : undefined}
            onPress={() => {
              triggerHaptic('selection');
              onClose();
            }}
            style={styles.closeButton}
          >
            <Icon as={X} size={18} color="rgba(255, 255, 255, 0.8)" />
          </Pressable>
        </View>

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
                      <PopoverRow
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
                    <PopoverRow
                      testID="playback-subtitle-off"
                      label="Off"
                      selected={activeSubtitleTrackId === null}
                      onPress={() => onSelectSubtitle(null)}
                    />
                    {subtitleTracks.map((track, index) => (
                      <PopoverRow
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
                <PopoverRow
                  key={`${chapter.time}-${index}`}
                  label={chapter.title || `Chapter ${index + 1}`}
                  detail={formatPlaybackTime(chapter.time)}
                  selected={currentChapter === index}
                  onPress={() => {
                    onSelectChapter(chapter.time);
                    onClose();
                  }}
                />
              ))}
            </View>
          )}

          {panel === 'speed' && (
            <View style={styles.sectionList}>
              {PLAYER_SPEEDS.map(rate => (
                <PopoverRow
                  key={rate}
                  label={rate === 1 ? 'Normal (1×)' : `${rate}×`}
                  selected={Math.abs(playbackRate - rate) < 0.01}
                  onPress={() => {
                    onSelectSpeed(rate);
                    onClose();
                  }}
                />
              ))}
            </View>
          )}
        </ScrollView>
      </Animated.View>
    </View>
  );
}

const styles = StyleSheet.create({
  shell: { position: 'relative' },
  glassBackdrop: { ...StyleSheet.absoluteFill, borderRadius: 24, borderCurve: 'continuous' },
  content: { borderRadius: 24, borderCurve: 'continuous', overflow: 'hidden' },
  iosFallbackSurface: {
    backgroundColor: 'rgba(20, 20, 24, 0.94)',
    borderWidth: 1,
    borderColor: 'rgba(255, 255, 255, 0.14)',
    boxShadow: '0 16px 40px rgba(0, 0, 0, 0.45)',
  },
  androidSurface: {
    borderRadius: 20,
    backgroundColor: 'rgba(22, 22, 26, 0.95)',
    borderWidth: 1,
    borderColor: 'rgba(255, 255, 255, 0.12)',
    boxShadow: '0 10px 28px rgba(0, 0, 0, 0.48)',
  },
  header: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingLeft: 16,
    paddingRight: 10,
    paddingTop: 12,
    paddingBottom: 8,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: 'rgba(255, 255, 255, 0.1)',
  },
  headerTitle: {
    color: '#ffffff',
    fontSize: 16,
    lineHeight: 22,
    fontFamily: 'SunghyunSans-SemiBold',
  },
  closeButton: {
    width: 36,
    height: 36,
    borderRadius: 18,
    alignItems: 'center',
    justifyContent: 'center',
    overflow: 'hidden',
  },
  scrollBody: { padding: 10, gap: 12 },
  section: { gap: 6 },
  sectionLabel: {
    color: 'rgba(255, 255, 255, 0.6)',
    fontSize: 12,
    lineHeight: 16,
    fontFamily: 'SunghyunSans-SemiBold',
    paddingHorizontal: 10,
    paddingTop: 2,
    textTransform: 'uppercase',
    letterSpacing: 0.5,
  },
  sectionList: { gap: 2 },
  row: {
    minHeight: 46,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 10,
    paddingHorizontal: 12,
    paddingVertical: 10,
    borderRadius: 16,
    borderCurve: 'continuous',
  },
  androidRow: { borderRadius: 14, overflow: 'hidden' },
  rowSelected: { backgroundColor: 'rgba(255, 255, 255, 0.14)' },
  rowPressed: { backgroundColor: 'rgba(255, 255, 255, 0.08)' },
  rowText: { flex: 1, minWidth: 0, gap: 2 },
  rowLabel: { color: 'rgba(255, 255, 255, 0.92)', fontSize: 15, lineHeight: 20, fontFamily: 'SunghyunSans-Medium' },
  rowLabelSelected: { color: '#ffffff', fontFamily: 'SunghyunSans-SemiBold' },
  rowDetail: { color: 'rgba(255, 255, 255, 0.58)', fontSize: 12, lineHeight: 16, fontVariant: ['tabular-nums'] },
  rowCheck: { width: 20, alignItems: 'center', justifyContent: 'center' },
  activeHint: { color: 'rgba(255, 255, 255, 0.54)', fontSize: 12, lineHeight: 16, paddingHorizontal: 10 },
  empty: { color: 'rgba(255, 255, 255, 0.65)', fontSize: 14, lineHeight: 20, padding: 10 },
});
