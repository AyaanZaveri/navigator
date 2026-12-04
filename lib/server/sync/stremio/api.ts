import "server-only";
import { retryAfterMs, SyncRequestError } from "../types";

export const STREMIO_API = "https://api.strem.io/api";

/** Calls one api.strem.io method. `method` is the request type in Pascal
 * case, optionally under a path such as `premiumPrefs/`. stremio-core sends
 * `type` for account calls but not for datastore calls. */
export async function stremioRequest(authKey: string | null, method: string, body: Record<string, unknown>, timeoutMs = 10_000) {
    const slash = method.lastIndexOf("/") + 1;
    const type = method.slice(slash);
    const path = method.slice(0, slash) + type.charAt(0).toLowerCase() + type.slice(1);
    const response = await fetch(`${STREMIO_API}/${path}`, {
        method: "POST", headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ ...(type.startsWith("Datastore") ? {} : { type }), ...(authKey ? { authKey } : {}), ...body }),
        cache: "no-store", redirect: "manual", signal: AbortSignal.timeout(timeoutMs),
    });
    if (!response.ok) throw new SyncRequestError(`Stremio request failed (${response.status})`, retryAfterMs(response));
    const data = await response.json();
    if (data?.error) throw new SyncRequestError(typeof data.error?.message === "string" ? data.error.message : "Stremio rejected the request");
    return data.result;
}
