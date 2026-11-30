import { useLocalSearchParams } from 'expo-router';
import { Text, View } from 'react-native';

// The benchmark only runs on an explicit diagnostics deep link. It never
// launches from Home, Settings or an ordinary app navigation.
export default function ArtworkBenchmark() {
  const { run } = useLocalSearchParams<{ run?: string }>();
  if (run === 'ci') {
    const { ArtworkBenchmarkScreen } = require('@/components/artwork-benchmark/benchmark-screen') as typeof import('@/components/artwork-benchmark/benchmark-screen');
    return <ArtworkBenchmarkScreen />;
  }
  return <View style={{ flex: 1, justifyContent: 'center', alignItems: 'center' }}><Text>Artwork benchmark is disabled.</Text></View>;
}
