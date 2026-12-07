import { PLAYER_SAFE_AREA_SETTLE_MS, playerSafeAreaUpdate, type PlayerSafeArea } from '@/lib/player-presentation';
import { useEffect, useState } from 'react';
import { useSafeAreaFrame, useSafeAreaInsets } from 'react-native-safe-area-context';

/** The player's frame and insets, presented only as a matching pair. Both come
 * from the safe area provider, so they never mix the window size from one
 * orientation with the insets from the other. */
export function usePlayerSafeArea(): PlayerSafeArea {
  const frame = useSafeAreaFrame();
  const insets = useSafeAreaInsets();
  const [presented, setPresented] = useState<PlayerSafeArea>(() => ({ frame, insets }));
  useEffect(() => {
    const next = { frame, insets };
    const update = playerSafeAreaUpdate(presented, next);
    if (update === 'keep') return;
    if (update === 'apply') {
      setPresented(next);
      return;
    }
    const timer = setTimeout(() => setPresented(next), PLAYER_SAFE_AREA_SETTLE_MS);
    return () => clearTimeout(timer);
  }, [frame, insets, presented]);
  return presented;
}
