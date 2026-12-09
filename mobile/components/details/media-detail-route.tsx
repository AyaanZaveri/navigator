import { CardMenuHost } from '@/components/media/card-menu';
import { captureMediaZoomLayerRelease } from '@/components/media/media-zoom-layer';
import { detailLogoSources } from '@/lib/artwork-quality';
import { mergeSameSource } from '@/lib/detail-presentation';
import { afterFirstDetailFrame, waitForDetailTransition } from '@/lib/detail-navigation';
import { loadDetailScreenModule } from '@/lib/detail-screen-module';
import { validMediaId, type MediaItem, type MediaType } from '@/lib/home-catalog';
import { titleSummaryKey, useTitleLogoState, useTitleQuery } from '@/lib/title-cache';
import { useQueryClient } from '@tanstack/react-query';
import { Link, useNavigation } from 'expo-router';
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { Platform, View } from 'react-native';
import { useReducedMotion } from 'react-native-reanimated';

export type MediaDetailParams = {
  type: MediaType;
  id: string;
  resumePosition?: number;
  /** Open the stream list once the title knows what to play (a card menu's Play). */
  autoPlay?: boolean;
  episode?: { season: number; number: number };
};

function useSecondaryDetailReady(fallbackMs = 500, enabled = true) {
  // Subscribe on the route so the opening transition cannot finish before
  // secondary content begins listening.
  const navigation = useNavigation<{
    canGoBack(): boolean;
    addListener(name: 'transitionEnd', listener: (event: { data: { closing: boolean } }) => void): () => void;
  }>();
  const reducedMotion = useReducedMotion();
  const [ready, setReady] = useState(() => !enabled || Platform.OS === 'web' || reducedMotion || !navigation.canGoBack());
  useLayoutEffect(() => {
    if (ready) return;
    return waitForDetailTransition(
      listener => navigation.addListener('transitionEnd', listener),
      callback => {
        const timer = setTimeout(callback, fallbackMs);
        return () => clearTimeout(timer);
      },
      () => setReady(true),
    );
  }, [navigation, ready, fallbackMs]);
  return ready;
}

/** Mount one title and scroll tree. The wordmark stays mounted while artwork,
 * controls and stream work load after the initial layout. */
export function MediaDetailRoute(props: MediaDetailParams) {
  const client = useQueryClient();
  const cached = client.getQueryData<MediaItem>(titleSummaryKey(props.type, props.id));
  const query = useTitleQuery(props.type, props.id, cached);
  // The card summary is placeholder data. A summary from another source is
  // only the title's identity, so its facts never show before the title's own.
  // After an error, any cached information is better than none.
  const item = useMemo(() => query.data ? (query.summary ? mergeSameSource(query.summary, query.data) : query.data)
    : query.isError ? cached : cached && { id: cached.id, type: cached.type, name: cached.name },
  [cached, query.data, query.summary, query.isError]);
  // Wait for the title metadata before drawing a logo or backdrop from
  // another source, which the title's own art would replace.
  const metadataSettled = query.metadataSettled || query.isError || !validMediaId(props.id);
  const logoSources = item ? detailLogoSources(item.logo, item.id, metadataSettled, query.artSources) : {};
  const titleLogo = useTitleLogoState(logoSources.uri, logoSources.fallback);
  // Hold the title slot empty until then too: a text title would give way to the logo.
  const logoState = useMemo(() => ({ ...titleLogo, unavailable: titleLogo.unavailable && metadataSettled }), [titleLogo, metadataSettled]);
  const secondaryReady = useSecondaryDetailReady();
  // A rapid swipe during a UIKit zoom can fall through to a noninteractive
  // pop. Keep the interior recognizer disabled until the native arrival.
  // The timeout covers restored routes and missing native transition events.
  const nativeGestureReady = useSecondaryDetailReady(1200, Platform.OS === 'ios' && Number.parseInt(String(Platform.Version), 10) >= 26);
  const navigation = useNavigation<{
    addListener(name: 'transitionEnd', listener: (event: { data: { closing: boolean } }) => void): () => void;
  }>();
  const zoomRelease = useRef<(() => void) | undefined>(undefined);
  useLayoutEffect(() => {
    if (Platform.OS !== 'ios') return;
    const release = zoomRelease.current ??= captureMediaZoomLayerRelease();
    return navigation.addListener('transitionEnd', event => { if (event.data.closing) release(); });
  }, [navigation]);
  const [ready, setReady] = useState(Platform.OS === 'web');
  const [laidOut, setLaidOut] = useState(false);
  const onLayout = useCallback(() => setLaidOut(true), []);
  useEffect(() => {
    if (ready) return;
    if (!laidOut) {
      // Native onLayout normally arrives immediately. A hidden or restored
      // screen must not remain in the arrival state if no event is delivered.
      const timer = setTimeout(onLayout, 150);
      return () => clearTimeout(timer);
    }
    return afterFirstDetailFrame(requestAnimationFrame, cancelAnimationFrame, () => setReady(true));
  }, [ready, laidOut, onLayout]);
  const { MediaDetailScreen: Detail } = loadDetailScreenModule();
  // Keep one non-collapsible route root and a single detail tree. On Android
  // the ExperimentalStack requires its native header config to remain last.
  // Expo adjusts the target rectangle to the actual source aspect ratio.
  // Align to the persistent viewport, not a hero that can scroll offscreen.
  return <Link.AppleZoomTarget><View collapsable={false} testID="title-detail-arrival" onLayout={onLayout} className="flex-1 bg-background">
    <CardMenuHost>
      <Detail {...props} item={item} query={query} cached={cached} secondaryReady={secondaryReady} logoState={logoState} metadataSettled={metadataSettled} artworkReady={ready} nativeGestureReady={nativeGestureReady} />
    </CardMenuHost>
  </View></Link.AppleZoomTarget>;
}
