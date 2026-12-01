import { TextClassContext } from '@/components/ui/text';
import { cn } from '@/lib/utils';
import { triggerHaptic, type HapticFeedback } from '@/lib/haptics';
import { androidButtonRipple, pressScale, type AndroidPressFeedback } from '@/lib/interaction-policy';
import { cva, type VariantProps } from 'class-variance-authority';
import { ActivityIndicator, Platform, Pressable, StyleSheet, View, type ViewStyle, type StyleProp } from 'react-native';
import Animated, { Easing, ReduceMotion, useAnimatedStyle, useReducedMotion, useSharedValue, withTiming } from 'react-native-reanimated';
import { useColorScheme } from 'nativewind';
import { useEffect } from 'react';
import { THEME } from '@/lib/theme';

// Reusables source, adapted locally to Navigator's neutral actions and touch targets.
const buttonVariants = cva('group shrink-0 flex-row items-center justify-center gap-2 rounded-[12px] border border-transparent', {
  variants: {
    variant: {
      default: 'bg-foreground',
      destructive: 'bg-destructive/20',
      outline: 'border-border bg-card',
      secondary: 'bg-secondary',
      ghost: '',
      link: 'bg-transparent',
    },
    size: {
      default: 'min-h-12 px-4 py-2',
      sm: 'min-h-12 px-3 py-2',
      lg: 'min-h-[50px] rounded-[14px] px-5 py-3',
      icon: 'size-12',
      compact: 'min-h-10 px-3 py-2 gap-1.5',
      'icon-compact': 'size-10',
    },
  },
  defaultVariants: { variant: 'default', size: 'default' },
});

const buttonPressedVariants = {
  default: 'active:opacity-[0.85]',
  destructive: 'active:bg-destructive/30',
  outline: 'active:bg-muted',
  secondary: 'active:bg-muted',
  ghost: 'active:bg-accent',
  link: '',
};

const buttonTextVariants = cva('text-sm font-nav-medium', {
  variants: {
    variant: {
      default: 'text-background',
      destructive: 'text-destructive',
      outline: 'text-foreground',
      secondary: 'text-secondary-foreground',
      ghost: 'text-foreground',
      link: 'text-primary',
    },
    size: { default: '', sm: '', lg: '', icon: '', compact: '', 'icon-compact': '' },
  },
  defaultVariants: { variant: 'default', size: 'default' },
});

type ButtonProps = Omit<React.ComponentProps<typeof Pressable>, 'style'> &
  VariantProps<typeof buttonVariants> & {
    style?: StyleProp<ViewStyle>;
    containerClassName?: string;
    loading?: boolean;
    surface?: React.ReactNode;
    wrapContent?: (content: React.ReactNode) => React.ReactNode;
    nativePressFeedback?: boolean;
    haptic?: HapticFeedback;
    androidFeedback?: AndroidPressFeedback;
  };

function Button({
  className, containerClassName, surface, wrapContent, nativePressFeedback = false, variant = 'default', size, style, loading = false, haptic = 'none', androidFeedback = 'ripple',
  disabled, children, onPress, onPressIn, onPressOut, accessibilityState, ...props
}: ButtonProps) {
  const pressed = useSharedValue(1);
  const reduceMotion = useReducedMotion();
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const inert = disabled || loading;
  const nativeRipple = Platform.OS === 'android' && androidFeedback === 'ripple';
  const ripple = nativeRipple ? props.android_ripple ?? androidButtonRipple(Platform.OS, (colorScheme === 'dark') !== (variant === 'default')) : undefined;
  const compact = size === 'compact' || size === 'icon-compact';
  const motion = useAnimatedStyle(() => ({ transform: [{ scale: pressed.get() }] }));
  useEffect(() => { if (nativePressFeedback) pressed.set(1); }, [nativePressFeedback, pressed]);
  const spinnerColor = variant === 'default' ? theme.background : variant === 'destructive' ? theme.destructive : theme.foreground;
  return (
    <TextClassContext.Provider value={buttonTextVariants({ variant, size })}>
      <View className={containerClassName} style={nativePressFeedback ? styles.nativePressHost : undefined}>
        <Animated.View style={[compact && styles.compactTarget, nativePressFeedback ? styles.nativePressHost : motion]}>
          <Pressable
        {...props}
        android_ripple={ripple}
        hitSlop={props.hitSlop ?? (compact ? 4 : undefined)}
        role="button"
        disabled={inert}
        accessibilityState={{ ...accessibilityState, disabled: !!inert, busy: loading }}
        className={cn(buttonVariants({ variant, size }), nativeRipple ? 'overflow-hidden' : !nativePressFeedback && buttonPressedVariants[variant ?? 'default'], inert && !nativePressFeedback && 'opacity-50', className)}
        style={nativePressFeedback ? [style, styles.nativePressHost] : style}
        onPressIn={(event) => {
          if (!nativeRipple && !nativePressFeedback) pressed.set(withTiming(pressScale(Platform.OS, reduceMotion, androidFeedback), {
            duration: 110, easing: Easing.out(Easing.cubic), reduceMotion: ReduceMotion.System,
          }));
          onPressIn?.(event);
        }}
        onPressOut={(event) => {
          if (!nativeRipple && !nativePressFeedback) pressed.set(withTiming(1, { duration: 150, easing: Easing.out(Easing.cubic), reduceMotion: ReduceMotion.System }));
          onPressOut?.(event);
        }}
        onPress={(event) => {
          if (inert) return;
          if (onPress) triggerHaptic(haptic);
          onPress?.(event);
        }}
      >
        {surface || wrapContent ? (state => {
          const content = loading ? <ActivityIndicator color={spinnerColor} /> : typeof children === 'function' ? children(state) : children;
          return <>{surface}{wrapContent ? wrapContent(content) : content}</>;
        }) : loading ? <ActivityIndicator color={spinnerColor} /> : children}
          </Pressable>
        </Animated.View>
      </View>
    </TextClassContext.Provider>
  );
}

// Keep the smaller visible surface inside a real 48-point parent, so hitSlop
// can extend the touch region without expanding the native ripple surface.
const styles = StyleSheet.create({
  nativePressHost: { overflow: 'visible' },
  compactTarget: { minHeight: 48, minWidth: 48, alignItems: 'center', justifyContent: 'center' },
});

export { Button, buttonTextVariants, buttonVariants };
export type { ButtonProps };
