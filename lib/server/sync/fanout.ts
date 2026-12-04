import { SyncRequestError, type SyncBackend } from "./types";

/** Reads every signed-in backend. A backend that fails is skipped so one
 * service outage does not hide the other's data. All failing is an error. */
export async function readAll<T>(backends: SyncBackend[], read: (_backend: SyncBackend) => Promise<T>): Promise<T[]> {
    const results = await Promise.allSettled(backends.map(read));
    const values = results.flatMap(result => result.status === "fulfilled" ? [result.value] : []);
    if (!values.length) {
        const failure = results.find((result): result is PromiseRejectedResult => result.status === "rejected");
        throw failure?.reason ?? new SyncRequestError("No account is signed in");
    }
    results.forEach((result, index) => {
        if (result.status === "rejected") console.error(`Couldn’t read ${backends[index].provider}:`, result.reason);
    });
    return values;
}

/** The first backend is the primary account. Its result decides success, so
 * retries follow its rate limits. Other accounts get the same change as a
 * best-effort mirror and log their failures. */
export async function writeAll(backends: SyncBackend[], write: (_backend: SyncBackend) => Promise<void>): Promise<void> {
    const [primary, ...mirrors] = backends;
    if (!primary) throw new SyncRequestError("No account is signed in");
    const [primaryResult, ...mirrorResults] = await Promise.allSettled([write(primary), ...mirrors.map(write)]);
    mirrorResults.forEach((result, index) => {
        if (result.status === "rejected") console.error(`Couldn’t update ${mirrors[index].provider}:`, result.reason);
    });
    if (primaryResult.status === "rejected") throw primaryResult.reason;
}
