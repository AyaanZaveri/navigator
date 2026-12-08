import "server-only";
import { randomUUID } from "node:crypto";
import { EncryptJWT, jwtDecrypt } from "jose";
import { sessionKey } from "@/lib/server/session";

export const JELLYFIN_COOKIE = "navigator-jellyfin";
/** Jellyfin access tokens last until they are revoked, so the cookie lasts a year like other keys. */
export const JELLYFIN_COOKIE_SECONDS = 365 * 24 * 60 * 60;
const AUDIENCE = "navigator-jellyfin";

export type JellyfinSession = {
    /** The server's base URL, including any reverse-proxy path, without a trailing slash. */
    server: string;
    token: string;
    userId: string;
    userName: string;
    serverId: string;
    serverName: string;
    /** Jellyfin lists each device once. Keep one ID per connection. */
    deviceId: string;
};

const ID = /^[0-9a-f-]{8,64}$/i;

function validSession(value: Partial<JellyfinSession>): value is JellyfinSession {
    return typeof value.server === "string" && /^https?:\/\//.test(value.server) && value.server.length <= 2048
        && typeof value.token === "string" && /^[\x21-\x7e]{8,512}$/.test(value.token)
        && typeof value.userId === "string" && ID.test(value.userId)
        && typeof value.userName === "string" && value.userName.length <= 256
        && typeof value.serverId === "string" && value.serverId.length <= 128
        && typeof value.serverName === "string" && value.serverName.length <= 256
        && typeof value.deviceId === "string" && ID.test(value.deviceId);
}

export function newJellyfinDeviceId() {
    return randomUUID();
}

export async function sealJellyfinSession(session: JellyfinSession): Promise<string> {
    return new EncryptJWT({ ...session })
        .setProtectedHeader({ alg: "dir", enc: "A256GCM", typ: "JWT" })
        .setIssuer("navigator").setAudience(AUDIENCE).setSubject(session.userId)
        .setIssuedAt().setExpirationTime(`${JELLYFIN_COOKIE_SECONDS}s`).encrypt(await sessionKey());
}

export async function readJellyfinSession(value: string | undefined): Promise<JellyfinSession | null> {
    if (!value || value.length > 8192 || value.split(".").length !== 5) return null;
    try {
        const { payload } = await jwtDecrypt(value, await sessionKey(), {
            issuer: "navigator", audience: AUDIENCE, keyManagementAlgorithms: ["dir"],
            contentEncryptionAlgorithms: ["A256GCM"], requiredClaims: ["exp", "iat", "sub"],
        });
        const session: Partial<JellyfinSession> = {
            server: payload.server as string, token: payload.token as string, userId: payload.userId as string,
            userName: payload.userName as string, serverId: payload.serverId as string,
            serverName: payload.serverName as string, deviceId: payload.deviceId as string,
        };
        return validSession(session) && session.userId === payload.sub ? session : null;
    } catch { return null; }
}
