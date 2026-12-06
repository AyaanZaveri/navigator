import { Text } from '@/components/ui/text';
import { THEME } from '@/lib/theme';
import { formatReleaseDate, formatTitleRelease, normalizeRating, ratingLabel, type MediaEpisode, type MediaItem } from '@/lib/home-catalog';
import { useColorScheme } from 'nativewind';
import { Icon } from '@/components/ui/icon';
import { Star } from 'lucide-react-native';
import { View } from 'react-native';
import { ContentRatingBadge } from './content-rating-badge';
import { DetailChip } from './detail-chip';
import { MediaRatingBadge } from './media-rating-badge';
import { RottenTomatoesRatingBadge } from './rotten-tomatoes-rating-badge';

/** Shared title facts for the details screen and iPad stream selector. */
export function TitleMetadataBadges({ item, episode, isEpisode = !!episode, rottenTomatoes, centered = false }: {
  item: MediaItem;
  episode?: MediaEpisode;
  isEpisode?: boolean;
  rottenTomatoes?: number | null;
  centered?: boolean;
}) {
  const { colorScheme } = useColorScheme();
  const starColor = THEME[colorScheme ?? 'light'].secondaryForeground;
  const seasonCount = item.seasons?.filter(row => row.number > 0).length ?? 0;
  const releaseDate = isEpisode ? formatReleaseDate(episode?.released) : formatTitleRelease(item.released ?? item.releaseInfo, item.year);
  const runtime = isEpisode ? episode?.runtime : item.runtime;
  const otherEpisodeRating = isEpisode && episode && !ratingLabel(episode) ? normalizeRating(episode.rating) : undefined;
  return (
    <View className="flex-row flex-wrap items-center gap-2" style={{ justifyContent: centered ? 'center' : 'flex-start', maxWidth: '100%' }}>
      {releaseDate && <DetailChip><Text>{releaseDate}</Text></DetailChip>}
      {item.type === 'series' && seasonCount > 0 && !isEpisode && <DetailChip><Text>{seasonCount} {seasonCount === 1 ? 'Season' : 'Seasons'}</Text></DetailChip>}
      {(item.type === 'movie' || isEpisode) && runtime && <DetailChip><Text>{runtime}</Text></DetailChip>}
      {isEpisode ? <>
        {episode && <MediaRatingBadge item={episode} light={colorScheme !== 'dark'} />}
        {otherEpisodeRating && <DetailChip accessible accessibilityLabel={`${episode?.ratingSource ?? 'Episode'} rating ${otherEpisodeRating} out of 10`}>
          <Icon as={Star} size={12} color={starColor} fill={starColor} /><Text>{otherEpisodeRating}</Text>
        </DetailChip>}
      </> : <>
        <MediaRatingBadge item={item} light={colorScheme !== 'dark'} />
        <RottenTomatoesRatingBadge score={rottenTomatoes} />
      </>}
      <ContentRatingBadge rating={item.contentRating} />
    </View>
  );
}
