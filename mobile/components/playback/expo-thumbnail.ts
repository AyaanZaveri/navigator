import type { VideoPlayer } from 'expo-video';
import type { PlayerThumbnail } from './player-types';

const THUMBNAIL_SIZE = { maxWidth: 320, maxHeight: 180 };

/** One seek preview from Expo Video's native extractor, or null. */
export async function extractExpoThumbnail(player: VideoPlayer, time: number): Promise<PlayerThumbnail> {
  try {
    const result = await player.generateThumbnailsAsync([time], THUMBNAIL_SIZE);
    return result[0] ?? null;
  } catch {
    return null;
  }
}
