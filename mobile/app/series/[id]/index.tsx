import { MediaDetailRoute } from '@/components/details/media-detail-route';
import { useLocalSearchParams } from 'expo-router';

export default function SeriesScreen() {
  const { id } = useLocalSearchParams<{ id: string }>();
  return <MediaDetailRoute key={id} type="series" id={typeof id === 'string' ? id : ''} />;
}
