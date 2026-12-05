import { Icon } from '@/components/ui/icon';
import { artworkCandidates } from '@/lib/artwork-quality';
import { useExhaustedArtworkRetry } from '@/lib/use-exhausted-artwork-retry';
import { RevealingImage, type ArtworkReveal } from '@/components/media/revealing-image';
import { Film } from 'lucide-react-native';
import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

export function ArtworkImage({ uri, fallback, alternates, recyclingKey, pixelWidth, onSourceError, reveal = true, landscape = false }: { uri?: string; fallback?: string; alternates?: readonly (string | undefined)[]; recyclingKey: string; pixelWidth?: number; onSourceError?: (source: string) => void; reveal?: ArtworkReveal; landscape?: boolean }) {
  const [failed, setFailed] = useState<string[]>([]);
  const primary = artworkCandidates([uri, ...(alternates ?? [])], landscape ? 'episode' : 'poster', pixelWidth);
  const candidates = [...primary, ...artworkCandidates([fallback], landscape ? 'poster' : 'full', pixelWidth)];
  const source = candidates.find(value => !failed.includes(value));
  useExhaustedArtworkRetry(recyclingKey, candidates, failed, setFailed, !!source);
  const fail = () => {
    if (!source) return;
    setFailed(previous => previous.includes(source) ? previous : [...previous, source]);
    onSourceError?.(source);
  };
  return (
    <View className="flex-1 items-center justify-center overflow-hidden bg-muted">
      {source ? <RevealingImage key={source} source={source} style={StyleSheet.absoluteFill} contentFit={landscape && !primary.includes(source) ? 'contain' : 'cover'} cachePolicy="memory-disk"
          recyclingKey={`${recyclingKey}-${source}`} reveal={reveal} onError={fail} />
        : <Icon as={Film} size={24} className="text-muted-foreground" />}
    </View>
  );
}
