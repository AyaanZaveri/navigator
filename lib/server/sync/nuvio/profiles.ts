import "server-only";
import type { AccountProfile } from "../types";
import { NUVIO_API, nuvioRpc } from "./api";
import type { NuvioSession } from "./session";

export type NuvioProfileRow = {
    profile_index: number;
    name?: string | null;
    avatar_color_hex?: string | null;
    avatar_id?: string | null;
    avatar_url?: string | null;
    uses_primary_addons?: boolean | null;
    pin_enabled?: boolean | null;
    pin_locked_until?: string | null;
};

type AvatarRow = { id: string; storage_path?: string | null };

const PROFILE_TTL_MS = 60_000;
const AVATAR_TTL_MS = 60 * 60_000;
const profileCache = new Map<string, { expires: number; rows: Promise<NuvioProfileRow[]> }>();
let avatarCache: { expires: number; urls: Promise<Map<string, string>> } | null = null;

/** Profiles change rarely, and every add-on read needs one. */
export function pullNuvioProfiles(session: Pick<NuvioSession, "accessToken" | "user">, fresh = false): Promise<NuvioProfileRow[]> {
    const cached = profileCache.get(session.user.id);
    if (!fresh && cached && cached.expires > Date.now()) return cached.rows;
    const rows = nuvioRpc<NuvioProfileRow[]>(session.accessToken, "sync_pull_profiles").then(result => {
        if (!Array.isArray(result)) throw new Error("Invalid Nuvio profile response");
        return result.filter(row => Number.isInteger(row?.profile_index) && row.profile_index >= 1 && row.profile_index <= 6)
            .sort((a, b) => a.profile_index - b.profile_index);
    });
    profileCache.set(session.user.id, { expires: Date.now() + PROFILE_TTL_MS, rows });
    rows.catch(() => { if (profileCache.get(session.user.id)?.rows === rows) profileCache.delete(session.user.id); });
    return rows;
}

function avatarUrls(): Promise<Map<string, string>> {
    if (avatarCache && avatarCache.expires > Date.now()) return avatarCache.urls;
    const urls = nuvioRpc<AvatarRow[]>("", "get_avatar_catalog").then(rows => new Map((Array.isArray(rows) ? rows : [])
        .filter(row => typeof row?.id === "string" && typeof row.storage_path === "string" && /^[\w./-]+$/.test(row.storage_path))
        .map(row => [row.id, `${NUVIO_API}/storage/v1/object/public/avatars/${row.storage_path}`])));
    avatarCache = { expires: Date.now() + AVATAR_TTL_MS, urls };
    urls.catch(() => { avatarCache = null; });
    return urls;
}

function safeImage(value: unknown) {
    if (typeof value !== "string") return undefined;
    try { return new URL(value).protocol === "https:" ? value : undefined; } catch { return undefined; }
}

export async function listNuvioProfiles(session: NuvioSession, fresh = true): Promise<{ profiles: AccountProfile[]; limit: number }> {
    const [rows, avatars] = await Promise.all([pullNuvioProfiles(session, fresh), avatarUrls().catch(() => new Map<string, string>())]);
    // A new Nuvio account may not have pushed its first profile yet.
    const list = rows.length ? rows : [{ profile_index: 1, name: "Main" } as NuvioProfileRow];
    return {
        limit: 6,
        profiles: list.map(row => ({
            id: String(row.profile_index),
            name: row.name?.trim().slice(0, 60) || `Profile ${row.profile_index}`,
            hasPin: row.pin_enabled === true,
            locked: !!row.pin_locked_until && Date.parse(row.pin_locked_until) > Date.now(),
            isMaster: row.profile_index === 1,
            active: row.profile_index === session.profileId,
            ...(typeof row.avatar_color_hex === "string" && /^#[\da-f]{6}$/i.test(row.avatar_color_hex) ? { color: row.avatar_color_hex } : {}),
            ...((safeImage(row.avatar_url) ?? (row.avatar_id ? avatars.get(row.avatar_id) : undefined))
                ? { imageUrl: safeImage(row.avatar_url) ?? avatars.get(row.avatar_id!) } : {}),
        })),
    };
}

/** Nuvio checks the PIN and applies its own lockout after failed tries. */
export async function verifyNuvioPin(session: NuvioSession, profileId: number, pin: string) {
    const rows = await nuvioRpc<{ unlocked?: boolean; retry_after_seconds?: number | null }[]>(
        session.accessToken, "verify_profile_pin", { p_profile_id: profileId, p_pin: pin });
    const row = Array.isArray(rows) ? rows[0] : rows;
    return { unlocked: row?.unlocked === true, retryAfterSeconds: Number(row?.retry_after_seconds) || 0 };
}
