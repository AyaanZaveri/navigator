import "server-only";
import { cache } from "react";
import { getTMDBToken } from "@/lib/tmdb-credentials";
import { currentSeerrSession, type SeerrSession } from "@/lib/server/seerr/session";

/** The connected Seerr server when it answers in TMDB's place, which is only without a TMDB token. */
export const seerrInPlaceOfTMDB = cache(async (): Promise<SeerrSession | null> =>
    await getTMDBToken() ? null : currentSeerrSession());

/** TMDB's titles can be read, with a token or through Seerr. */
export async function hasTMDBSource(): Promise<boolean> {
    return Boolean(await getTMDBToken() || await seerrInPlaceOfTMDB());
}
