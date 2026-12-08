import type { StremioAddon } from "@/types/stremio";

export type SyncProvider = "stremio" | "nuvio";

/** One account profile as Navigator shows it. A Stremio profile is a child
 * user of the master account. A Nuvio profile is an index from 1 to 6.
 * Each profile has its own library, progress and add-ons. */
export type AccountProfile = {
    id: string;
    name: string;
    hasPin: boolean;
    locked: boolean;
    isMaster: boolean;
    active: boolean;
    /** Optional avatar color (CSS hex) and image URL from the service. */
    color?: string;
    imageUrl?: string;
};

/** Navigator keeps Stremio's libraryItem shape as its internal sync model.
 * Other backends translate to and from this shape at their boundary. */
export type LibraryItemState = {
    lastWatched?: string | null;
    timeWatched?: number;
    timeOffset?: number;
    overallTimeWatched?: number;
    timesWatched?: number;
    flaggedWatched?: number;
    duration?: number;
    video_id?: string | null;
    watched?: string | null;
    watchedEpisodes?: (number | boolean)[];
    /** Navigator extension: explicit watched episode IDs from backends that
     * store episodes as rows instead of Stremio's ordered bitfield. */
    watchedVideoIds?: string[];
    noNotif?: boolean;
    [key: string]: unknown;
};

export type LibraryItemRecord = {
    _id: string;
    id?: string;
    name: string;
    type: string;
    poster?: string | null;
    posterShape?: string;
    removed?: boolean;
    temp?: boolean;
    _ctime?: string;
    _mtime?: string;
    state?: LibraryItemState;
    behaviorHints?: Record<string, unknown>;
    /** A one-time instruction for row-based backends. It is never stored.
     * Merged reads only add history, so removals must be explicit. */
    navigatorChange?: LibraryChange;
    /** The title is in this service, with nothing watched or saved. It only tells Navigator that
     * the service could answer for the title, so an unmark there is noticed. It is never merged. */
    navigatorPlaceholder?: boolean;
    [key: string]: unknown;
};

export type LibraryChange = {
    /** Remove every resume position for the title. */
    clearProgress?: boolean;
    /** The user marked the movie as not watched. */
    unwatchedMovie?: boolean;
    /** The user marked these episodes as not watched. */
    unwatchedVideoIds?: string[];
};

/** A request failure that may carry the server's Retry-After delay. */
export class SyncRequestError extends Error {
    readonly retryAfterMs?: number;
    readonly status?: number;
    constructor(message: string, retryAfterMs?: number, status?: number) {
        super(message);
        this.name = "SyncRequestError";
        this.retryAfterMs = retryAfterMs;
        this.status = status;
    }
}

/** A service that keeps watch progress and history. */
export interface LibraryBackend {
    readonly provider: SyncProvider | "jellyfin";
    /** Stable, non-secret key for this account and profile. */
    readonly key: string;
    /** `null` reads the recent library, enough for Continue Watching. */
    readLibrary(_ids: string[] | null): Promise<LibraryItemRecord[]>;
    writeLibrary(_changes: LibraryItemRecord[]): Promise<void>;
}

/** A signed-in account. It also keeps add-ons. */
export interface SyncBackend extends LibraryBackend {
    readonly provider: SyncProvider;
    readAddons(): Promise<StremioAddon[]>;
    writeAddons(_addons: StremioAddon[]): Promise<void>;
}

export function retryAfterMs(response: Response): number | undefined {
    const value = response.headers?.get("Retry-After");
    if (!value) return undefined;
    const seconds = Number(value);
    const delay = Number.isFinite(seconds) ? seconds * 1000 : Date.parse(value) - Date.now();
    return Number.isFinite(delay) && delay > 0 ? delay : undefined;
}
