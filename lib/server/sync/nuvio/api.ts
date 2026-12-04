import "server-only";
import { retryAfterMs, SyncRequestError } from "../types";

/** Nuvio's hosted sync server, a Supabase project. The publishable key is
 * public and the documented key for third-party clients.
 * https://nuvio.tv/docs/server-api */
export const NUVIO_API = "https://api.nuvio.tv";
export const NUVIO_PUBLISHABLE_KEY = "sb_publishable_1Clq8rlTVACkdcZuqr6_AD__xUUC_EN";

export class NuvioAuthError extends SyncRequestError {}

export function requestStatus(error: unknown) {
    return typeof (error as { status?: unknown })?.status === "number" ? (error as { status: number }).status : undefined;
}

type RequestOptions = { token?: string; method?: "GET" | "POST"; body?: unknown; timeoutMs?: number };

export async function nuvioFetch<T>(path: string, { token, method = "GET", body, timeoutMs = 10_000 }: RequestOptions = {}): Promise<T> {
    const response = await fetch(`${NUVIO_API}${path}`, {
        method,
        headers: {
            apikey: NUVIO_PUBLISHABLE_KEY,
            ...(token ? { Authorization: `Bearer ${token}` } : {}),
            ...(body !== undefined ? { "Content-Type": "application/json" } : {}),
        },
        ...(body !== undefined ? { body: JSON.stringify(body) } : {}),
        cache: "no-store", redirect: "manual", signal: AbortSignal.timeout(timeoutMs),
    });
    if (response.status === 401) throw new NuvioAuthError("Nuvio session expired", undefined, 401);
    if (!response.ok) throw new SyncRequestError(`Nuvio request failed (${response.status})`, retryAfterMs(response), response.status);
    if (response.status === 204) return undefined as T;
    const text = await response.text();
    return (text ? JSON.parse(text) : undefined) as T;
}

export function nuvioRpc<T>(token: string, name: string, body: Record<string, unknown> = {}, timeoutMs?: number) {
    return nuvioFetch<T>(`/rest/v1/rpc/${name}`, { token, method: "POST", body, timeoutMs });
}

/** A documented direct table read with PostgREST filters. */
export function nuvioSelect<T>(token: string, table: string, query: Record<string, string>) {
    return nuvioFetch<T[]>(`/rest/v1/${table}?${new URLSearchParams(query)}`, { token });
}

/** PostgREST `in` filter. Values are quoted because IDs contain colons. */
export function inList(values: string[]) {
    return `in.(${values.map(value => `"${value.replace(/["\\]/g, match => `\\${match}`)}"`).join(",")})`;
}
