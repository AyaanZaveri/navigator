import { DetailChip } from './detail-chip';
import { Text } from '@/components/ui/text';
import { ratingLabel, type MediaItem } from '@/lib/home-catalog';
import { View } from 'react-native';
import { IMDbWordmark } from '@/components/ui/imdb-wordmark';

export function MediaRatingBadge({ item, light }: { item: Pick<MediaItem, 'imdbRating'>; light: boolean }) {
  const rating = ratingLabel(item);
  if (!rating) return null;
  return (
    <DetailChip accessible accessibilityLabel={`IMDb ${rating} out of 10`} style={{ gap: 0, paddingStart: 4, paddingEnd: 8 }}>
      <View className="h-4 w-9 items-center justify-center" accessible={false}>
        <IMDbWordmark color={light ? '#161616' : '#f5c518'} size={10.5} />
      </View>
      <Text style={{ fontVariant: ['tabular-nums'] }}>{rating}</Text>
    </DetailChip>
  );
}
