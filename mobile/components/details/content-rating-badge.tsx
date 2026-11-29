import { DetailChip } from './detail-chip';
import { Text } from '@/components/ui/text';

export function ContentRatingBadge({ rating }: { rating?: string }) {
  if (!rating) return null;

  return (
    <DetailChip
      material={false}
      accessible
      accessibilityLabel={`Age rating: ${rating}`}
      className="border-foreground/30"
      style={{ backgroundColor: 'transparent', borderWidth: 1, borderRadius: 6, paddingHorizontal: 6, paddingVertical: 1 }}>
      <Text className="text-foreground">{rating}</Text>
    </DetailChip>
  );
}
