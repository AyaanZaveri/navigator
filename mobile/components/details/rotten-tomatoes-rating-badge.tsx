import { DetailChip } from './detail-chip';
import { Text } from '@/components/ui/text';
import { Image } from 'expo-image';

// Same official SVG artwork as the web badge in public/logo.
const freshLogo = require('@/assets/images/tomatometer-fresh.svg');
const rottenLogo = require('@/assets/images/tomatometer-rotten.svg');

export function RottenTomatoesRatingBadge({ score }: { score?: number | null }) {
  if (typeof score !== 'number' || !Number.isInteger(score) || score < 0 || score > 100) return null;

  return (
    <DetailChip accessible accessibilityLabel={`Rotten Tomatoes critic score ${score} percent`}>
      <Image source={score >= 60 ? freshLogo : rottenLogo} style={{ width: 14, height: 14, flexShrink: 0 }} contentFit="contain" accessible={false} />
      <Text style={{ fontVariant: ['tabular-nums'] }}>{score}%</Text>
    </DetailChip>
  );
}
