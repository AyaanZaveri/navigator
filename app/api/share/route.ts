import { fetchMediaDetails } from "@/app/actions";
import { getTMDBPerson } from "@/lib/tmdb-discovery";
import { shareMetadata } from "@/lib/share-metadata";

/**
 * The preview card for a shared title, series or person link. Title pages need
 * an account, so the proxy sends link-preview bots here instead. This route
 * makes one metadata request and returns only the card tags. The CDN keeps the
 * answer for a day, so repeat previews of the same link start no function.
 */
const MOVIE = /^\/movie\/(tmdb(?::|%3A)[1-9]\d*|tt\d+)\/?$/i;
const SERIES = /^\/series\/(tmdb(?::|%3A)[1-9]\d*|tt\d+)(?:\/\d+\/[1-9]\d*)?\/?$/i;
const PERSON = /^\/person\/([1-9]\d*)\/?$/;

function escape(value: string) {
    return value.replace(/[&<>"']/g, character => `&#${character.charCodeAt(0)};`);
}

async function card(path: string) {
    const movie = path.match(MOVIE);
    const series = path.match(SERIES);
    const person = path.match(PERSON);
    if (movie || series) {
        const item = await fetchMediaDetails(decodeURIComponent((movie ?? series)![1]), movie ? "movie" : "series");
        if (!item) return null;
        return shareMetadata({
            title: movie && item.year ? `${item.name} (${item.year})` : item.name,
            description: item.description,
            image: item.background || item.poster,
            wide: !!item.background,
        });
    }
    if (person) {
        const item = await getTMDBPerson(Number(person[1]));
        return shareMetadata({ title: item.name, description: item.biography, image: item.poster });
    }
    return null;
}

export async function GET(request: Request) {
    const path = new URL(request.url).searchParams.get("path") ?? "";
    const metadata = await card(path).catch(() => null);
    if (!metadata) return new Response(null, { status: 404, headers: { "Cache-Control": "public, s-maxage=3600" } });
    const og = metadata.openGraph as { title: string; description?: string; images?: string[] };
    const twitter = metadata.twitter as { card: string };
    const tags = [
        ["og:title", og.title], ["og:description", og.description], ["og:site_name", "Navigator"], ["og:type", "website"],
        ["og:image", og.images?.[0]],
    ].filter((tag): tag is string[] => !!tag[1]).map(([key, value]) => `<meta property="${key}" content="${escape(value)}">`);
    const names = [
        ["description", og.description], ["robots", "noindex, nofollow"], ["twitter:card", twitter.card],
        ["twitter:title", og.title], ["twitter:description", og.description], ["twitter:image", og.images?.[0]],
    ].filter((tag): tag is string[] => !!tag[1]).map(([key, value]) => `<meta name="${key}" content="${escape(value)}">`);
    const html = `<!doctype html><html lang="en"><head><meta charset="utf-8"><title>${escape(String(metadata.title))}</title>${[...tags, ...names].join("")}</head>`
        + `<body><h1>${escape(og.title)}</h1>${og.description ? `<p>${escape(og.description)}</p>` : ""}<p>Sign in to Navigator to open this page.</p></body></html>`;
    return new Response(html, {
        headers: {
            "Content-Type": "text/html; charset=utf-8",
            "Cache-Control": "public, s-maxage=86400, stale-while-revalidate=604800",
            "X-Robots-Tag": "noindex, nofollow",
        },
    });
}
