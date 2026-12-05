import { MediaDetailRoute } from '@/components/details/media-detail-route';
import { useLocalSearchParams } from 'expo-router';

export default function MovieScreen() {
  const { id, resume, play } = useLocalSearchParams<{ id: string; resume?: string; play?: string }>();
  return <MediaDetailRoute key={id} resumePosition={Number(resume) || undefined} autoPlay={play === '1'} type="movie" id={typeof id === 'string' ? id : ''} />;
}
