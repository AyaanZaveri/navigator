import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import data from '@/lib/open-source-licenses.json';
import { licenseEntriesFor, licenseRows, licenseSummary, type LicenseData, type LicenseRow } from '@/lib/open-source-licenses';
import { cn } from '@/lib/utils';
import { FlashList } from '@shopify/flash-list';
import { useRouter } from 'expo-router';
import { ChevronRight } from 'lucide-react-native';
import { useMemo } from 'react';
import { Platform, Pressable, View } from 'react-native';
import { useViewport } from '@/lib/viewport';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

const licenses = data as LicenseData;
const MAX_WIDTH = 680;

/** Lists the open source software in this build, grouped by what it does. */
export default function OpenSourceLicensesScreen() {
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const { width } = useViewport();
  // Match the Settings column on iPad and tablets. The list itself stays full width so it scrolls anywhere.
  const sideInset = Math.max(0, (width - MAX_WIDTH) / 2);
  const rows = useMemo(() => licenseRows(licenseEntriesFor(licenses, Platform.OS)), []);

  const renderItem = ({ item }: { item: LicenseRow }) => {
    if (item.type === 'header') {
      return <Text role="heading" className="px-4 pb-1 pt-6 text-sm font-nav-medium text-muted-foreground">{item.title}</Text>;
    }
    const { entry } = item;
    const summary = licenseSummary(entry);
    return (
      <Pressable testID={`license-${entry.id}`} accessibilityRole="button" accessibilityLabel={`${entry.name}, ${summary}`}
        accessibilityHint="Shows the license text"
        onPress={() => router.push({ pathname: '/licenses/[id]', params: { id: entry.id } })}
        className="min-h-14 flex-row items-center gap-3 px-4 py-2.5">
        {({ pressed }) => <>
          <View pointerEvents="none" className={cn('absolute inset-x-2 inset-y-0.5 rounded-xl bg-muted opacity-0', pressed && 'opacity-100')} />
          <View className="flex-1 gap-0.5">
            <Text numberOfLines={1} className="font-nav-medium">{entry.name}</Text>
            <Text numberOfLines={1} variant="muted">{summary}</Text>
          </View>
          <Icon as={ChevronRight} size={18} className="shrink-0 text-muted-foreground" />
        </>}
      </Pressable>
    );
  };

  return (
    <View testID="open-source-licenses" className="flex-1 bg-background">
      <FlashList
        data={rows}
        keyExtractor={row => row.key}
        getItemType={row => row.type}
        renderItem={renderItem}
        contentInsetAdjustmentBehavior="automatic"
        contentContainerStyle={{ paddingBottom: insets.bottom + 24, paddingHorizontal: sideInset }}
        ListHeaderComponent={
          <Text className="px-4 pt-4">Navigator uses the open source software below. Select an item to read its license.</Text>
        }
      />
    </View>
  );
}
