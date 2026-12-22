"use server";

import { cookies } from "next/headers";
import { revalidatePath } from "next/cache";
import { getUser } from "@/app/actions/auth";
import { cookieRequiresHttps } from "@/lib/cookie-policy";
import { localProvidersAllowed, OutboundRequestError } from "@/lib/server/outbound-fetch";
import { getTMDBToken } from "@/lib/tmdb-credentials";
import { resolveTMDBId } from "@/lib/tmdb";
import {
    seerrCanRequest, seerrProgress, seerrState,
    type SeerrConnection, type SeerrDownload, type SeerrSeason, type SeerrTitleStatus,
} from "@/lib/seerr";
import {
    confirmSeerrServer, normalizeSeerrServer, seerr, SeerrError, seerrKeyUser, seerrUserName,
    signInToSeerr, signOutOfSeerr, type SeerrUser,
} from "@/lib/server/seerr/api";
import { currentSeerrSession, sealSeerrSession, SEERR_COOKIE, SEERR_COOKIE_SECONDS, type SeerrSession } from "@/lib/server/seerr/session";
import { seerrImage, seerrTMDBId } from "@/lib/server/seerr/titles";

export type SeerrConnectInput =
    | { server: string; method: "account"; username: string; password: string }
    | { server: string; method: "key"; apiKey: string };
type Result<T> = ({ success: true } & T) | { success: false; error: string };

async function signedIn() {
    return Boolean(await getUser().catch(() => null));
}

function connectionOf(session: SeerrSession | null): SeerrConnection {
    return {
        connected: !!session, server: session?.server ?? null, userName: session?.userName ?? null,
        method: session?.method ?? null, localNetwork: localProvidersAllowed(),
    };
}

function addressError(error: unknown): string {
    if (error instanceof OutboundRequestError) {
        return localProvidersAllowed()
            ? "Enter a valid server address, such as 192.168.1.20:5055."
            : "Enter your server’s public address. Home network addresses work only in the desktop app.";
    }
    if (error instanceof SeerrError && /^This address/.test(error.message)) return `${error.message} Check the address.`;
    return "Couldn’t reach this server. Check the address and that Seerr is running.";
}

export async function getSeerrConnection(): Promise<SeerrConnection> {
    if (!await signedIn()) throw new Error("Sign in first.");
    return connectionOf(await currentSeerrSession());
}

export async function connectSeerr(input: SeerrConnectInput): Promise<Result<{ connection: SeerrConnection }>> {
    if (!await signedIn()) return { success: false, error: "Sign in again to connect Seerr" };
    if (typeof input?.server !== "string" || !input.server.trim()) return { success: false, error: "Enter your Seerr server address" };
    let server: string;
    try { server = await confirmSeerrServer(normalizeSeerrServer(input.server)); } catch (error) { return { success: false, error: addressError(error) }; }
    let signIn: Awaited<ReturnType<typeof signInToSeerr>>;
    try {
        if (input.method === "key") {
            const key = typeof input.apiKey === "string" ? input.apiKey.trim() : "";
            if (!key || key.length > 512 || !/^[\x21-\x7e]+$/.test(key)) return { success: false, error: "Enter a valid Seerr API key" };
            signIn = await seerrKeyUser(server, key);
            if (!signIn) return { success: false, error: "Seerr didn’t accept this API key. Copy it again from Seerr’s General settings." };
        } else {
            const username = typeof input.username === "string" ? input.username.trim() : "";
            const password = typeof input.password === "string" ? input.password : "";
            if (!username || username.length > 256 || password.length > 4096) return { success: false, error: "Enter your username or email" };
            signIn = await signInToSeerr(server, username, password);
            if (!signIn) return { success: false, error: "Couldn’t sign in. Check your username and password, and that Seerr lets this account sign in." };
        }
    } catch (error) {
        return { success: false, error: addressError(error) };
    }
    const user: SeerrUser = signIn.user ?? {};
    const userId = typeof user.id === "number" ? user.id : Number(user.id);
    if (!Number.isSafeInteger(userId) || userId <= 0) return { success: false, error: "Seerr sent an unexpected sign-in response." };
    const session: SeerrSession = {
        server, method: signIn.auth.method, secret: signIn.auth.secret, userId,
        userName: seerrUserName(user), permissions: typeof user.permissions === "number" ? user.permissions : 0,
    };
    (await cookies()).set(SEERR_COOKIE, await sealSeerrSession(session), {
        path: "/", httpOnly: true, secure: cookieRequiresHttps(), sameSite: "lax", maxAge: SEERR_COOKIE_SECONDS,
    });
    // seerr supplies titles without a TMDB token, so open pages read them again
    revalidatePath("/", "layout");
    return { success: true, connection: connectionOf(session) };
}

export async function disconnectSeerr(): Promise<Result<{ connection: SeerrConnection }>> {
    const session = await currentSeerrSession();
    // ends the seerr session when the server is reachable, and forgets it either way
    if (session) await signOutOfSeerr(session).catch(() => {});
    (await cookies()).delete(SEERR_COOKIE);
    revalidatePath("/", "layout");
    return { success: true, connection: connectionOf(null) };
}

type MediaInfo = {
    status?: unknown;
    downloadStatus?: SeerrDownload[];
    requests?: { id?: number; status?: unknown; is4k?: unknown; seasons?: { seasonNumber?: unknown }[] }[];
    seasons?: { seasonNumber?: unknown; status?: unknown }[];
};
type Details = {
    mediaInfo?: MediaInfo;
    posterPath?: unknown;
    seasons?: { seasonNumber?: unknown; name?: unknown; episodeCount?: unknown; posterPath?: unknown }[];
};

async function titleId(session: SeerrSession, type: "movie" | "series", id: string, tmdbId: number | undefined) {
    if (typeof tmdbId === "number" && Number.isSafeInteger(tmdbId) && tmdbId > 0) return tmdbId;
    if (typeof id !== "string" || id.length > 128) return undefined;
    if (/^tmdb:\d+$/.test(id)) return Number(id.slice(5));
    const token = await getTMDBToken();
    const known = token ? await resolveTMDBId(id, type, token).catch(() => undefined) : undefined;
    if (known) return known;
    // seerr has its own TMDB access, so a title page needs no token to find its ID
    const imdbId = /^tt\d+/.exec(id)?.[0];
    return imdbId ? seerrTMDBId(session, imdbId, type, AbortSignal.timeout(6000)) : undefined;
}

function sessionError(error: unknown): { connected: true; error: string; expired?: boolean } {
    // seerr answers 403 when its session cookie has expired, and 401 for a reset API key
    if (error instanceof SeerrError && (error.status === 401 || error.status === 403)) {
        return { connected: true, error: "Seerr no longer accepts this sign-in. Connect it again in Settings.", expired: true };
    }
    return { connected: true, error: "Couldn’t reach Seerr." };
}

/** Availability and request state of one title on the connected Seerr server. */
export async function getSeerrTitleStatus(input: { type: "movie" | "series"; id: string; tmdbId?: number }): Promise<SeerrTitleStatus> {
    if (!await signedIn()) return { connected: false };
    const session = await currentSeerrSession();
    if (!session) return { connected: false };
    const type = input?.type === "series" ? "tv" : "movie";
    let tmdbId: number | undefined;
    let details: Details;
    try {
        tmdbId = await titleId(session, input?.type === "series" ? "series" : "movie", input?.id, input?.tmdbId);
        if (!tmdbId) return { connected: true, error: "Seerr can’t find this title." };
        details = await seerr<Details>(session, `/${type}/${tmdbId}`, { signal: AbortSignal.timeout(6000) });
    } catch (error) {
        if (error instanceof SeerrError && error.status === 404) return { connected: true, error: "Seerr can’t find this title." };
        return sessionError(error);
    }
    // newest request first, so a fresh request decides the state
    const requests = [...(details?.mediaInfo?.requests ?? [])].sort((a, b) => (b.id ?? 0) - (a.id ?? 0));
    const downloads = details?.mediaInfo?.downloadStatus;
    const state = seerrState(details?.mediaInfo?.status, requests, undefined, downloads);
    const seasons = type === "tv" ? (details?.seasons ?? []).flatMap((season): SeerrSeason[] => {
        const number = season.seasonNumber;
        if (typeof number !== "number" || number <= 0) return [];
        const info = details.mediaInfo?.seasons?.find(item => item.seasonNumber === number);
        const seasonState = state === "available" ? "available" : seerrState(info?.status, requests, number, downloads);
        return [{
            seasonNumber: number,
            name: typeof season.name === "string" && season.name.trim() ? season.name.trim().slice(0, 120) : `Season ${number}`,
            episodeCount: typeof season.episodeCount === "number" ? season.episodeCount : 0,
            poster: seerrImage(season.posterPath, "w342"),
            state: seasonState === "blocked" ? "requestable" : seasonState,
            progress: seasonState === "downloading" ? seerrProgress(downloads, number) : undefined,
        }];
    }) : undefined;
    return {
        connected: true, state, seasons, progress: state === "available" ? undefined : seerrProgress(downloads), canRequest: seerrCanRequest(session.permissions, type),
        poster: seerrImage(details?.posterPath, "w342"), url: `${session.server}/${type}/${tmdbId}`,
    };
}

/** Sends a request. Shows need the season numbers to ask for. */
export async function requestSeerrTitle(input: { type: "movie" | "series"; id: string; tmdbId?: number; seasons?: number[] }):
    Promise<Result<{ status: SeerrTitleStatus }>> {
    if (!await signedIn()) return { success: false, error: "Sign in again to request titles" };
    const session = await currentSeerrSession();
    if (!session) return { success: false, error: "Connect Seerr in Settings first" };
    const type = input?.type === "series" ? "tv" : "movie";
    const tmdbId = await titleId(session, input?.type === "series" ? "series" : "movie", input?.id, input?.tmdbId).catch(() => undefined);
    if (!tmdbId) return { success: false, error: "Seerr can’t find this title." };
    const seasons = Array.isArray(input?.seasons)
        ? [...new Set(input.seasons.filter(value => Number.isSafeInteger(value) && value > 0 && value < 1000))] : [];
    if (type === "tv" && !seasons.length) return { success: false, error: "Choose at least one season" };
    try {
        const created = await seerr<{ id?: unknown }>(session, "/request", {
            method: "POST",
            body: type === "movie" ? { mediaType: "movie", mediaId: tmdbId } : { mediaType: "tv", mediaId: tmdbId, seasons },
        });
        // seerr answers 202 with only a message when every season is on the server or already asked for
        if (typeof created?.id !== "number") return { success: false, error: "Seerr has nothing left to request here." };
    } catch (error) {
        if (error instanceof SeerrError) {
            if (error.status === 409) return { success: false, error: "This title is already requested." };
            if (error.status === 401) return { success: false, error: "Seerr no longer accepts this sign-in. Connect it again in Settings." };
            if (error.status === 403) {
                // seerr reports quota limits and missing permissions with 403 and a readable message
                return { success: false, error: /quota/i.test(error.message) ? "You’ve reached your request limit in Seerr." : "Your Seerr account can’t request this title." };
            }
            if (error.status >= 500) return { success: false, error: "Seerr couldn’t send the request to Radarr or Sonarr. Ask your server admin to check Seerr’s services." };
        }
        return { success: false, error: "Couldn’t reach Seerr. Try again in a moment." };
    }
    return { success: true, status: await getSeerrTitleStatus({ type: input.type, id: input.id, tmdbId }) };
}

