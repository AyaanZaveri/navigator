type SearchIdentity = { type: string; id: string; name: string; year?: number; imdbId?: string; tmdbId?: number; preferAddonMetadata?: boolean };

export const searchItemKey = (item: Pick<SearchIdentity, "type" | "id">) => `${item.type}:${item.id}`;

export function uniqueSearchItems<T extends Pick<SearchIdentity, "type" | "id">>(items: T[]): T[] {
    const seen = new Set<string>();
    return items.filter(item => {
        const key = searchItemKey(item);
        if (seen.has(key)) return false;
        seen.add(key);
        return true;
    });
}

function titleKey(item: SearchIdentity) {
    return item.name?.toLowerCase().replace(/[^\p{L}\p{N}]+/gu, "");
}

/** Add-ons may return IMDb IDs for a title returned by TMDB. Match explicit
 * IDs first, with the existing title/year heuristic only across sources. */
export function sameSearchTitle(a: SearchIdentity, b: SearchIdentity) {
    if (a.type !== b.type) return false;
    if (a.id === b.id) return true;
    if (a.type === "person" || b.type === "person") return false;
    const imdb = (item: SearchIdentity) => item.imdbId || (/^tt\d+$/.test(item.id) ? item.id : undefined);
    const tmdb = (item: SearchIdentity) => item.tmdbId || (/^tmdb:[1-9]\d*$/.test(item.id) ? Number(item.id.slice(5)) : undefined);
    const ai = imdb(a), bi = imdb(b), at = tmdb(a), bt = tmdb(b);
    if (ai && bi) return ai === bi;
    if (at && bt) return at === bt;
    return Boolean(a.year && a.year === b.year && titleKey(a) && titleKey(a) === titleKey(b));
}

export function appendAddonSearchItems<T extends SearchIdentity>(existing: T[], incoming: T[]): T[] {
    const items = [...existing];
    for (const item of incoming) if (!items.some(other => sameSearchTitle(item, other))) items.push(item);
    return items;
}

/** Keep the discovery provider's cross-type relevance order authoritative.
 * Add-ons supplement it with new matches, irrespective of response timing.
 * Opt-in add-on metadata can enrich a match without moving or re-keying it. */
export function mergeSearchSources<T extends SearchIdentity>(addons: T[], provider: T[], firstPageSize?: number): T[] {
    const ranked = uniqueSearchItems(provider);
    const primary = ranked.map(item => {
        const match = addons.find(other => sameSearchTitle(item, other));
        if (!match?.preferAddonMetadata) return item;
        const metadata = Object.fromEntries(Object.entries(match).filter(([, value]) => value !== undefined));
        return { ...item, ...metadata, id: item.id, type: item.type,
            imdbId: item.imdbId ?? match.imdbId, tmdbId: item.tmdbId ?? match.tmdbId };
    });
    const supplemental = addons.filter(item => !ranked.some(other => sameSearchTitle(item, other)));
    const boundary = firstPageSize ?? primary.length;
    return [...primary.slice(0, boundary), ...supplemental, ...primary.slice(boundary)];
}
