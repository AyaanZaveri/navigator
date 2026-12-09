import Constants from 'expo-constants';

/** `store` is the App Store and Play Store build: Jellyfin is the only
 * playback source. `full` is the sideloaded build with Stremio add-ons. */
export type Distribution = 'store' | 'full';

export function distributionOf(extra: unknown): Distribution {
  return (extra as { distribution?: unknown } | null | undefined)?.distribution === 'full' ? 'full' : 'store';
}

export const distribution = distributionOf(Constants.expoConfig?.extra);
export const isStoreBuild = distribution === 'store';
