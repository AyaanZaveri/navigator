import '@/global.css';

import AsyncStorage from '@react-native-async-storage/async-storage';
import { GlassAvailabilityProvider, initializeLiquidGlassPreference } from '@/components/effects/glass-surface';
import { initializeAppearancePreference } from '@/lib/appearance';
import { initializeHapticsPreference } from '@/lib/haptics';
import { primeCachedHeroLogo } from '@/lib/title-cache';
import { restorePublicHome, persistPublicHome } from '@/lib/home-startup-cache-core';
import { getMetadataSettingsSnapshot, readMetadataSettings } from '@/lib/metadata-settings';
import { readHomeAccountSnapshot } from '@/lib/stream-session';
import { continueWatchingKey } from '@/lib/continue-watching';
import { useMediaZoomEnabled } from '@/components/media/media-zoom-source';
import { useAndroidPredictiveBack } from '@/lib/android-predictive-back';
import { NAV_THEME } from '@/lib/theme';
import { ThemeProvider } from 'expo-router/react-navigation';
import { BottomSheetModalProvider } from '@gorhom/bottom-sheet';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { PortalHost } from '@rn-primitives/portal';
import { useFonts } from 'expo-font';
import { ExperimentalStack, Stack } from 'expo-router';
import * as SplashScreen from 'expo-splash-screen';
import { StatusBar } from 'expo-status-bar';
import { useColorScheme } from 'nativewind';
import { useEffect, useState } from 'react';
import { AppState, Platform } from 'react-native';
import { GestureHandlerRootView } from 'react-native-gesture-handler';
import { ViewportProvider } from '@/lib/viewport';
import { isStoreBuild } from '@/lib/distribution';
import { appOrientation } from '@/lib/app-orientation';
import { Screen, ScreenContainer } from 'react-native-screens';
import { accountStatusKey } from '@/lib/media-source';

export { ErrorBoundary } from 'expo-router';

const queryClient = new QueryClient();
queryClient.setQueryDefaults(['title-artwork'], { gcTime: 60 * 60 * 1000 });
const metadataReady = readMetadataSettings();
const startupCache = Promise.all([
  metadataReady.then(async () => {
    const settings = getMetadataSettingsSnapshot();
    await restorePublicHome(queryClient, AsyncStorage, settings.titleRevision);
    primeCachedHeroLogo(queryClient, settings.titleRevision, settings.provider === 'tmdb' && !!settings.tmdbToken);
  }),
  // The store build has no Stremio snapshot to restore.
  (isStoreBuild ? Promise.resolve({ signedIn: false, snapshot: undefined }) : readHomeAccountSnapshot()).then(async ({ signedIn, snapshot }) => {
    if (!signedIn) return;
    queryClient.setQueryData(accountStatusKey, true);
    if (snapshot?.resume !== undefined) {
      queryClient.setQueryData(continueWatchingKey, snapshot.resume, { updatedAt: snapshot.updatedAt });
      void queryClient.invalidateQueries({ queryKey: continueWatchingKey, refetchType: 'none' });
    }
    await metadataReady;
    const revision = getMetadataSettingsSnapshot().titleRevision;
    if (snapshot?.addons !== undefined && snapshot.addonsRevision === revision) queryClient.setQueryData(['home-addon-catalogs', revision], snapshot.addons, { updatedAt: snapshot.updatedAt });
  }),
]).catch(() => {});

const startupReady = Promise.all([startupCache, initializeAppearancePreference(), initializeHapticsPreference(), initializeLiquidGlassPreference()]);

void SplashScreen.preventAutoHideAsync().catch(() => {});

export default function RootLayout() {
  useAndroidPredictiveBack();
  const { colorScheme } = useColorScheme();
  const nativeZoomEnabled = useMediaZoomEnabled();
  // Start source-anchored titles with the system zoom recognizer only. The
  // detail route enables the iOS 26 content swipe after native arrival.
  const titleGestureOptions = nativeZoomEnabled ? { fullScreenGestureEnabled: false } : undefined;
  const [cacheReady, setCacheReady] = useState(false);
  useEffect(() => {
    let active = true;
    let persistence: ReturnType<typeof persistPublicHome> | undefined;
    const appState = AppState.addEventListener('change', state => { if (state === 'background') void persistence?.flush(); });
    void startupReady.then(() => {
      if (!active) return;
      persistence = persistPublicHome(queryClient, AsyncStorage, () => getMetadataSettingsSnapshot().titleRevision);
      setCacheReady(true);
    });
    return () => { active = false; appState.remove(); persistence?.dispose(); };
  }, []);
  const [loaded, error] = useFonts({
    'SunghyunSans-Regular': require('../assets/fonts/SunghyunSans-Regular.otf'),
    'SunghyunSans-Medium': require('../assets/fonts/SunghyunSans-Medium.otf'),
    'SunghyunSans-SemiBold': require('../assets/fonts/SunghyunSans-SemiBold.otf'),
    'SunghyunSans-Bold': require('../assets/fonts/SunghyunSans-Bold.otf'),
  });
  useEffect(() => {
    if ((loaded && cacheReady) || error) void SplashScreen.hideAsync().catch(() => {});
  }, [loaded, error, cacheReady]);
  if (error) throw error;
  if (!loaded || !cacheReady) return null;

  return (
    <GestureHandlerRootView style={{ flex: 1 }}>
      <ViewportProvider>
      <GlassAvailabilityProvider>
      <ThemeProvider value={NAV_THEME[colorScheme ?? 'light']}>
        <StatusBar style={colorScheme === 'dark' ? 'light' : 'dark'} />
        <QueryClientProvider client={queryClient}>
          <BottomSheetModalProvider>
            {Platform.OS === 'android' ? (<>
              <ExperimentalStack initialRouteName="(tabs)" screenOptions={{ headerShown: false }}>
                <ExperimentalStack.Screen name="(tabs)" />
                <ExperimentalStack.Screen name="design-system" options={{ headerShown: true, title: 'Design system' }} />
                <ExperimentalStack.Screen name="licenses/index" options={{ headerShown: true, title: 'Open source licenses' }} />
                <ExperimentalStack.Screen name="licenses/[id]" options={{ headerShown: true, title: 'License' }} />
              </ExperimentalStack>
              {/* The Android stack has no orientation option. This hidden screen
                  applies the app orientation to the Activity, as the player's
                  own bridge does for landscape playback. */}
              {appOrientation !== 'default' && <ScreenContainer pointerEvents="none" style={{ position: 'absolute', width: 0, height: 0, opacity: 0 }}>
                <Screen activityState={2} screenOrientation={appOrientation} />
              </ScreenContainer>}
            </>) : (
              <Stack initialRouteName="(tabs)" screenOptions={{ headerShown: false, headerShadowVisible: false, orientation: appOrientation }}>
                <Stack.Screen name="(tabs)" />
                <Stack.Screen name="movie/[id]" options={titleGestureOptions} />
                <Stack.Screen name="series/[id]/index" options={titleGestureOptions} />
                <Stack.Screen name="series/[id]/[season]/[episode]" options={titleGestureOptions} />
                {/* Only the player allows landscape. As a full-screen modal it is
                    its own view controller, so the title page under it stays in
                    portrait and UIKit turns the player alone. */}
                <Stack.Screen name="player" options={{ presentation: 'fullScreenModal', orientation: 'landscape', animation: 'fade', gestureEnabled: false, autoHideHomeIndicator: true, statusBarHidden: true }} />
                <Stack.Screen name="design-system" options={{ headerShown: true, title: 'Design system' }} />
                <Stack.Screen name="licenses/index" options={{ headerShown: true, title: 'Open source licenses' }} />
                <Stack.Screen name="licenses/[id]" options={{ headerShown: true, title: 'License' }} />
              </Stack>
            )}
            <PortalHost />
          </BottomSheetModalProvider>
        </QueryClientProvider>
      </ThemeProvider>
      </GlassAvailabilityProvider>
      </ViewportProvider>
    </GestureHandlerRootView>
  );
}
