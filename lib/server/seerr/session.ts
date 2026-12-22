import "server-only";
import { cookies } from "next/headers";
import { EncryptJWT, jwtDecrypt } from "jose";
import { sessionKey } from "@/lib/server/session";

export const SEERR_COOKIE = "navigator-seerr";
/** API keys last until they are reset. Account sign-ins last as long as Seerr keeps its session cookie. */
export const SEERR_COOKIE_SECONDS = 365 * 24 * 60 * 60;
const AUDIENCE = "navigator-seerr";

export type SeerrSession = {
    /** The server's base URL, including any reverse-proxy path, without a trailing slash or /api/v1. */
    server: string;
    /** account: Seerr's own session cookie from a Jellyfin or local sign-in. key: an API key from Seerr settings. */
    method: "account" | "key";
    /** The `connect.sid` cookie value, or the API key. It never reaches client code. */
    secret: string;
    userId: number;
    userName: string;
    permissions: number;
};

function validSession(value: Partial<SeerrSession>): value is SeerrSession {
    return typeof value.server === "string" && /^https?:\/\//.test(value.server) && value.server.length <= 2048
        && (value.method === "account" || value.method === "key")
        && typeof value.secret === "string" && /^[\x21-\x7e]{8,4096}$/.test(value.secret)
        && typeof value.userId === "number" && Number.isSafeInteger(value.userId) && value.userId > 0
        && typeof value.userName === "string" && value.userName.length <= 256
        && typeof value.permissions === "number" && Number.isSafeInteger(value.permissions) && value.permissions >= 0;
}

export async function sealSeerrSession(session: SeerrSession): Promise<string> {
    return new EncryptJWT({ ...session })
        .setProtectedHeader({ alg: "dir", enc: "A256GCM", typ: "JWT" })
        .setIssuer("navigator").setAudience(AUDIENCE).setSubject(String(session.userId))
        .setIssuedAt().setExpirationTime(`${SEERR_COOKIE_SECONDS}s`).encrypt(await sessionKey());
}

export async function readSeerrSession(value: string | undefined): Promise<SeerrSession | null> {
    if (!value || value.length > 8192 || value.split(".").length !== 5) return null;
    try {
        const { payload } = await jwtDecrypt(value, await sessionKey(), {
            issuer: "navigator", audience: AUDIENCE, keyManagementAlgorithms: ["dir"],
            contentEncryptionAlgorithms: ["A256GCM"], requiredClaims: ["exp", "iat", "sub"],
        });
        const session: Partial<SeerrSession> = {
            server: payload.server as string, method: payload.method as SeerrSession["method"],
            secret: payload.secret as string, userId: payload.userId as number,
            userName: payload.userName as string, permissions: payload.permissions as number,
        };
        return validSession(session) && String(session.userId) === payload.sub ? session : null;
    } catch { return null; }
}

/** The connected Seerr server from this request's cookie, or null. */
export async function currentSeerrSession(): Promise<SeerrSession | null> {
    return readSeerrSession((await cookies()).get(SEERR_COOKIE)?.value);
}
