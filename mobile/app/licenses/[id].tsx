import { Button } from '@/components/ui/button';
import { Icon } from '@/components/ui/icon';
import { Text } from '@/components/ui/text';
import data from '@/lib/open-source-licenses.json';
import { licenseSummary, licenseTexts, type LicenseData } from '@/lib/open-source-licenses';
import { useLocalSearchParams, useNavigation } from 'expo-router';
import { ExternalLink } from 'lucide-react-native';
import { useLayoutEffect } from 'react';
import { Alert, Linking, ScrollView, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

const licenses = data as LicenseData;

/** Shows one item's license text and a link to its source code. */
export default function OpenSourceLicenseScreen() {
  const { id } = useLocalSearchParams<{ id: string }>();
  const navigation = useNavigation();
  const insets = useSafeAreaInsets();
  const entry = licenses.entries.find(item => item.id === id);

  useLayoutEffect(() => {
    navigation.setOptions({ title: entry?.name ?? 'License' });
  }, [navigation, entry?.name]);

  if (!entry) {
    return (
      <View className="flex-1 items-center justify-center bg-background px-6">
        <Text variant="muted" className="text-center">This license is not available.</Text>
      </View>
    );
  }

  const texts = licenseTexts(licenses, entry);
  const url = entry.url;
  const openSource = () => {
    if (url) void Linking.openURL(url).catch(() => Alert.alert('Could not open the link'));
  };

  return (
    <ScrollView testID="open-source-license" className="flex-1 bg-background" contentInsetAdjustmentBehavior="automatic"
      contentContainerStyle={{ paddingHorizontal: 16, paddingTop: 16, paddingBottom: insets.bottom + 24, width: '100%', maxWidth: 680, alignSelf: 'center' }}>
      <View className="gap-4">
        <View className="gap-1">
          <Text role="heading" className="text-2xl font-nav-semibold tracking-tight">{entry.name}</Text>
          <Text variant="muted">{licenseSummary(entry)}</Text>
        </View>
        {url ? (
          <Button testID="license-source" variant="outline" className="justify-between" haptic="selection"
            accessibilityHint="Opens the source code in your browser" onPress={openSource}>
            <Text>View source code</Text>
            <Icon as={ExternalLink} size={18} />
          </Button>
        ) : null}
        {texts.length ? texts.map((text, index) => (
          // A 560-point column keeps lines near 75 characters on iPad.
          <Text key={index} selectable className="max-w-[560px] text-sm leading-5 text-foreground">{text}</Text>
        )) : (
          <Text variant="muted">This package does not include a license file. Its package details list the {entry.license} license.</Text>
        )}
      </View>
    </ScrollView>
  );
}
