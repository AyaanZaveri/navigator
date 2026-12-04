import "server-only";
import { EncryptJWT, jwtDecrypt, type JWTPayload } from "jose";
import { sessionKey } from "@/lib/server/session";

export const TORBOX_COOKIE = "navigator-torbox";
/** A TorBox key has no expiry, so the cookie lasts a year like other keys. */
export const TORBOX_COOKIE_SECONDS = 365 * 24 * 60 * 60;

/** Encrypts a payload with Navigator's session key. Each purpose has its own
 * audience, so a value made for one purpose is rejected by the others. */
export async function sealTorbox(audience: string, payload: JWTPayload, seconds: number): Promise<string> {
    return new EncryptJWT(payload)
        .setProtectedHeader({ alg: "dir", enc: "A256GCM", typ: "JWT" })
        .setIssuer("navigator").setAudience(audience)
        .setIssuedAt().setExpirationTime(`${seconds}s`).encrypt(await sessionKey());
}

export async function openTorbox(audience: string, value: string | undefined, maxLength = 4096): Promise<JWTPayload | null> {
    if (!value || value.length > maxLength || value.split(".").length !== 5) return null;
    try {
        const { payload } = await jwtDecrypt(value, await sessionKey(), {
            issuer: "navigator", audience, keyManagementAlgorithms: ["dir"],
            contentEncryptionAlgorithms: ["A256GCM"], requiredClaims: ["exp", "iat"],
        });
        return payload;
    } catch { return null; }
}

/** TorBox keys are printable ASCII without spaces. */
export function validTorboxKey(value: unknown): value is string {
    return typeof value === "string" && value.length >= 8 && value.length <= 512 && /^[\x21-\x7e]+$/.test(value);
}

export function sealTorboxKey(token: string) {
    return sealTorbox("navigator-torbox", { token }, TORBOX_COOKIE_SECONDS);
}

export async function readTorboxKey(value: string | undefined): Promise<string | null> {
    const payload = await openTorbox("navigator-torbox", value);
    return validTorboxKey(payload?.token) ? payload.token : null;
}
