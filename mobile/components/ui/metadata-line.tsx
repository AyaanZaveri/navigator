import { IMDbWordmark } from '@/components/ui/imdb-wordmark';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { metadataFactLabel, type MetadataFact } from '@/lib/metadata-facts';
import { Star } from 'lucide-react-native';
import { View } from 'react-native';

/** Episode facts with the same bold dot separators as the Home hero. */
export function MetadataLine({ parts, color, separatorColor, fontSize = 14, align = 'center', imdbColor = '#f5c518', accessible = true }: {
  parts: MetadataFact[]; color: string; separatorColor: string; fontSize?: number; align?: 'center' | 'flex-start'; imdbColor?: string; accessible?: boolean;
}) {
  if (!parts.length) return null;
  const lineHeight = fontSize + 5;
  return <View accessible={accessible} accessibilityLabel={accessible ? parts.map(metadataFactLabel).join(', ') : undefined}
    style={{ flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', justifyContent: align, rowGap: 2, maxWidth: '100%' }}>
    {parts.map((part, index) => <View key={index} style={{ flexDirection: 'row', alignItems: 'center', flexShrink: 1, maxWidth: '100%' }}>
      {index > 0 && <Text className="font-nav-bold" style={{ color: separatorColor, textShadowColor: '#00000080', textShadowRadius: 3, fontSize: fontSize + 1, lineHeight }}>{'\u2004·\u2004'}</Text>}
      {typeof part !== 'string' && <View style={{ marginEnd: 4 }}>
        {part.icon === 'imdb' ? <IMDbWordmark color={imdbColor} size={fontSize * 0.82} /> : <Icon as={Star} size={fontSize - 1} color={color} fill={color} />}
      </View>}
      <Text className="font-nav-medium" style={{ color, textShadowColor: '#00000080', textShadowRadius: 3, fontSize, lineHeight, flexShrink: 1, fontVariant: ['tabular-nums'] }}>{typeof part === 'string' ? part : part.text}</Text>
    </View>)}
  </View>;
}
