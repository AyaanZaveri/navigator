import "server-only";
import { createHash } from "node:crypto";
import { cookies } from "next/headers";
import { PRIMARY_ACCOUNT_COOKIE, readSession, SESSION_COOKIE, type Session, type SessionUser } from "@/lib/server/session";
import { readNuvioSession, NUVIO_SESSION_COOKIE, type NuvioSession } from "@/lib/server/sync/nuvio/session";
import { stremioBackend } from "@/lib/server/sync/stremio/backend";
import { nuvioBackend } from "@/lib/server/sync/nuvio/backend";
import { jellyfinBackend } from "@/lib/server/sync/jellyfin/backend";
import { JELLYFIN_COOKIE, readJellyfinSession, type JellyfinSession } from "@/lib/server/jellyfin/session";
import type { LibraryBackend, SyncBackend, SyncProvider } from "@/lib/server/sync/types";

export type AccountSession = {
    /** The primary account's identity. Settings and caches use this ID. */
    user: SessionUser;
    issuedAt: number;
    /** Non-secret key that changes with any account or profile change. */
    scopeKey: string;
    /** Jellyfin is primary only when it is the only service signed in. */
    primary: SyncProvider | "jellyfin";
    stremio: Session | null;
    nuvio: NuvioSession | null;
    jellyfin: JellyfinSession | null;
    /** Accounts that keep add-ons, primary first. Empty when only Jellyfin is signed in. */
    backends: SyncBackend[];
    /** Services that share watch progress and history with the accounts, such as Jellyfin. */
    libraryMirrors: LibraryBackend[];
};

type CookieReader = { get(_name: string): { value: string } | undefined };

export async function readAccountSession(jar: CookieReader): Promise<AccountSession | null> {
    const [stremio, nuvio, jellyfin] = await Promise.all([
        readSession(jar.get(SESSION_COOKIE)?.value),
        readNuvioSession(jar.get(NUVIO_SESSION_COOKIE)?.value),
        readJellyfinSession(jar.get(JELLYFIN_COOKIE)?.value),
    ]);
    // Each service works on its own. Jellyfin alone is a full sign-in for progress and history.
    if (!stremio && !nuvio && !jellyfin) return null;
    const preferred = jar.get(PRIMARY_ACCOUNT_COOKIE)?.value;
    const primary: AccountSession["primary"] = !stremio && !nuvio ? "jellyfin"
        : !stremio ? "nuvio" : !nuvio ? "stremio" : preferred === "nuvio" ? "nuvio" : "stremio";
    const stremioAccount = stremio ? { backend: stremioBackend(stremio.authKey), user: stremio.user, issuedAt: stremio.issuedAt } : null;
    const nuvioAccount = nuvio ? {
        backend: nuvioBackend(nuvio),
        user: { _id: `nuvio:${nuvio.user.id}`, email: nuvio.user.email },
        issuedAt: nuvio.issuedAt,
    } : null;
    const accounts = (primary === "nuvio" ? [nuvioAccount, stremioAccount] : [stremioAccount, nuvioAccount])
        .filter(account => account !== null);
    const libraryMirrors = jellyfin ? [jellyfinBackend(jellyfin)] : [];
    // Connecting Jellyfin changes the library, so cached rows must refresh.
    const scope = [...accounts.map(account => `${account.backend.key}:${account.issuedAt}`), ...libraryMirrors.map(mirror => mirror.key)].join("|");
    // Settings and caches belong to the primary service's identity.
    const user = accounts[0]?.user ?? { _id: `jellyfin:${jellyfin!.serverId}:${jellyfin!.userId}`, email: jellyfin!.userName };
    return {
        user,
        issuedAt: Math.max(0, ...accounts.map(account => account.issuedAt)),
        scopeKey: createHash("sha256").update(scope).digest("hex").slice(0, 32),
        primary,
        stremio,
        nuvio,
        jellyfin,
        backends: accounts.map(account => account.backend),
        libraryMirrors,
    };
}

/** Never export bearer credentials from a `use server` module: those exports become public actions. */
export async function getAuthData(): Promise<AccountSession> {
    const session = await readAccountSession(await cookies());
    if (!session) throw new Error("Not authenticated");
    return session;
}
