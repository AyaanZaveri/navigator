import { Image } from 'expo-image';
import { Platform } from 'react-native';

/** Android's Expo Image prefetch calls Glide.submit() at original size even
 * with the disk policy. Warm the same remote source through a bounded native
 * decode instead. The visible Image still loads the full-quality artwork. */
export async function warmArtworkSource(uri: string) {
  if (Platform.OS === 'android') {
    const image = await Image.loadAsync({ uri }, { maxWidth: 64, maxHeight: 64 });
    image.release();
    return true;
  }
  return Image.prefetch(uri, 'disk');
}
