import { continueWatchingKey } from '@/lib/continue-watching';
import { Button } from '@/components/ui/button';
import { Text } from '@/components/ui/text';
import { stremioStreams } from '@/lib/stream-session';
import { accountStatusKey } from '@/lib/media-source';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useIsFocused } from 'expo-router';
import { View } from 'react-native';

const accountKey = accountStatusKey;
const catalogKey = ['home-addon-catalogs'] as const;

export function AccountSettings() {
  const focused = useIsFocused();
  const client = useQueryClient();
  const account = useQuery({
    queryKey: accountKey,
    queryFn: ({ signal }) => stremioStreams.hasSession(signal),
    enabled: focused,
    staleTime: 0,
    retry: false,
  });
  const signOut = useMutation({
    mutationFn: async () => {
      await client.cancelQueries({ queryKey: accountKey });
      await stremioStreams.signOut();
    },
    onSuccess: async () => {
      await client.cancelQueries({ queryKey: accountKey });
      client.setQueryData(accountKey, false);
      await client.cancelQueries({ queryKey: catalogKey });
      client.removeQueries({ queryKey: catalogKey });
      await client.cancelQueries({ queryKey: ['addon-title'] });
      client.removeQueries({ queryKey: ['addon-title'] });
      client.removeQueries({ queryKey: ['title-summary'] });
      await client.cancelQueries({ queryKey: continueWatchingKey });
      client.setQueryData(continueWatchingKey, []);
    },
  });
  return <View className="gap-2 pt-4">
    <Text role="heading" className="text-lg font-nav-medium">Account</Text>
    <Text className="font-nav-medium">Stremio</Text>
    <Text variant="muted" accessibilityLiveRegion="polite">
      {account.isPending ? 'Checking account…' : account.isError ? 'Could not check your account.' : account.data === true ? 'Signed in on this device.' : 'Not signed in. Sign in when you select Play on a title.'}
    </Text>
    {account.data === true && <Button testID="settings-sign-out" variant="outline" className="justify-start" loading={signOut.isPending}
      accessibilityLabel="Sign out of Stremio" haptic="selection" onPress={() => signOut.mutate()}>
      <Text>Sign out</Text>
    </Button>}
    {account.isError && <Button variant="secondary" className="self-start" loading={account.isFetching} onPress={() => void account.refetch()}><Text>Check again</Text></Button>}
    {signOut.isError && <Text accessibilityRole="alert" className="text-destructive text-sm">{signOut.error instanceof Error ? signOut.error.message : 'Could not sign out on this device. Try again.'}</Text>}
  </View>;
}
