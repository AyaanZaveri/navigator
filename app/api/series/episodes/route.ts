import { getTMDBEpisodes } from "@/lib/tmdb-discovery";
import { getMetadataProvider, getPreferAddonMetadata } from "@/lib/server/metadata-provider";

export async function GET(request: Request) {
    const params = new URL(request.url).searchParams;
    const id = params.get("id") ?? "";
    const season = Number(params.get("season"));
    if (!/^(?:tmdb:[1-9]\d*|tt\d+)$/.test(id) || !params.has("season") || !Number.isSafeInteger(season) || season < 0 || season > 10000) {
        return new Response(null, { status: 400 });
    }
    try {
        const useNativeTMDB = id.startsWith("tmdb:") && await getMetadataProvider() !== "cinemeta"
            && !await getPreferAddonMetadata();
        const fetchEpisodes = async () => (await import("@/app/actions/tv-shows")).fetchEpisodes(id, season, request.signal);
        let fallback = false;
        const episodes = useNativeTMDB ? await getTMDBEpisodes(id, season, request.signal).catch(async error => {
            request.signal.throwIfAborted();
            // one failed TMDB answer must not empty the season: this asks TMDB once more, then Cinemeta
            const found = await fetchEpisodes();
            if (!found.length) throw error;
            fallback = true;
            return found;
        }) : await fetchEpisodes();
        request.signal.throwIfAborted();
        return Response.json(episodes, { headers: { "Cache-Control": fallback ? "no-store" : "private, max-age=300", Vary: "Cookie" } });
    } catch {
        return new Response(null, { status: 502, headers: { "Cache-Control": "no-store" } });
    }
}
