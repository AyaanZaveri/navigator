/** Remembers the last header avatar, so a reload renders the same picture
 * before the profile read finishes instead of a placeholder. */
export const HEADER_AVATAR_COOKIE = "navigator-header-avatar";

const MAX_AGE = 60 * 60 * 24 * 365;

// the user id keeps one account's picture out of another account's header.
// "none" records an account without a picture, so its marble shows at once.
export function encodeHeaderAvatar(userId: string, avatarUrl: string | null) {
    return encodeURIComponent(JSON.stringify([userId, avatarUrl ?? "none"]));
}

/** Returns the remembered URL, "none", or undefined when nothing applies. */
export function decodeHeaderAvatar(value: string | undefined, userId: string): string | undefined {
    if (!value || !userId) return undefined;
    try {
        const parsed: unknown = JSON.parse(decodeURIComponent(value));
        if (!Array.isArray(parsed) || parsed[0] !== userId || typeof parsed[1] !== "string") return undefined;
        const url = parsed[1];
        // the cookie is client-writable, so accept only web image URLs.
        return url === "none" || /^https?:\/\//i.test(url) ? url : undefined;
    } catch {
        return undefined;
    }
}

export function rememberHeaderAvatar(userId: string, avatarUrl: string | null) {
    if (!userId || typeof document === "undefined") return;
    const value = encodeHeaderAvatar(userId, avatarUrl);
    if (document.cookie.split("; ").includes(`${HEADER_AVATAR_COOKIE}=${value}`)) return;
    document.cookie = `${HEADER_AVATAR_COOKIE}=${value}; path=/; max-age=${MAX_AGE}; samesite=lax`;
}
