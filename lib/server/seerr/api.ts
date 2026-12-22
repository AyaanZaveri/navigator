import "server-only";
import { outboundFetch, OutboundRequestError, outboundUrl } from "@/lib/server/outbound-fetch";
import type { SeerrSession } from "./session";

export class SeerrError extends Error {
    constructor(message: string, readonly status = 0) { super(message); this.name = "SeerrError"; }
}

// seerr is self-hosted like jellyfin, so the desktop app may reach it on the home network
const POLICY = { privateNetwork: true, timeoutMs: 10_000, maxBytes: 4 * 1024 * 1024 } as const;
const SESSION_COOKIE = "connect.sid";

/** Accepts `192.168.1.20:5055`, `https://requests.example.com/` and the same with `/api/v1`.
 * Keeps a reverse-proxy path and drops the query and a trailing slash. */
export function normalizeSeerrServer(input: string): string {
    const trimmed = input.trim();
    if (!trimmed || trimmed.length > 2048) throw new OutboundRequestError("Enter your Seerr server address.");
    const url = outboundUrl(/^[a-z][a-z\d+.-]*:\/\//i.test(trimmed) ? trimmed : `http://${trimmed}`, POLICY);
    url.search = "";
    url.pathname = url.pathname.replace(/\/api\/v1(\/.*)?$/i, "").replace(/\/+$/, "");
    return url.href.replace(/\/+$/, "");
}

type Auth = Pick<SeerrSession, "method" | "secret">;
type Request = {
    method?: "GET" | "POST" | "DELETE"; body?: unknown; auth?: Auth; signal?: AbortSignal;
    query?: Record<string, string | number | undefined>;
    /** Only for the first, unauthenticated check of an address. Reports where the server really is. */
    followRedirects?: (_finalUrl: URL) => void;
};

function authHeaders(auth: Auth | undefined): Record<string, string> {
    if (!auth) return {};
    return auth.method === "key" ? { "X-Api-Key": auth.secret } : { Cookie: `${SESSION_COOKIE}=${auth.secret}` };
}

/** One call to Seerr's API. Returns the parsed body and the new session cookie, if Seerr set one. */
export async function seerrRequest<T>(server: string, path: string, request: Request = {}): Promise<{ data: T; session?: string }> {
    const url = new URL(`${server}/api/v1${path}`);
    for (const [key, value] of Object.entries(request.query ?? {})) if (value !== undefined) url.searchParams.set(key, String(value));
    // seerr answers 400 to a "+" or "*" in a query, and URLSearchParams writes both
    url.search = url.search.replace(/\+/g, "%20").replace(/\*/g, "%2A");
    const response = await outboundFetch(url, {
        method: request.method ?? "GET",
        headers: {
            Accept: "application/json",
            ...authHeaders(request.auth),
            ...(request.body === undefined ? {} : { "Content-Type": "application/json" }),
        },
        ...(request.body === undefined ? {} : { body: JSON.stringify(request.body) }),
        signal: request.signal,
        // credentials stay on the server the user entered: a redirect elsewhere is refused
        redirect: request.followRedirects && !request.auth ? "manual" : "error",
    }, { ...POLICY, onFinalUrl: request.followRedirects });
    const text = await response.text().catch(() => "");
    let data: unknown;
    try { data = text ? JSON.parse(text) : undefined; } catch { data = undefined; }
    if (!response.ok) {
        const message = data && typeof data === "object" && typeof (data as { message?: unknown }).message === "string"
            ? (data as { message: string }).message.slice(0, 300) : "Seerr rejected the request.";
        throw new SeerrError(message, response.status);
    }
    const cookies = typeof response.headers.getSetCookie === "function" ? response.headers.getSetCookie() : [response.headers.get("set-cookie") ?? ""];
    const session = cookies.map(cookie => new RegExp(`^${SESSION_COOKIE.replace(".", "\\.")}=([^;]+)`).exec(cookie)?.[1]).find(Boolean);
    return { data: data as T, session };
}

/** Authenticated calls for a connected session. */
export async function seerr<T>(session: SeerrSession, path: string, request: Omit<Request, "auth"> = {}): Promise<T> {
    return (await seerrRequest<T>(session.server, path, { ...request, auth: session })).data;
}

export type SeerrUser = { id?: unknown; displayName?: unknown; username?: unknown; jellyfinUsername?: unknown; email?: unknown; permissions?: unknown };

export function seerrUserName(user: SeerrUser): string {
    for (const value of [user.displayName, user.jellyfinUsername, user.username, user.email]) {
        if (typeof value === "string" && value.trim()) return value.trim().slice(0, 256);
    }
    return "Seerr user";
}

/** Confirms the address is a Seerr server before any credential goes to it. It may redirect, for
 * example from http to https; the returned address is where it ends. */
export async function confirmSeerrServer(address: string): Promise<string> {
    let server = address;
    const { data } = await seerrRequest<{ version?: unknown }>(address, "/status", {
        followRedirects: url => { server = url.href.replace(/\/api\/v1\/status$/i, "").replace(/\/+$/, ""); },
    });
    if (typeof data?.version !== "string") throw new SeerrError("This address is not a Seerr server.");
    // a password goes only to the host the user typed, never to another host it redirects to
    if (new URL(server).hostname !== new URL(address).hostname) throw new SeerrError("This address redirects to a different server.");
    return server;
}

type SignIn = { user: SeerrUser; auth: Auth };

/** Signs in with a username or email and password. Seerr accepts Jellyfin, Emby and Plex-linked
 * accounts through /auth/jellyfin and its own local accounts through /auth/local. Returns null when
 * neither accepts the credentials. */
export async function signInToSeerr(server: string, username: string, password: string): Promise<SignIn | null> {
    const attempts: [string, Record<string, string>][] = [["/auth/jellyfin", { username, password }]];
    // local accounts sign in with an email address
    if (username.includes("@")) attempts.push(["/auth/local", { email: username, password }]);
    for (const [path, body] of attempts) {
        try {
            const { data, session } = await seerrRequest<SeerrUser>(server, path, { method: "POST", body });
            if (!session) throw new SeerrError("Seerr signed in but sent no session.");
            return { user: data, auth: { method: "account", secret: session } };
        } catch (error) {
            // 401 and 403 are wrong credentials, 500 is how older Jellyseerr reports an unknown Jellyfin user
            if (error instanceof SeerrError && [400, 401, 403, 500].includes(error.status)) continue;
            throw error;
        }
    }
    return null;
}

/** Checks an API key. Seerr acts as the key's owner, usually the admin. */
export async function seerrKeyUser(server: string, key: string): Promise<SignIn | null> {
    const auth: Auth = { method: "key", secret: key };
    try {
        const { data } = await seerrRequest<SeerrUser>(server, "/auth/me", { auth });
        return { user: data, auth };
    } catch (error) {
        if (error instanceof SeerrError && [401, 403].includes(error.status)) return null;
        throw error;
    }
}

/** Ends an account session on the server. API keys stay valid. */
export async function signOutOfSeerr(session: SeerrSession) {
    if (session.method === "account") await seerr(session, "/auth/logout", { method: "POST" });
}
