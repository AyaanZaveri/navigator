"use server";

import { cookies } from "next/headers";
import { getUser } from "@/app/actions/auth";
import { cookieRequiresHttps } from "@/lib/cookie-policy";
import { localProvidersAllowed, OutboundRequestError } from "@/lib/server/outbound-fetch";
import { authenticateJellyfin, JellyfinError, jellyfinUser, normalizeJellyfinServer, signOutOfJellyfin } from "@/lib/server/jellyfin/api";
import {
    JELLYFIN_COOKIE, JELLYFIN_COOKIE_SECONDS, newJellyfinDeviceId, readJellyfinSession, sealJellyfinSession,
} from "@/lib/server/jellyfin/session";

export type JellyfinStatus = {
    connected: boolean;
    serverName: string | null;
    userName: string | null;
    /** The server address, to show which server is connected. */
    server: string | null;
    /** True in the desktop app, where home network addresses work. */
    localNetwork: boolean;
    error: string | null;
};
export type JellyfinConnectInput = { server: string; username: string; password: string };
type Result<T> = ({ success: true } & T) | { success: false; error: string };

async function signedIn() {
    return Boolean(await getUser().catch(() => null));
}

async function current() {
    return readJellyfinSession((await cookies()).get(JELLYFIN_COOKIE)?.value);
}

function addressError(error: unknown): string {
    if (error instanceof OutboundRequestError) {
        return localProvidersAllowed()
            ? "Enter a valid server address, such as 192.168.1.20:8096."
            : "Enter your server’s public address. Home network addresses work only in the desktop app.";
    }
    if (error instanceof JellyfinError && error.message.startsWith("This address")) return `${error.message} Check the address.`;
    return "Couldn’t reach this server. Check the address and that the server is on.";
}

export async function getJellyfinStatus(): Promise<JellyfinStatus> {
    if (!await signedIn()) throw new Error("Sign in to Stremio or Nuvio first.");
    const localNetwork = localProvidersAllowed();
    const session = await current();
    if (!session) return { connected: false, serverName: null, userName: null, server: null, localNetwork, error: null };
    const connected = { connected: true, serverName: session.serverName, userName: session.userName, server: session.server, localNetwork };
    try {
        // A slow or offline server must not hold back the Accounts page.
        await jellyfinUser(session, AbortSignal.timeout(4000));
        return { ...connected, error: null };
    } catch (error) {
        // A revoked token needs a new sign-in. An offline server keeps the connection.
        return error instanceof JellyfinError && error.status === 401
            ? { ...connected, error: "Jellyfin no longer accepts this sign-in. Sign out, then sign in again." }
            : { ...connected, error: null };
    }
}

export async function connectJellyfin(input: JellyfinConnectInput): Promise<Result<{ serverName: string; userName: string }>> {
    if (!await signedIn()) return { success: false, error: "Sign in to Stremio or Nuvio first" };
    const username = typeof input?.username === "string" ? input.username.trim() : "";
    const password = typeof input?.password === "string" ? input.password : "";
    if (typeof input?.server !== "string" || !input.server.trim()) return { success: false, error: "Enter your Jellyfin server address" };
    if (!username || username.length > 256 || password.length > 4096) return { success: false, error: "Enter your Jellyfin username" };
    let server: string;
    try { server = normalizeJellyfinServer(input.server); } catch (error) { return { success: false, error: addressError(error) }; }
    const deviceId = newJellyfinDeviceId();
    try {
        const result = await authenticateJellyfin(server, deviceId, username, password);
        if (!result) return { success: false, error: "Couldn’t sign in. Check your Jellyfin username and password." };
        (await cookies()).set(JELLYFIN_COOKIE, await sealJellyfinSession({ ...result, deviceId }), {
            path: "/", httpOnly: true, secure: cookieRequiresHttps(), sameSite: "lax", maxAge: JELLYFIN_COOKIE_SECONDS,
        });
        return { success: true, serverName: result.serverName, userName: result.userName };
    } catch (error) {
        return { success: false, error: addressError(error) };
    }
}

export async function disconnectJellyfin(): Promise<Result<object>> {
    if (!await signedIn()) return { success: false, error: "Sign in to Stremio or Nuvio first" };
    const session = await current();
    // Revoke the token on the server when it is reachable. Disconnect either way.
    if (session) await signOutOfJellyfin(session).catch(() => undefined);
    (await cookies()).delete(JELLYFIN_COOKIE);
    return { success: true };
}
