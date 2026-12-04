import "server-only";
import { createHash } from "node:crypto";
import type { AccountSession } from "@/lib/server/auth";
import { listNuvioProfiles } from "@/lib/server/sync/nuvio/profiles";
import { listStremioProfiles } from "@/lib/server/sync/stremio/profiles";
import type { AccountProfile, SyncProvider } from "@/lib/server/sync/types";

export type AccountOverview = {
    provider: SyncProvider;
    email: string;
    primary: boolean;
    /** Null while the profiles are unknown. */
    profiles: AccountProfile[] | null;
    profileLimit: number;
    profilesError: string | null;
};

type Listed = { profiles: AccountProfile[]; limit: number };

const MAX_KNOWN = 500;
/** The last profile list read for each account. Pages show it at once, and
 * it covers a failed read until the next one succeeds. */
const known = new Map<string, Listed>();

function remember(key: string, listed: Listed) {
    known.delete(key);
    known.set(key, listed);
    if (known.size > MAX_KNOWN) known.delete(known.keys().next().value!);
}

function accountKey(provider: SyncProvider, session: AccountSession) {
    if (provider === "nuvio") return `nuvio:${session.nuvio?.user.id}`;
    // Never keep a Stremio key itself as a map key.
    return `stremio:${createHash("sha256").update(session.stremio?.masterKey ?? session.stremio?.authKey ?? "").digest("hex")}`;
}

/** The session decides which profile is active, even in a remembered list. */
function activeIn(provider: SyncProvider, session: AccountSession, listed: Listed): Listed {
    const active = provider === "nuvio" ? String(session.nuvio?.profileId) : session.stremio?.user._id;
    return { ...listed, profiles: listed.profiles.map(profile => ({ ...profile, active: profile.id === active })) };
}

function list(provider: SyncProvider, session: AccountSession): Promise<Listed> {
    return provider === "nuvio" ? listNuvioProfiles(session.nuvio!) : listStremioProfiles(session.stremio!);
}

function providers(session: AccountSession): SyncProvider[] {
    const signedIn = (["stremio", "nuvio"] as const).filter(provider => session[provider]);
    return signedIn.sort((a, b) => Number(b === session.primary) - Number(a === session.primary));
}

const ERRORS: Record<SyncProvider, string> = {
    stremio: "Couldn’t load Stremio profiles.",
    nuvio: "Couldn’t load Nuvio profiles.",
};

function overview(provider: SyncProvider, session: AccountSession, listed: Listed | null, error: string | null): AccountOverview {
    const email = provider === "nuvio" ? session.nuvio!.user.email : session.stremio!.user.email;
    return {
        provider, email, primary: session.primary === provider,
        profiles: listed?.profiles ?? null, profileLimit: listed?.limit ?? 1, profilesError: error,
    };
}

/** What Navigator already knows, without a network request. */
export function peekAccountsOverview(session: AccountSession): AccountOverview[] {
    return providers(session).map(provider => {
        const listed = known.get(accountKey(provider, session));
        return overview(provider, session, listed ? activeIn(provider, session, listed) : null, null);
    });
}

/** Reads each account's profiles. A failed read retries once, then falls
 * back to the last known list. */
export async function readAccountsOverview(session: AccountSession): Promise<AccountOverview[]> {
    return Promise.all(providers(session).map(async provider => {
        const key = accountKey(provider, session);
        const listed = await list(provider, session).catch(() => list(provider, session)).catch(error => {
            console.error(`Couldn’t load ${provider} profiles:`, error);
            return null;
        });
        if (listed) {
            remember(key, listed);
            return overview(provider, session, listed, null);
        }
        const last = known.get(key);
        return last ? overview(provider, session, activeIn(provider, session, last), null)
            : overview(provider, session, null, ERRORS[provider]);
    }));
}
