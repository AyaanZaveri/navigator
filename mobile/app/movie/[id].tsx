import { MediaDetailRoute } from '@/components/details/media-detail-route';
import { useLocalSearchParams } from 'expo-router';

export default function MovieScreen() {
  const { id, resume } = useLocalSearchParams<{ id: string; resume?: string }>();
  return <MediaDetailRoute key={id} resumePosition={Number(resume) || undefined} type="movie" id={typeof id === 'string' ? id : ''} />;
}
