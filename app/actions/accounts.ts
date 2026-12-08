"use server";

import { cookies } from "next/headers";
import { revalidatePath } from "next/cache";
import { cookieRequiresHttps } from "@/lib/cookie-policy";
import { getAuthData } from "@/lib/server/auth";
import { createSession, SESSION_COOKIE, SESSION_SECONDS } from "@/lib/server/session";
import { NUVIO_SESSION_COOKIE, nuvioSignIn, sealNuvioSession } from "@/lib/server/sync/nuvio/session";
import { listNuvioProfiles, verifyNuvioPin } from "@/lib/server/sync/nuvio/profiles";
import { authenticateStremioProfile, listStremioProfiles } from "@/lib/server/sync/stremio/profiles";
import type { SyncProvider } from "@/lib/server/sync/types";
import { readAccountsOverview, type AccountOverview } from "@/lib/server/account-overview";
import { invalidateAddonCollection, signOutOfNuvio, signOutOfStremio } from "@/app/actions/auth";

export type { AccountOverview } from "@/lib/server/account-overview";

function isProvider(value: unknown): value is SyncProvider {
    return value === "stremio" || value === "nuvio";
}

async function cookieOptions(maxAge = SESSION_SECONDS) {
    return { path: "/", maxAge, sameSite: "lax" as const, secure: cookieRequiresHttps(), httpOnly: true };
}

async function refreshAccountViews() {
    await invalidateAddonCollection();
    revalidatePath("/", "layout");
}

export async function getAccountsOverview(): Promise<AccountOverview[]> {
    return readAccountsOverview(await getAuthData());
}

export async function switchProfile(provider: SyncProvider, profileId: string, pin = ""): Promise<{ error: string | null; pinRequired?: boolean }> {
    if (!isProvider(provider) || typeof profileId !== "string" || !profileId || profileId.length > 200
        || typeof pin !== "string" || pin.length > 32) return { error: "Choose a profile and try again." };
    try {
        const session = await getAuthData();
        const jar = await cookies();
        if (provider === "stremio") {
            const stremio = session.stremio;
            if (!stremio) return { error: "Sign in to Stremio first." };
            const masterKey = stremio.masterKey ?? stremio.authKey;
            const { profiles } = await listStremioProfiles(stremio);
            const profile = profiles.find(item => item.id === profileId);
            if (!profile) return { error: "This profile no longer exists. Reload the page." };
            if (profile.hasPin && !pin) return { error: null, pinRequired: true };
            const result = await authenticateStremioProfile(masterKey, profileId, pin).catch(() => null);
            if (!result) return { error: profile.hasPin ? "Wrong PIN. Try again." : "Stremio couldn’t open this profile. Try again.", pinRequired: profile.hasPin };
            jar.set(SESSION_COOKIE, await createSession(result.authKey, result.user, {
                masterKey, profileId, linked: stremio.linked,
            }), await cookieOptions());
        } else {
            const nuvio = session.nuvio;
            if (!nuvio) return { error: "Sign in to Nuvio first." };
            const { profiles } = await listNuvioProfiles(nuvio);
            const profile = profiles.find(item => item.id === profileId);
            if (!profile) return { error: "This profile no longer exists. Reload the page." };
            if (profile.locked) return { error: "This profile is locked after too many PIN attempts. Try again later." };
            // Respect Nuvio's profile lock. Nuvio checks the PIN and counts tries.
            if (profile.hasPin) {
                if (!pin) return { error: null, pinRequired: true };
                const check = await verifyNuvioPin(nuvio, Number(profile.id), pin);
                if (!check.unlocked) return {
                    pinRequired: true,
                    error: check.retryAfterSeconds > 0 ? "Too many wrong PINs. Try again later." : "Wrong PIN. Try again.",
                };
            }
            jar.set(NUVIO_SESSION_COOKIE, await sealNuvioSession({ ...nuvio, profileId: Number(profile.id) }), await cookieOptions());
        }
        await refreshAccountViews();
        return { error: null };
    } catch {
        return { error: "Couldn’t switch profiles. Check your connection and try again." };
    }
}

export async function signInToNuvio(email: string, password: string): Promise<{ error: string | null }> {
    if (typeof email !== "string" || typeof password !== "string" || !email.trim() || email.length > 320
        || !password || password.length > 4096) return { error: "Enter your Nuvio email and password." };
    try {
        const nuvio = await nuvioSignIn(email.trim(), password);
        if (!nuvio) return { error: "Couldn’t sign in. Check your Nuvio email and password." };
        const jar = await cookies();
        jar.set(NUVIO_SESSION_COOKIE, await sealNuvioSession(nuvio), await cookieOptions());
        await refreshAccountViews();
        return { error: null };
    } catch {
        return { error: "Couldn’t reach Nuvio. Try again." };
    }
}

/** Signs out of one service. Signing out of the last one ends the session. */
export async function signOutAccount(provider: SyncProvider): Promise<{ error: string | null; signedOut: boolean }> {
    if (!isProvider(provider)) return { error: "Choose an account and try again.", signedOut: false };
    const session = await getAuthData().catch(() => null);
    if (!session) return { error: null, signedOut: true };
    if (provider === "nuvio") await signOutOfNuvio();
    else await signOutOfStremio();
    // Jellyfin alone keeps the person signed in.
    const signedOut = !session[provider === "nuvio" ? "stremio" : "nuvio"] && !session.jellyfin;
    if (!signedOut) await refreshAccountViews();
    return { error: null, signedOut };
}
