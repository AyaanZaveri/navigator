import { JellyfinSignIn } from '@/components/details/jellyfin-sign-in';
import { Button } from '@/components/ui/button';
import { Text } from '@/components/ui/text';
import { continueWatchingKey } from '@/lib/continue-watching';
import { jellyfinSessionKey, loadJellyfinAccount } from '@/lib/jellyfin-queries';
import { jellyfinSource } from '@/lib/jellyfin-session';
import { accountStatusKey } from '@/lib/media-source';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { View } from 'react-native';

/** The Jellyfin server section of Settings: a sign-in form, or the connected server. */
export function JellyfinSettings() {
  const client = useQueryClient();
  const account = useQuery({ queryKey: jellyfinSessionKey, queryFn: loadJellyfinAccount, staleTime: Infinity });
  const signOut = useMutation({
    mutationFn: () => jellyfinSource.signOut(),
    onSuccess: async () => {
      client.setQueryData(jellyfinSessionKey, null);
      client.removeQueries({ queryKey: [...jellyfinSessionKey, 'availability'] });
      client.setQueryData(accountStatusKey, false);
      await client.cancelQueries({ queryKey: continueWatchingKey });
      client.setQueryData(continueWatchingKey, []);
    },
  });

  return <View className="gap-3 pt-4" testID="jellyfin-settings">
    <Text role="heading" className="text-lg font-nav-medium">Jellyfin server</Text>
    {account.isPending ? null : account.data ? <>
      <View className="gap-1">
        <Text className="font-nav-medium" numberOfLines={1}>{account.data.serverName}</Text>
        <Text variant="muted" selectable numberOfLines={2}>Signed in as {account.data.userName} at {account.data.server}</Text>
      </View>
      <Button testID="jellyfin-sign-out" variant="outline" className="justify-start" loading={signOut.isPending}
        accessibilityLabel={`Sign out of ${account.data.serverName}`} haptic="selection" onPress={() => signOut.mutate()}>
        <Text>Sign out</Text>
      </Button>
      {signOut.isError && <Text accessibilityRole="alert" className="text-sm text-destructive">
        {signOut.error instanceof Error ? signOut.error.message : 'Could not sign out on this device. Try again.'}
      </Text>}
    </> : <>
      <Text variant="muted">Sign in to play movies and shows from your own Jellyfin server.</Text>
      <JellyfinSignIn presentation="page" />
    </>}
  </View>;
}
