export type PlaybackEngine = 'expo' | 'aether';

/** iOS uses the same engine in the lab and catalog unless a comparison is requested. */
export function catalogPlaybackEngine(platform: string): PlaybackEngine {
  return platform === 'ios' ? 'aether' : 'expo';
}

export function labPlaybackEngine(platform: string, aetherEnabled: boolean, requested?: string): PlaybackEngine {
  if (platform !== 'ios') return 'expo';
  if (requested === 'aether' || requested === 'expo') return requested;
  return aetherEnabled ? catalogPlaybackEngine(platform) : 'expo';
}
