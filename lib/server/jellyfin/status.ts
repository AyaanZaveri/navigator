import "server-only";
import type { JellyfinStatus } from "@/app/actions/jellyfin";
import { localProvidersAllowed } from "@/lib/server/outbound-fetch";
import { readJellyfinSession, type JellyfinSession } from "@/lib/server/jellyfin/session";

/** The Jellyfin card's state for a session, without asking the server. */
export function jellyfinStatusOf(session: JellyfinSession | null): JellyfinStatus {
    const localNetwork = localProvidersAllowed();
    if (!session) return { connected: false, serverName: null, userName: null, server: null, localNetwork, error: null };
    return { connected: true, serverName: session.serverName, userName: session.userName, server: session.server, localNetwork, error: null };
}

/**
 * The Jellyfin card's state from the sealed cookie alone. Pages render it at
 * once; the client then checks that the sign-in still works.
 */
export async function peekJellyfinStatus(cookie: string | undefined): Promise<JellyfinStatus> {
    return jellyfinStatusOf(await readJellyfinSession(cookie).catch(() => null));
}
