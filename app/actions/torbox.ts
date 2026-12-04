"use server";

import { cookies } from "next/headers";
import { getUser } from "@/app/actions/auth";
import { cookieRequiresHttps } from "@/lib/cookie-policy";
import { redeemTorboxDeviceAuthorization, startTorboxDeviceAuthorization, torboxUser, TorboxError } from "@/lib/server/torbox/api";
import {
    openTorbox, readTorboxKey, sealTorbox, sealTorboxKey, TORBOX_COOKIE, TORBOX_COOKIE_SECONDS, validTorboxKey,
} from "@/lib/server/torbox/credentials";

export type TorboxStatus = { connected: boolean; email: string | null; error: string | null };
export type TorboxSignIn = { code: string; url: string; expiresAt: number; interval: number; attempt: string };
type Result<T> = ({ success: true } & T) | { success: false; error: string };

const DEVICE_AUDIENCE = "navigator-torbox-device";

async function signedIn() {
    return Boolean(await getUser().catch(() => null));
}

async function store(token: string) {
    (await cookies()).set(TORBOX_COOKIE, await sealTorboxKey(token), {
        path: "/", httpOnly: true, secure: cookieRequiresHttps(), sameSite: "lax", maxAge: TORBOX_COOKIE_SECONDS,
    });
}

/** Checks a key with TorBox. Returns the account email, or an error to show. */
async function verify(token: string): Promise<{ email: string | null } | { error: string }> {
    try {
        const user = await torboxUser(token);
        return { email: typeof user?.email === "string" ? user.email : null };
    } catch (error) {
        if (error instanceof TorboxError && [401, 403].includes(error.status)) {
            return { error: "TorBox didn’t accept this key. Check it and try again." };
        }
        return { error: "Couldn’t reach TorBox. Try again in a moment." };
    }
}

export async function getTorboxStatus(): Promise<TorboxStatus> {
    if (!await signedIn()) throw new Error("Sign in to manage TorBox.");
    const token = await readTorboxKey((await cookies()).get(TORBOX_COOKIE)?.value);
    if (!token) return { connected: false, email: null, error: null };
    const checked = await verify(token);
    return "error" in checked
        ? { connected: true, email: null, error: checked.error.startsWith("TorBox didn’t") ? "TorBox no longer accepts this connection. Connect TorBox again." : null }
        : { connected: true, email: checked.email, error: null };
}

/** Starts TorBox's device sign-in. The device code stays encrypted. */
export async function startTorboxSignIn(): Promise<Result<TorboxSignIn>> {
    if (!await signedIn()) return { success: false, error: "Sign in again to connect TorBox" };
    try {
        const start = await startTorboxDeviceAuthorization();
        if (!start?.device_code || !start.code) throw new Error("Missing device code");
        const expiresAt = Date.parse(start.expires_at ?? "") || Date.now() + (start.expires_in ?? 600) * 1000;
        const seconds = Math.max(60, Math.min(3600, Math.round((expiresAt - Date.now()) / 1000)));
        const url = [start.verification_url_complete, start.verification_url, start.friendly_verification_url]
            .find(value => { try { return new URL(value ?? "").protocol === "https:"; } catch { return false; } });
        if (!url) throw new Error("Missing verification URL");
        return {
            success: true, code: start.code, url, expiresAt,
            interval: Math.max(3, Math.min(30, start.interval ?? 5)),
            attempt: await sealTorbox(DEVICE_AUDIENCE, { d: start.device_code }, seconds),
        };
    } catch {
        return { success: false, error: "Couldn’t reach TorBox. Try again in a moment." };
    }
}

export async function finishTorboxSignIn(attempt: string): Promise<Result<{ status: "pending" | "connected"; email: string | null }>> {
    if (!await signedIn()) return { success: false, error: "Sign in again to connect TorBox" };
    const payload = typeof attempt === "string" ? await openTorbox(DEVICE_AUDIENCE, attempt) : null;
    if (typeof payload?.d !== "string") return { success: false, error: "This code expired. Start again." };
    const result = await redeemTorboxDeviceAuthorization(payload.d);
    if (result.status === "pending") return { success: true, status: "pending", email: null };
    if (result.status === "expired") return { success: false, error: "This code expired. Start again." };
    if (result.status !== "authorized" || !validTorboxKey(result.token)) return { success: false, error: "TorBox couldn’t finish the sign-in. Try again." };
    const checked = await verify(result.token);
    if ("error" in checked) return { success: false, error: checked.error };
    await store(result.token);
    return { success: true, status: "connected", email: checked.email };
}

export async function saveTorboxKey(input: string): Promise<Result<{ email: string | null }>> {
    if (!await signedIn()) return { success: false, error: "Sign in again to connect TorBox" };
    const token = typeof input === "string" ? input.trim() : "";
    if (!validTorboxKey(token)) return { success: false, error: "Enter a valid TorBox API key" };
    const checked = await verify(token);
    if ("error" in checked) return { success: false, error: checked.error };
    await store(token);
    return { success: true, email: checked.email };
}

export async function disconnectTorbox(): Promise<Result<object>> {
    if (!await signedIn()) return { success: false, error: "Sign in again to disconnect TorBox" };
    (await cookies()).delete(TORBOX_COOKIE);
    return { success: true };
}
