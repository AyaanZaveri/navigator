import "server-only";
import type { StremioUser } from "@/types/stremio";
import type { AccountProfile } from "../types";
import { stremioRequest } from "./api";

type ProfileData = { name?: unknown; hasPin?: unknown; locked?: unknown };
type ProfileUser = StremioUser & {
    parent_id?: string | null;
    premiumPrefs?: { userProfiles?: Record<string, ProfileData> | null } | null;
    features?: { profiles?: number } | null;
};

export async function getStremioUser(authKey: string): Promise<ProfileUser> {
    const result = await stremioRequest(authKey, "GetUser", {}, 8_000);
    const user = result?.user ?? result;
    if (typeof user?._id !== "string" || typeof user.email !== "string") throw new Error("Invalid Stremio account response");
    return user;
}

/** Lists the account's profiles. Accounts without Stremio profiles return a
 * single entry for the account itself. */
export async function listStremioProfiles(session: { authKey: string; masterKey?: string; user: { _id: string } }) {
    const master = await getStremioUser(session.masterKey ?? session.authKey);
    const masterId = master.parent_id || master._id;
    const entries = Object.entries(master.premiumPrefs?.userProfiles ?? {});
    if (!entries.some(([id]) => id === masterId)) entries.unshift([masterId, {}]);
    const profiles: AccountProfile[] = entries.map(([id, data]) => ({
        id,
        name: typeof data?.name === "string" && data.name.trim() ? data.name.trim().slice(0, 60) : id === masterId ? "Main profile" : "Profile",
        hasPin: data?.hasPin === true,
        locked: data?.locked === true,
        isMaster: id === masterId,
        active: id === session.user._id,
    }));
    // The account's own profile comes first, then Stremio's order.
    profiles.sort((a, b) => Number(b.isMaster) - Number(a.isMaster));
    return { profiles, limit: Math.max(1, Number(master.features?.profiles) || 1) };
}

/** Exchanges the master key for the selected profile's own key. */
export async function authenticateStremioProfile(masterKey: string, profileId: string, pin: string) {
    const result = await stremioRequest(masterKey, "premiumPrefs/AuthenticateProfile", { profileId, pin }, 10_000);
    if (typeof result?.authKey !== "string" || !result.authKey || result.authKey.length > 1024
        || typeof result.user?._id !== "string" || typeof result.user.email !== "string") {
        throw new Error("Stremio couldn’t open this profile");
    }
    return result as { authKey: string; user: StremioUser };
}
