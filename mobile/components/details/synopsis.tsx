import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import { ChevronDown, ChevronUp } from 'lucide-react-native';
import { useState } from 'react';
import { Pressable, View } from 'react-native';

export function Synopsis({ description }: { description: string }) {
  const [expanded, setExpanded] = useState(false);
  const [clamped, setClamped] = useState(false);
  return (
    <View className="gap-1">
      <Text className="absolute left-0 right-0 opacity-0 text-[15px] leading-[23px]" accessible={false} accessibilityElementsHidden importantForAccessibility="no-hide-descendants" onTextLayout={event => { setClamped(event.nativeEvent.lines.length > 3); }}>{description}</Text>
      <Text className="text-[15px] leading-[23px]" numberOfLines={expanded ? undefined : 3}>{description}</Text>
      {clamped && <Pressable accessibilityRole="button" accessibilityState={{ expanded }} onPress={() => setExpanded(value => !value)} hitSlop={8} className="self-start min-h-12 flex-row items-center gap-1.5"><Text className="text-sm font-nav-medium text-muted-foreground">{expanded ? 'Read less' : 'Read more'}</Text><Icon as={expanded ? ChevronUp : ChevronDown} className="text-muted-foreground" size={14} /></Pressable>}
    </View>
  );
}
