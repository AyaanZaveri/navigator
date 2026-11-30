import { Icon } from '@/components/ui/icon';
import { artworkCandidates } from '@/lib/artwork-quality';
import { useExhaustedArtworkRetry } from '@/lib/use-exhausted-artwork-retry';
import { RevealingImage, type ArtworkReveal } from '@/components/media/revealing-image';
import { Film } from 'lucide-react-native';
import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

export function ArtworkImage({ uri, fallback, alternates, recyclingKey, pixelWidth, onSourceError, reveal = true }: { uri?: string; fallback?: string; alternates?: readonly (string | undefined)[]; recyclingKey: string; pixelWidth?: number; onSourceError?: (source: string) => void; reveal?: ArtworkReveal }) {
  const [failed, setFailed] = useState<string[]>([]);
  const candidates = [...artworkCandidates([uri, ...(alternates ?? [])], 'poster', pixelWidth), ...artworkCandidates([fallback], 'full')];
  const source = candidates.find(value => !failed.includes(value));
  useExhaustedArtworkRetry(recyclingKey, candidates, failed, setFailed, !!source);
  const fail = () => {
    if (!source) return;
    setFailed(previous => previous.includes(source) ? previous : [...previous, source]);
    onSourceError?.(source);
  };
  return (
    <View className="flex-1 items-center justify-center overflow-hidden bg-muted">
      {source ? <RevealingImage key={source} source={source} style={StyleSheet.absoluteFill} contentFit="cover" cachePolicy="memory-disk"
          recyclingKey={`${recyclingKey}-${source}`} reveal={reveal} onError={fail} />
        : <Icon as={Film} size={24} className="text-muted-foreground" />}
    </View>
  );
}
