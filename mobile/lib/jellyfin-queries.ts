import { readJellyfinSession } from './jellyfin-session';

/** The signed-in Jellyfin server and user on this device, without the token. */
export const jellyfinSessionKey = ['jellyfin-session'] as const;

export async function loadJellyfinAccount() {
  const session = await readJellyfinSession();
  return session ? { server: session.server, serverName: session.serverName, userName: session.userName } : null;
}
