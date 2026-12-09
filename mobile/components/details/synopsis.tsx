import { Text } from '@/components/ui/text';
import { THEME } from '@/lib/theme';
import { LinearGradient } from 'expo-linear-gradient';
import { useColorScheme } from 'nativewind';
import { useState } from 'react';
import { Pressable, StyleSheet, View, type TextLayoutEvent } from 'react-native';
import Animated, { Easing, ReduceMotion, useAnimatedStyle, useReducedMotion, useSharedValue, withTiming } from 'react-native-reanimated';

const LINES = 3;
const ease = Easing.bezier(0.23, 1, 0.32, 1);
const textClass = 'text-[15px] leading-[23px]';

type Measure = { collapsed: number; full: number; lastLineTop: number; lineHeight: number };

/** Clamp a long description to three lines, like the App Store and the
 * Apple TV app. The whole block is the control. A trailing "More" sits on a
 * fade at the end of the third line, and the clip grows to the measured
 * height of the full text, so the text below never jumps. */
export function Synopsis({ description }: { description: string }) {
  const { colorScheme } = useColorScheme();
  const background = THEME[colorScheme ?? 'light'].background;
  const reducedMotion = useReducedMotion();
  const [expanded, setExpanded] = useState(false);
  const [measure, setMeasure] = useState<Measure | null>(null);
  const height = useSharedValue(0);
  const clipStyle = useAnimatedStyle(() => ({ height: height.get() }));

  const onTextLayout = ({ nativeEvent: { lines } }: TextLayoutEvent) => {
    if (lines.length <= LINES) { setMeasure(null); return; }
    const third = lines[LINES - 1];
    const last = lines[lines.length - 1];
    const next = { collapsed: third.y + third.height, full: last.y + last.height, lastLineTop: third.y, lineHeight: third.height };
    // Set the clip before React renders it, so the first clamped frame and
    // rotation re-layouts never show a stale height.
    height.set(expanded ? next.full : next.collapsed);
    setMeasure(next);
  };

  const toggle = () => {
    if (!measure) return;
    const next = !expanded;
    height.set(withTiming(next ? measure.full : measure.collapsed, { duration: 300, easing: ease, reduceMotion: ReduceMotion.System }));
    setExpanded(next);
  };

  return (
    <View>
      <Text className={`absolute left-0 right-0 opacity-0 ${textClass}`} accessible={false} accessibilityElementsHidden
        importantForAccessibility="no-hide-descendants" onTextLayout={onTextLayout}>{description}</Text>
      {measure ? (
        <Pressable accessibilityRole="button" accessibilityLabel={description} accessibilityState={{ expanded }}
          accessibilityHint={expanded ? 'Shows less of the description' : 'Shows the full description'} onPress={toggle}>
          {({ pressed }) => (
            <Animated.View style={[styles.clip, clipStyle, { opacity: pressed ? 0.7 : 1 }]}>
              <Text className={textClass}>{description}</Text>
              {/* Hide at once on expand. On collapse, return only after the clip
                  closes, so the label never covers text in the middle. */}
              <Animated.View pointerEvents="none" style={[styles.more, {
                top: measure.lastLineTop, height: measure.lineHeight, opacity: expanded ? 0 : 1,
                transitionProperty: 'opacity', transitionTimingFunction: 'ease-out',
                transitionDuration: reducedMotion ? '0ms' : expanded ? '100ms' : '150ms',
                transitionDelay: reducedMotion || expanded ? '0ms' : '250ms',
              }]}>
                <LinearGradient style={styles.fade} colors={[background.replace('hsl(', 'hsla(').replace(')', ', 0)'), background]}
                  start={{ x: 0, y: 0.5 }} end={{ x: 1, y: 0.5 }} />
                <Text className={`${textClass} font-nav-semibold pl-1`} style={{ backgroundColor: background }}>More</Text>
              </Animated.View>
            </Animated.View>
          )}
        </Pressable>
      ) : <Text className={textClass} numberOfLines={LINES}>{description}</Text>}
    </View>
  );
}

const styles = StyleSheet.create({
  clip: { overflow: 'hidden' },
  more: { position: 'absolute', right: 0, flexDirection: 'row' },
  fade: { width: 48 },
});
