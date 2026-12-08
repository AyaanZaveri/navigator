import "server-only";
import { outboundFetch, OutboundRequestError, outboundUrl } from "@/lib/server/outbound-fetch";
import type { JellyfinSession } from "./session";

export class JellyfinError extends Error {
    constructor(message: string, readonly status = 0) { super(message); this.name = "JellyfinError"; }
}

const CLIENT = "Navigator";
const VERSION = "1.0.0";
const POLICY = { privateNetwork: true, timeoutMs: 15_000, maxBytes: 16 * 1024 * 1024 } as const;

/** Accepts `192.168.1.20:8096`, `https://media.example.com/jellyfin/` and similar input.
 * Keeps a reverse-proxy path, drops the query, a trailing slash and the `/web` client path. */
export function normalizeJellyfinServer(input: string): string {
    const trimmed = input.trim();
    if (!trimmed || trimmed.length > 2048) throw new OutboundRequestError("Enter your Jellyfin server address.");
    const url = outboundUrl(/^[a-z][a-z\d+.-]*:\/\//i.test(trimmed) ? trimmed : `http://${trimmed}`, POLICY);
    url.search = "";
    url.pathname = url.pathname.replace(/\/web(\/.*)?$/i, "").replace(/\/+$/, "");
    return url.href.replace(/\/+$/, "");
}

const quote = (value: string) => `"${value.replace(/["\\\r\n]/g, "")}"`;

/** Jellyfin identifies each client and device in one header, with the token when signed in. */
function authorization(deviceId: string, token?: string) {
    return `MediaBrowser Client=${quote(CLIENT)}, Device=${quote(CLIENT)}, DeviceId=${quote(deviceId)}, Version=${quote(VERSION)}`
        + (token ? `, Token=${quote(token)}` : "");
}

type Request = {
    method?: "GET" | "POST" | "DELETE"; body?: unknown; token?: string; signal?: AbortSignal;
    query?: Record<string, string | number | boolean | undefined>;
    /** Only for the first, unauthenticated check of an address. Reports where the server really is. */
    followRedirects?: (_finalUrl: URL) => void;
};

export async function jellyfinRequest<T>(server: string, deviceId: string, path: string, request: Request = {}): Promise<T> {
    const url = new URL(server + path);
    for (const [key, value] of Object.entries(request.query ?? {})) if (value !== undefined) url.searchParams.set(key, String(value));
    const response = await outboundFetch(url, {
        method: request.method ?? "GET",
        headers: {
            Accept: "application/json",
            Authorization: authorization(deviceId, request.token),
            ...(request.body === undefined ? {} : { "Content-Type": "application/json" }),
        },
        ...(request.body === undefined ? {} : { body: JSON.stringify(request.body) }),
        signal: request.signal,
        // Credentials stay on the server the user entered. A redirect elsewhere is refused.
        redirect: request.followRedirects && !request.token ? "manual" : "error",
    }, { ...POLICY, onFinalUrl: request.followRedirects });
    if (!response.ok) {
        void response.body?.cancel();
        throw new JellyfinError("Jellyfin rejected the request.", response.status);
    }
    if (response.status === 204) return undefined as T;
    const text = await response.text();
    return (text ? JSON.parse(text) : undefined) as T;
}

/** Authenticated calls for a connected session. */
export function jellyfin<T>(session: JellyfinSession, path: string, request: Omit<Request, "token"> = {}) {
    return jellyfinRequest<T>(session.server, session.deviceId, path, { ...request, token: session.token });
}

type PublicInfo = { ServerName?: unknown; Id?: unknown; ProductName?: unknown };
type AuthResult = { AccessToken?: unknown; User?: { Id?: unknown; Name?: unknown }; ServerId?: unknown };

/** Signs in with a username and password. Returns null when Jellyfin rejects them. */
export async function authenticateJellyfin(address: string, deviceId: string, username: string, password: string):
    Promise<Pick<JellyfinSession, "server" | "token" | "userId" | "userName" | "serverId" | "serverName"> | null> {
    // The public info call confirms that this address is a Jellyfin server before sending a password.
    // It may redirect, for example from http to https. Later calls use the address it ends at.
    let server = address;
    const info = await jellyfinRequest<PublicInfo>(address, deviceId, "/System/Info/Public", {
        followRedirects: url => {
            const base = url.href.replace(/\/System\/Info\/Public$/i, "");
            if (base !== url.href) server = base.replace(/\/+$/, "");
        },
    });
    // A password goes only to the host the user typed, never to another host it redirects to.
    if (new URL(server).hostname !== new URL(address).hostname) throw new JellyfinError("This address redirects to a different server.");
    if (typeof info?.Id !== "string" || (typeof info.ProductName === "string" && !/jellyfin/i.test(info.ProductName))) {
        throw new JellyfinError("This address is not a Jellyfin server.");
    }
    let result: AuthResult;
    try {
        result = await jellyfinRequest<AuthResult>(server, deviceId, "/Users/AuthenticateByName", {
            method: "POST", body: { Username: username, Pw: password },
        });
    } catch (error) {
        if (error instanceof JellyfinError && [400, 401, 403].includes(error.status)) return null;
        throw error;
    }
    const token = result?.AccessToken, userId = result?.User?.Id, userName = result?.User?.Name;
    if (typeof token !== "string" || typeof userId !== "string" || typeof userName !== "string") {
        throw new JellyfinError("Jellyfin sent an unexpected sign-in response.");
    }
    return {
        server, token, userId, userName,
        serverId: typeof result.ServerId === "string" ? result.ServerId : info.Id,
        serverName: typeof info.ServerName === "string" && info.ServerName.trim() ? info.ServerName.trim().slice(0, 256) : "Jellyfin",
    };
}

/** Ends this device's session on the server, so the token stops working. */
export async function signOutOfJellyfin(session: JellyfinSession) {
    await jellyfin(session, "/Sessions/Logout", { method: "POST" });
}

/** Confirms the token still works. */
export async function jellyfinUser(session: JellyfinSession, signal?: AbortSignal) {
    return jellyfin<{ Id?: string; Name?: string }>(session, `/Users/${encodeURIComponent(session.userId)}`, { signal });
}
