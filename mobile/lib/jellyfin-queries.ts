import type { MediaItem } from './home-catalog';
import { knownJellyfinAvailability, loadJellyfinAvailability, readJellyfinSession } from './jellyfin-session';

/** The signed-in Jellyfin server and user on this device, without the token. */
export const jellyfinSessionKey = ['jellyfin-session'] as const;

export async function loadJellyfinAccount() {
  const session = await readJellyfinSession();
  return session ? { server: session.server, serverName: session.serverName, userName: session.userName } : null;
}

/** Under the session key, so a sign-in or sign-out refreshes it. */
export const jellyfinAvailabilityKey = (item: Pick<MediaItem, 'id' | 'type'>) => [...jellyfinSessionKey, 'availability', item.type, item.id] as const;

/** Query options for whether the library has a title. The index in memory
 * answers at once, then one check confirms it. */
export function jellyfinAvailabilityQuery(item: Pick<MediaItem, 'id' | 'type'>) {
  const known = knownJellyfinAvailability(item);
  return {
    queryKey: jellyfinAvailabilityKey(item),
    queryFn: ({ signal }: { signal: AbortSignal }) => loadJellyfinAvailability(item, signal),
    ...(known ? { initialData: known, initialDataUpdatedAt: 0 } : {}),
    staleTime: 60_000,
  };
}
