import "server-only";
import { EncryptJWT, jwtDecrypt } from "jose";
import { SESSION_SECONDS, sessionKey } from "@/lib/server/session";
import { nuvioFetch, requestStatus } from "./api";

export const NUVIO_SESSION_COOKIE = "navigator-nuvio";
/** Refresh this long before the access token expires. Hosted tokens last
 * seven days, so any visit in that week keeps the session alive. */
const REFRESH_MARGIN_MS = 24 * 60 * 60 * 1000;

export type NuvioSession = {
    accessToken: string;
    refreshToken: string;
    /** Access token expiry, in epoch milliseconds. */
    expiresAt: number;
    user: { id: string; email: string };
    /** Nuvio profile index, 1 to 6. */
    profileId: number;
    issuedAt: number;
};

type TokenResponse = {
    access_token?: unknown; refresh_token?: unknown; expires_in?: unknown; expires_at?: unknown;
    user?: { id?: unknown; email?: unknown };
};

function validProfile(value: unknown): value is number {
    return Number.isInteger(value) && (value as number) >= 1 && (value as number) <= 6;
}

function fromTokens(data: TokenResponse, previous?: Pick<NuvioSession, "user" | "profileId" | "issuedAt">): NuvioSession {
    const accessToken = data.access_token, refreshToken = data.refresh_token;
    const id = data.user?.id ?? previous?.user.id, email = data.user?.email ?? previous?.user.email;
    if (typeof accessToken !== "string" || !accessToken || accessToken.length > 2048
        || typeof refreshToken !== "string" || !refreshToken || refreshToken.length > 512
        || typeof id !== "string" || !id || typeof email !== "string") throw new Error("Invalid Nuvio sign-in response");
    const expiresAt = typeof data.expires_at === "number" ? data.expires_at * 1000
        : Date.now() + (typeof data.expires_in === "number" ? data.expires_in * 1000 : 3_600_000);
    return { accessToken, refreshToken, expiresAt, user: { id, email }, profileId: previous?.profileId ?? 1, issuedAt: previous?.issuedAt ?? Date.now() };
}

export async function nuvioSignIn(email: string, password: string): Promise<NuvioSession | null> {
    try {
        return fromTokens(await nuvioFetch<TokenResponse>("/auth/v1/token?grant_type=password", {
            method: "POST", body: { email, password },
        }));
    } catch (error) {
        // GoTrue answers a wrong password with 400.
        if (requestStatus(error) === 400 || requestStatus(error) === 401) return null;
        throw error;
    }
}

export async function nuvioSignOut(session: NuvioSession) {
    // Supabase signs out every device by default. End only this session, so the
    // user's Nuvio apps on other devices stay signed in.
    await nuvioFetch("/auth/v1/logout?scope=local", { method: "POST", token: session.accessToken, body: {}, timeoutMs: 5_000 });
}

export async function sealNuvioSession(session: NuvioSession): Promise<string> {
    return new EncryptJWT({ ...session })
        .setProtectedHeader({ alg: "dir", enc: "A256GCM", typ: "JWT" })
        .setIssuer("navigator").setAudience("navigator-nuvio").setSubject(session.user.id)
        .setIssuedAt().setExpirationTime(`${SESSION_SECONDS}s`).encrypt(await sessionKey());
}

export async function readNuvioSession(value: string | undefined): Promise<NuvioSession | null> {
    if (!value || value.length > 4096 || value.split(".").length !== 5) return null;
    try {
        const { payload } = await jwtDecrypt(value, await sessionKey(), {
            issuer: "navigator", audience: "navigator-nuvio", keyManagementAlgorithms: ["dir"],
            contentEncryptionAlgorithms: ["A256GCM"], requiredClaims: ["exp", "iat", "sub"], maxTokenAge: `${SESSION_SECONDS}s`,
        });
        const user = payload.user as NuvioSession["user"] | undefined;
        if (typeof payload.accessToken !== "string" || typeof payload.refreshToken !== "string"
            || typeof payload.expiresAt !== "number" || typeof payload.issuedAt !== "number" || !validProfile(payload.profileId)
            || typeof user?.id !== "string" || user.id !== payload.sub || typeof user.email !== "string") return null;
        return {
            accessToken: payload.accessToken, refreshToken: payload.refreshToken, expiresAt: payload.expiresAt,
            user: { id: user.id, email: user.email }, profileId: payload.profileId, issuedAt: payload.issuedAt,
        };
    } catch { return null; }
}

export function nuvioNeedsRefresh(session: NuvioSession, now = Date.now()) {
    return session.expiresAt - now < REFRESH_MARGIN_MS;
}

// Nuvio rotates refresh tokens. Concurrent requests that carry the same old
// cookie must share one refresh, or the second use could revoke the session.
const refreshes = new Map<string, Promise<NuvioSession | null>>();

/** Returns a refreshed session, or null when Nuvio rejects the refresh token. */
export function refreshNuvioSession(session: NuvioSession): Promise<NuvioSession | null> {
    let pending = refreshes.get(session.refreshToken);
    if (!pending) {
        pending = nuvioFetch<TokenResponse>("/auth/v1/token?grant_type=refresh_token", {
            method: "POST", body: { refresh_token: session.refreshToken },
        }).then(data => fromTokens(data, session)).catch(error => {
            // A revoked or reused refresh token. The user must sign in again.
            if (requestStatus(error) === 400 || requestStatus(error) === 401) return null;
            throw error;
        });
        refreshes.set(session.refreshToken, pending);
        // Keep the result inside Nuvio's reuse window for late requests.
        const forget = () => setTimeout(() => refreshes.delete(session.refreshToken), 60_000);
        pending.then(forget, forget);
    }
    return pending;
}
