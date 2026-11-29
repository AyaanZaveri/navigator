import { MediaDetailScreen } from '@/components/details/media-detail-screen';
import { useLocalSearchParams } from 'expo-router';

export default function MovieScreen() {
  const { id, resume } = useLocalSearchParams<{ id: string; resume?: string }>();
  return <MediaDetailScreen resumePosition={Number(resume) || undefined} type="movie" id={typeof id === 'string' ? id : ''} />;
}
