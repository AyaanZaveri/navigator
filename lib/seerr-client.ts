import { SEERR_STATUS_EVENT, type SeerrTitleStatus } from "@/lib/seerr";

export type SeerrTitleInput = { type: "movie" | "series"; id: string; tmdbId?: number };

const LIMIT = 100;
const FRESH = 60_000;
const known = new Map<string, { status: SeerrTitleStatus; at: number }>();
const running = new Map<string, Promise<SeerrTitleStatus | null>>();
// unknown until the first answer. without a connection there is nothing to ask ahead for
let connected: boolean | undefined;

const keyOf = ({ type, id }: SeerrTitleInput) => `${type}:${id}`;

if (typeof window !== "undefined") window.addEventListener(SEERR_STATUS_EVENT, () => { known.clear(); running.clear(); connected = undefined; });

/** The last state read for a title, so its button is there on the first frame. The page still asks again. */
export function knownSeerrStatus(input: SeerrTitleInput): SeerrTitleStatus | null {
    return known.get(keyOf(input))?.status ?? null;
}

export function rememberSeerrStatus(input: SeerrTitleInput, status: SeerrTitleStatus) {
    connected = status.connected;
    if (!status.connected) { known.clear(); return; }
    if (status.error !== undefined) return;
    const key = keyOf(input);
    known.delete(key);
    known.set(key, { status, at: Date.now() });
    if (known.size > LIMIT) known.delete(known.keys().next().value!);
}

/** Reads the state from Seerr. A card and the page it opens share one request. */
export function readSeerrStatus(input: SeerrTitleInput): Promise<SeerrTitleStatus | null> {
    const key = keyOf(input);
    const current = running.get(key);
    if (current) return current;
    const query = new URLSearchParams({ type: input.type, id: input.id, ...(input.tmdbId ? { tmdbId: String(input.tmdbId) } : {}) });
    const request = fetch(`/api/seerr/title?${query}`)
        .then(async response => response.ok ? await response.json() as SeerrTitleStatus : null)
        .catch(() => null)
        .then(status => {
            // a connection that changed meanwhile dropped this request, so its answer is not kept
            if (running.get(key) === request) { running.delete(key); if (status) rememberSeerrStatus(input, status); }
            return status;
        });
    running.set(key, request);
    return request;
}

/** Asks ahead while the pointer rests on a card. A server library id is not a title Seerr knows. */
export function warmSeerrStatus(input: { type?: string; id: string; tmdbId?: number }) {
    const { type, id, tmdbId } = input;
    if (connected === false || (type !== "movie" && type !== "series") || !/^(?:tmdb:\d+|tt\d+)$/.test(id)) return;
    const entry = known.get(`${type}:${id}`);
    if (!entry || Date.now() - entry.at > FRESH) void readSeerrStatus({ type, id, tmdbId });
}
