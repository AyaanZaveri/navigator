import "server-only";

/** TorBox's public API. https://api-docs.torbox.app */
const TORBOX_API = "https://api.torbox.app/v1/api";

/** The name TorBox shows when someone approves Navigator's sign-in. */
export const TORBOX_APP_NAME = "Navigator";

export class TorboxError extends Error {
    readonly status: number;
    readonly detail: string;
    constructor(message: string, status: number, detail = "") {
        super(message);
        this.name = "TorboxError";
        this.status = status;
        this.detail = detail;
    }
}

type Envelope<T> = { success?: boolean; data?: T; error?: string | null; detail?: string | null };

type Options = {
    token?: string;
    method?: "GET" | "POST";
    query?: Record<string, string | number | boolean | undefined>;
    json?: unknown;
    form?: Record<string, string>;
    timeoutMs?: number;
};

/** Calls TorBox and returns `data`. Errors carry TorBox's own text for
 * classification only; never show it to people as is. */
export async function torboxRequest<T>(path: string, { token, method = "GET", query, json, form, timeoutMs = 15_000 }: Options = {}): Promise<T> {
    const url = new URL(`${TORBOX_API}/${path}`);
    for (const [key, value] of Object.entries(query ?? {})) if (value !== undefined) url.searchParams.set(key, String(value));
    let body: FormData | string | undefined;
    const headers: Record<string, string> = { Accept: "application/json" };
    if (token) headers.Authorization = `Bearer ${token}`;
    if (json !== undefined) { headers["Content-Type"] = "application/json"; body = JSON.stringify(json); }
    if (form) {
        const data = new FormData();
        for (const [key, value] of Object.entries(form)) data.set(key, value);
        body = data;
    }
    const response = await fetch(url, {
        method, headers, body, cache: "no-store", redirect: "error", signal: AbortSignal.timeout(timeoutMs),
    });
    const text = await response.text();
    let envelope: Envelope<T> | null = null;
    try { envelope = text ? JSON.parse(text) as Envelope<T> : null; } catch { /* Not JSON. */ }
    const detail = [envelope?.error, envelope?.detail].filter(Boolean).join(" ").slice(0, 500);
    if (!response.ok || envelope?.success === false) {
        throw new TorboxError(`TorBox request failed (${response.status})`, response.status, detail || text.slice(0, 200));
    }
    return envelope?.data as T;
}

export type TorboxUser = { email?: string; plan?: number; premium_expires_at?: string | null };

export function torboxUser(token: string) {
    return torboxRequest<TorboxUser>("user/me", { token, timeoutMs: 8_000 });
}

export type TorboxDeviceStart = {
    device_code: string; code: string; interval?: number; expires_at?: string; expires_in?: number;
    verification_url?: string; verification_url_complete?: string; friendly_verification_url?: string;
};

export function startTorboxDeviceAuthorization() {
    return torboxRequest<TorboxDeviceStart>("user/auth/device/start", { query: { app: TORBOX_APP_NAME }, timeoutMs: 8_000 });
}

export type TorboxDeviceResult = { status: "authorized"; token: string } | { status: "pending" | "expired" | "failed" };

/** TorBox answers with an error while the code waits for approval. */
export async function redeemTorboxDeviceAuthorization(deviceCode: string): Promise<TorboxDeviceResult> {
    try {
        const data = await torboxRequest<{ access_token?: string }>("user/auth/device/token", {
            method: "POST", json: { device_code: deviceCode }, timeoutMs: 8_000,
        });
        const token = typeof data?.access_token === "string" ? data.access_token.trim() : "";
        return token ? { status: "authorized", token } : { status: "pending" };
    } catch (error) {
        if (!(error instanceof TorboxError)) return { status: "failed" };
        const message = error.detail.toLowerCase();
        if (/expired/.test(message) || error.status === 410) return { status: "expired" };
        if (/pending|not authori[sz]ed|not been used|not used yet|scan the code/.test(message)
            || [400, 404, 409, 425, 428].includes(error.status)) return { status: "pending" };
        return { status: "failed" };
    }
}

/** Hashes TorBox already has. TorBox accepts up to 100 hashes per request. */
export async function torboxCachedHashes(token: string, hashes: string[]): Promise<Set<string>> {
    const cached = new Set<string>();
    for (let index = 0; index < hashes.length; index += 100) {
        const chunk = hashes.slice(index, index + 100);
        const data = await torboxRequest<Record<string, unknown> | unknown[] | null>("torrents/checkcached", {
            token, method: "POST", query: { format: "object", list_files: false }, json: { hashes: chunk }, timeoutMs: 10_000,
        });
        const keys = Array.isArray(data)
            ? data.map(item => (item as { hash?: unknown })?.hash)
            : Object.keys(data ?? {});
        for (const key of keys) if (typeof key === "string") cached.add(key.toLowerCase());
    }
    return cached;
}

export type TorboxFile = { id?: number; name?: string; short_name?: string; absolute_path?: string; mimetype?: string; size?: number };

/** Adds a cached torrent to the account. TorBox refuses it when it is not cached. */
export async function addCachedTorrent(token: string, magnet: string): Promise<number> {
    const data = await torboxRequest<{ torrent_id?: number; id?: number }>("torrents/createtorrent", {
        token, method: "POST", form: { magnet, add_only_if_cached: "true", allow_zip: "false" }, timeoutMs: 20_000,
    });
    const id = data?.torrent_id ?? data?.id;
    if (!Number.isInteger(id)) throw new TorboxError("TorBox did not return a torrent", 502);
    return id!;
}

export async function torrentFiles(token: string, torrentId: number): Promise<TorboxFile[]> {
    const data = await torboxRequest<{ files?: TorboxFile[] }>("torrents/mylist", {
        token, query: { id: torrentId, bypass_cache: true }, timeoutMs: 10_000,
    });
    return Array.isArray(data?.files) ? data.files : [];
}

export async function torrentDownloadLink(token: string, torrentId: number, fileId: number): Promise<string> {
    const link = await torboxRequest<string>("torrents/requestdl", {
        token, query: { token, torrent_id: torrentId, file_id: fileId, zip_link: false, redirect: false }, timeoutMs: 15_000,
    });
    const url = typeof link === "string" ? new URL(link) : null;
    if (!url || url.protocol !== "https:") throw new TorboxError("TorBox did not return a link", 502);
    return url.href;
}
