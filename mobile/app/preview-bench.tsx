import Constants from 'expo-constants';
import { useLocalSearchParams } from 'expo-router';
import { Text, View } from 'react-native';

// The seek preview benchmark runs only in CI fixture builds, from an explicit
// deep link. It never opens from Home, Settings or ordinary navigation.
const enabled = Constants.expoConfig?.extra?.playbackAdaptiveFixtures === true;

export default function PreviewBench() {
  const { media, report, label } = useLocalSearchParams<{ media?: string; report?: string; label?: string }>();
  if (enabled && media && report) {
    const { PreviewBenchScreen } = require('@/components/preview-bench/preview-bench-screen') as typeof import('@/components/preview-bench/preview-bench-screen');
    return <PreviewBenchScreen media={media} report={report} label={label ?? ''} />;
  }
  return <View style={{ flex: 1, justifyContent: 'center', alignItems: 'center' }}><Text>Preview benchmark is disabled.</Text></View>;
}
