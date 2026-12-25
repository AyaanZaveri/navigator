/** Shared Seerr (Jellyseerr, Overseerr) types and status rules. Safe for client code. */

/** Seerr's media availability codes. Overseerr used 6 for DELETED; Seerr moved that to 7 and uses 6 for BLOCKLISTED. */
export const SEERR_MEDIA = { UNKNOWN: 1, PENDING: 2, PROCESSING: 3, PARTIAL: 4, AVAILABLE: 5, BLOCKLISTED: 6, DELETED: 7 } as const;
/** Seerr's request codes. */
export const SEERR_REQUEST = { PENDING: 1, APPROVED: 2, DECLINED: 3, FAILED: 4, COMPLETED: 5 } as const;
/** The permission bits that decide whether the Request button shows. */
export const SEERR_PERMISSION = { ADMIN: 2, REQUEST: 32, REQUEST_MOVIE: 262144, REQUEST_TV: 524288 } as const;

export type SeerrMediaType = "movie" | "tv";

/** What the title page shows, from most to least done. */
export type SeerrState =
    | "available" // everything is on the server
    | "partial" // some seasons are on the server, more can be requested
    | "downloading" // files are on their way right now
    | "processing" // approved or monitored, with nothing downloading yet
    | "pending" // waiting for an admin to approve
    | "declined" // an admin declined the last request
    | "failed" // the download service rejected it
    | "blocked" // an admin blocked this title
    | "requestable"; // nobody asked yet

export type SeerrSeason = {
    seasonNumber: number;
    name: string;
    episodeCount: number;
    poster?: string;
    state: Exclude<SeerrState, "blocked">;
    progress?: SeerrProgress;
};

/** How far the downloads of a title or season are. */
export type SeerrProgress = {
    /** 0 to 99. The last step is the import, after which the title reads as available. */
    percent: number;
    /** Whole minutes until the last file is done, when the download client knows. */
    minutesLeft?: number;
};

export type SeerrTitleStatus =
    | { connected: false }
    | { connected: true; error: string; expired?: boolean }
    | {
        connected: true;
        error?: undefined;
        state: SeerrState;
        /** False when this Seerr user may not request this kind of title. */
        canRequest: boolean;
        /** Regular seasons only, for shows. Specials stay out like Seerr's own season picker. */
        seasons?: SeerrSeason[];
        progress?: SeerrProgress;
        poster?: string;
        /** Opens the title in Seerr's own web app. */
        url: string;
    };

export type SeerrConnection = {
    connected: boolean;
    server: string | null;
    userName: string | null;
    method: "account" | "key" | null;
    /** True in the desktop app, where home network addresses work. */
    localNetwork: boolean;
};

/** One entry of Seerr's live download list, which it reads from Radarr and Sonarr every minute. */
export type SeerrDownload = {
    status?: unknown; episode?: { seasonNumber?: unknown } | null;
    size?: unknown; sizeLeft?: unknown; estimatedCompletionTime?: unknown;
};

/** True when a file is on its way. The list also holds paused, queued and failed downloads, so a list
 * that isn't empty is not enough. "completed" is a finished file on its way into the library. */
export function seerrDownloading(downloads: SeerrDownload[] | undefined, season?: number): boolean {
    return (downloads ?? []).some(item => (item.status === "downloading" || item.status === "completed")
        && (season === undefined || item.episode?.seasonNumber === season));
}

/** The share of the queued bytes that arrived, over every file of the title or season, or undefined when
 * nothing is on its way or no size is known. Files that wait their turn count too, so a season does not
 * run from 0 to 100 once per episode. */
export function seerrProgress(downloads: SeerrDownload[] | undefined, season?: number, now = Date.now()): SeerrProgress | undefined {
    if (!seerrDownloading(downloads, season)) return undefined;
    let size = 0, left = 0, done = 0;
    for (const item of downloads ?? []) {
        if (season !== undefined && item.episode?.seasonNumber !== season) continue;
        if (!["downloading", "completed", "queued", "paused"].includes(String(item.status))) continue;
        if (typeof item.size !== "number" || typeof item.sizeLeft !== "number" || !(item.size > 0)) continue;
        size += item.size;
        left += Math.min(item.size, Math.max(0, item.sizeLeft));
        const end = typeof item.estimatedCompletionTime === "string" ? Date.parse(item.estimatedCompletionTime) : NaN;
        if (end > done) done = end;
    }
    if (!size) return undefined;
    const minutes = Math.ceil((done - now) / 60_000);
    return { percent: Math.min(99, Math.floor((size - left) * 100 / size)), ...(minutes > 0 ? { minutesLeft: minutes } : {}) };
}

/** "42m left", "1h 5m left" or "2d left", as the Play button writes time. */
export function seerrTimeLeft(minutes: number): string {
    if (minutes >= 2880) return `${Math.round(minutes / 1440)}d left`;
    const hours = Math.floor(minutes / 60), rest = minutes % 60;
    return `${[hours ? `${hours}h` : "", rest || !hours ? `${rest}m` : ""].filter(Boolean).join(" ")} left`;
}

type RequestLike = { status?: unknown; is4k?: unknown; seasons?: { seasonNumber?: unknown }[] };

/** The state a non-4K request list reports, newest request first. */
function requestState(requests: RequestLike[] | undefined, season?: number): SeerrState | null {
    const relevant = (requests ?? []).filter(request => request.is4k !== true
        && (season === undefined || !Array.isArray(request.seasons) || request.seasons.some(item => item.seasonNumber === season)));
    for (const request of relevant) {
        if (request.status === SEERR_REQUEST.PENDING) return "pending";
        if (request.status === SEERR_REQUEST.APPROVED) return "processing";
    }
    const last = relevant[0]?.status;
    return last === SEERR_REQUEST.DECLINED ? "declined" : last === SEERR_REQUEST.FAILED ? "failed" : null;
}

/** Maps Seerr's media status, request list and live downloads onto one state. Requests win over UNKNOWN
 * so a fresh request shows as pending even before Seerr updates the media row. PROCESSING only means
 * Radarr or Sonarr has the title, such as a season that airs next year, so it never reads as downloading. */
export function seerrState(status: unknown, requests?: RequestLike[], season?: number, downloads?: SeerrDownload[]): SeerrState {
    if (status === SEERR_MEDIA.AVAILABLE) return "available";
    if (status === SEERR_MEDIA.BLOCKLISTED) return "blocked";
    if (status === SEERR_MEDIA.PARTIAL && season === undefined) return "partial";
    // a download wins over the media row: seerr's jellyfin scan resets a monitored season to UNKNOWN
    // until its next sonarr scan, even while that season downloads
    if (seerrDownloading(downloads, season)) return "downloading";
    const fromRequests = requestState(requests, season);
    if (status === SEERR_MEDIA.PROCESSING) return fromRequests === "pending" ? "pending" : "processing";
    if (status === SEERR_MEDIA.PENDING) return fromRequests ?? "pending";
    // seerr takes no new request for a season that is partly on the server, so it isn't offered
    if (status === SEERR_MEDIA.PARTIAL) return fromRequests === "pending" || fromRequests === "processing" ? fromRequests : "partial";
    return fromRequests === "declined" || fromRequests === "failed" ? fromRequests : fromRequests ?? "requestable";
}

export function seerrCanRequest(permissions: number, type: SeerrMediaType): boolean {
    const has = (bit: number) => (permissions & bit) === bit;
    return has(SEERR_PERMISSION.ADMIN) || has(SEERR_PERMISSION.REQUEST)
        || has(type === "movie" ? SEERR_PERMISSION.REQUEST_MOVIE : SEERR_PERMISSION.REQUEST_TV);
}

/** True when the Request button can send a new request for this state. */
export function seerrStateRequestable(state: SeerrState): boolean {
    return state === "requestable" || state === "partial" || state === "declined" || state === "failed";
}

/** Seasons a new request can still include. */
export function seerrOpenSeasons(seasons: SeerrSeason[] | undefined): SeerrSeason[] {
    return seasons?.filter(season => season.state !== "partial" && seerrStateRequestable(season.state)) ?? [];
}

/** The state the title's button shows. A show follows its seasons: with some left to ask for it reads
 * "partial" even when another season is requested, and otherwise as far as its furthest request got. */
export function seerrDisplayState(type: "movie" | "series", state: SeerrState, seasons: SeerrSeason[] | undefined): SeerrState {
    if (type === "movie" || !seasons?.length || state === "available" || state === "blocked") return state;
    const inFlight = state === "downloading" || state === "processing" || state === "pending";
    if (seerrOpenSeasons(seasons).length) return inFlight ? "partial" : state;
    const states = new Set(seasons.map(season => season.state));
    for (const next of ["downloading", "processing", "pending"] as const) if (state === next || states.has(next)) return next;
    // some episodes are missing, but seerr has nothing left to request
    return state === "partial" ? "available" : state;
}

/** Settings sends this after connecting or disconnecting Seerr, so an open title page updates. */
export const SEERR_STATUS_EVENT = "navigator-seerr-status";
