import "server-only";
import type { AccountSession } from "@/lib/server/auth";
import { listNuvioProfiles } from "@/lib/server/sync/nuvio/profiles";
import { listStremioProfiles } from "@/lib/server/sync/stremio/profiles";
import type { AccountProfile } from "@/lib/server/sync/types";

/** What the account menu shows for the active profile. */
export type HeaderProfile = { name: string | null; avatarUrl: string | null };

type Listed = { profiles: AccountProfile[] };

function active(listed: Listed | null) {
    const profile = listed?.profiles.find(item => item.active);
    return profile ? { profile, shared: listed!.profiles.length > 1 } : null;
}

/** The main account names the profile. Only Nuvio profiles have pictures, so
 * the picture comes from the active Nuvio profile when Nuvio is signed in. */
export async function readHeaderProfile(session: AccountSession): Promise<HeaderProfile> {
    const { nuvio, stremio } = session;
    const [nuvioProfiles, stremioProfiles] = await Promise.all([
        // Profiles are cached for a minute, so page loads do not refetch them.
        nuvio ? listNuvioProfiles(nuvio, false).catch(() => null) : null,
        // Stremio has no profile pictures. Fetch its profiles only to name a child profile.
        session.primary === "stremio" && stremio?.profileId ? listStremioProfiles(stremio).catch(() => null) : null,
    ]);
    const nuvioActive = active(nuvioProfiles);
    const primary = session.primary === "nuvio" ? nuvioActive : active(stremioProfiles);
    return {
        // One profile adds nothing to the email. Several profiles need the name.
        name: primary?.shared ? primary.profile.name : null,
        avatarUrl: nuvioActive?.profile.imageUrl ?? null,
    };
}
