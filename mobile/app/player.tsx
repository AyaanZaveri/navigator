import { playerLaunch } from '@/lib/player-launch';
import { useNavigation, useRouter } from 'expo-router';
import { useCallback, useEffect, useState } from 'react';
import { SafeAreaProvider } from 'react-native-safe-area-context';

/** The iOS player is its own full-screen modal. Only this view controller
 * allows landscape, so UIKit turns the player alone and the title page under
 * it keeps its portrait layout, as with AVPlayerViewController. */
export default function PlayerScreen() {
  const router = useRouter();
  const navigation = useNavigation();
  const [launch] = useState(playerLaunch);
  // Leave without a fade. The return rotation is the transition, and a fade
  // shows the player at its old landscape frame while the window turns.
  const close = useCallback(() => {
    navigation.setOptions({ animation: 'none' });
    requestAnimationFrame(() => router.back());
  }, [navigation, router]);
  // A restored or linked route has no stream to play. Leave at once.
  useEffect(() => {
    if (launch) return;
    if (router.canGoBack()) router.back();
    else router.replace('/');
  }, [launch, router]);
  if (!launch) return null;
  const { CatalogPlayer } = require('@/components/playback/catalog-player') as typeof import('@/components/playback/catalog-player');
  return (
    // The root provider measures the portrait window under this modal.
    <SafeAreaProvider style={{ flex: 1, backgroundColor: '#000000' }}>
      <CatalogPlayer
        presentation="screen"
        title={launch.title}
        metadata={launch.metadata}
        source={launch.source}
        resumePosition={launch.resumePosition}
        onProgress={launch.onProgress}
        onClose={close}
      />
    </SafeAreaProvider>
  );
}
