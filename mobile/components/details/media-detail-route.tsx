import { BackControl } from './back-control';
import { Text } from '@/components/ui/text';
import { artworkToolbarMetrics } from '@/lib/collapsible-header';
import { detailArtworkHeight, detailIdentityGap, mergeTitleDetails } from '@/lib/detail-presentation';
import { afterFirstDetailFrame, waitForDetailTransition } from '@/lib/detail-navigation';
import type { MediaItem, MediaType } from '@/lib/home-catalog';
import { titleSummaryKey, useTitleQuery } from '@/lib/title-cache';
import { THEME } from '@/lib/theme';
import { useQueryClient } from '@tanstack/react-query';
import { useIsFocused, useNavigation, useRouter } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { useColorScheme } from 'nativewind';
import { useCallback, useEffect, useLayoutEffect, useMemo, useState } from 'react';
import { ActivityIndicator, I18nManager, Platform, View, useWindowDimensions } from 'react-native';
import { useReducedMotion } from 'react-native-reanimated';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

export type MediaDetailParams = {
  type: MediaType;
  id: string;
  resumePosition?: number;
  episode?: { season: number; number: number };
};

function useSecondaryDetailReady() {
  // Subscribe while the lightweight destination is mounted so a short native
  // transition cannot finish before the full detail component starts listening.
  const navigation = useNavigation<{
    canGoBack(): boolean;
    addListener(name: 'transitionEnd', listener: (event: { data: { closing: boolean } }) => void): () => void;
  }>();
  const reducedMotion = useReducedMotion();
  const [ready, setReady] = useState(() => Platform.OS === 'web' || reducedMotion || !navigation.canGoBack());
  useLayoutEffect(() => {
    if (ready) return;
    return waitForDetailTransition(
      listener => navigation.addListener('transitionEnd', listener),
      callback => {
        const timer = setTimeout(callback, 500);
        return () => clearTimeout(timer);
      },
      () => setReady(true),
    );
  }, [navigation, ready]);
  return ready;
}

/** Commit a cheap destination before initializing artwork, gestures and sheets.
 * Keep the native route itself mounted, including its zoom/Back transition. */
export function MediaDetailRoute(props: MediaDetailParams) {
  const client = useQueryClient();
  const cached = client.getQueryData<MediaItem>(titleSummaryKey(props.type, props.id));
  const query = useTitleQuery(props.type, props.id, cached);
  const item = useMemo(() => mergeTitleDetails(cached, query.data), [cached, query.data]);
  const secondaryReady = useSecondaryDetailReady();
  const [ready, setReady] = useState(Platform.OS === 'web');
  const [laidOut, setLaidOut] = useState(false);
  const onArrivalLayout = useCallback(() => setLaidOut(true), []);
  useEffect(() => {
    if (ready) return;
    if (!laidOut) {
      // Native onLayout normally arrives immediately. A hidden or restored
      // screen must not remain in the arrival state if no event is delivered.
      const timer = setTimeout(onArrivalLayout, 150);
      return () => clearTimeout(timer);
    }
    return afterFirstDetailFrame(requestAnimationFrame, cancelAnimationFrame, () => setReady(true));
  }, [ready, laidOut, onArrivalLayout]);
  if (ready) {
    const { MediaDetailScreen: Detail } = require('./media-detail-screen') as typeof import('./media-detail-screen');
    return <Detail {...props} item={item} query={query} cached={cached} secondaryReady={secondaryReady} />;
  }
  return <DetailArrival item={item} episode={props.episode} onLayout={onArrivalLayout} />;
}

function DetailArrival({ item, episode, onLayout }: { item?: MediaItem; episode?: MediaDetailParams['episode']; onLayout: () => void }) {
  const router = useRouter();
  const focused = useIsFocused();
  const { top, left, right } = useSafeAreaInsets();
  const { width, height, fontScale } = useWindowDimensions();
  const { colorScheme } = useColorScheme();
  const theme = THEME[colorScheme ?? 'light'];
  const roomy = width - left - right >= 720;
  const isPad = Platform.OS === 'ios' && Platform.isPad;
  const gutter = roomy ? 32 : 16;
  const toolbar = artworkToolbarMetrics(top, fontScale, gutter, isPad);
  return <View testID="title-detail-arrival" onLayout={onLayout} className="flex-1 bg-background">
    {focused && <StatusBar style={colorScheme === 'dark' ? 'light' : 'dark'} />}
    <View style={{ position: 'absolute', zIndex: 1, top: toolbar.toolbarPaddingTop,
      ...(isPad && roomy && I18nManager.isRTL ? { right: right + toolbar.backGutter } : { left: left + toolbar.backGutter }) }}>
      <BackControl testID="title-detail-back" collapsed onBack={() => router.canGoBack() ? router.back() : router.replace('/')} />
    </View>
    <View style={{ minHeight: detailArtworkHeight(width, height, roomy, !!episode), justifyContent: 'flex-end', paddingLeft: left + gutter, paddingRight: right + gutter, paddingBottom: detailIdentityGap(roomy) }}>
      {item && <Text testID="title-detail-arrival-name" role="heading" className="text-[32px] font-nav-semibold tracking-tight leading-[37px]" style={{ textAlign: roomy ? 'auto' : 'center' }}>{item.name}</Text>}
    </View>
    {!item && <ActivityIndicator accessibilityLabel="Loading title details" color={theme.foreground} />}
  </View>;
}
