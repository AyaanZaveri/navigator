import { MediaDetailRoute } from '@/components/details/media-detail-route';
import { parseEpisodeCoordinates } from '@/lib/stream-selection';
import { useLocalSearchParams } from 'expo-router';

export default function SeriesScreen() {
  const { id, season, episode, resume, play } = useLocalSearchParams<{ id: string; season?: string; episode?: string; resume?: string; play?: string }>();
  const selection = parseEpisodeCoordinates(season, episode);
  return <MediaDetailRoute key={id} type="series" id={typeof id === 'string' ? id : ''} episode={selection} resumePosition={Number(resume) || undefined} autoPlay={play === '1'} />;
}
