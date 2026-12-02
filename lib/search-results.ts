import type { SearchInitialEvent, SearchMediaFilter, SearchResultPage, SearchResultSet } from "./search-presentation";
import { appendAddonSearchItems, mergeSearchSources, searchItemKey as identity, uniqueSearchItems } from "./search-item-identity";

export interface SearchFeed extends SearchResultPage {
    nextPage: number;
    loading: boolean;
    initialPending: boolean;
    error: string | null;
}

const filters = ["all", "movie", "series", "person"] as const;
const emptyPage = (): SearchResultPage => ({ results: [], totalPages: 0, totalResults: 0 });

/** Each filter retains its ranking and loaded cards. Initial source events
 * update only their feed; pagination owns its request until cancellation. */
export function createSearchResultsStore(initial: SearchResultSet | undefined,
    load: (_filter: SearchMediaFilter, _page: number, _signal: AbortSignal) => Promise<SearchResultPage>,
) {
    type Item = SearchResultPage["results"][number];
    const cards = new Map<string, Item>();
    const canonical = (items: Item[]) => uniqueSearchItems(items).map(item => {
        const key = identity(item), existing = cards.get(key);
        if (existing) return existing;
        cards.set(key, item);
        return item;
    });
    const feed = (page: SearchResultPage): SearchFeed => ({ ...page, results: canonical(page.results), nextPage: initial ? 2 : 1,
        loading: false, initialPending: !initial, error: null });
    let snapshot = { all: feed(initial?.all ?? emptyPage()), movie: feed(initial?.movie ?? emptyPage()),
        series: feed(initial?.series ?? emptyPage()), person: feed(initial?.person ?? emptyPage()) };
    const provider: Record<SearchMediaFilter, SearchResultPage> = {
        all: initial?.all ?? emptyPage(), movie: initial?.movie ?? emptyPage(), series: initial?.series ?? emptyPage(), person: initial?.person ?? emptyPage(),
    };
    let addons: Item[] = [];
    let active: SearchMediaFilter | null = null;
    let request: { filter: SearchMediaFilter; controller: AbortController; previousError: string | null } | null = null;
    const listeners = new Set<() => void>();
    function update(filter: SearchMediaFilter, patch: Partial<SearchFeed>) {
        snapshot = { ...snapshot, [filter]: { ...snapshot[filter], ...patch } };
        listeners.forEach(listener => listener());
    }
    function cancel() {
        const previous = request;
        request = null;
        previous?.controller.abort();
        if (previous) update(previous.filter, { loading: false, ...(snapshot[previous.filter].nextPage === 1 ? { error: previous.previousError } : {}) });
    }
    const filterAddons = (filter: SearchMediaFilter) => filter === "all" ? addons : addons.filter(item => item.type === filter);
    function combine(filter: SearchMediaFilter): SearchResultPage {
        const page = provider[filter];
        const results = mergeSearchSources(filterAddons(filter), page.results);
        return { ...page, results: canonical(results), totalResults: page.totalResults + Math.max(0, results.length - page.results.length),
            totalPages: results.length ? Math.max(1, page.totalPages) : page.totalPages };
    }
    return {
        subscribe(listener: () => void) { listeners.add(listener); return () => { listeners.delete(listener); }; },
        getSnapshot: () => snapshot,
        activate(filter: SearchMediaFilter) { if (filter !== active) cancel(); active = filter; },
        stop() { active = null; cancel(); },
        receiveInitial(event: SearchInitialEvent) {
            if (event.kind === "addon") {
                const merged = appendAddonSearchItems(addons, event.items);
                const added = merged.slice(addons.length);
                if (!added.length) return;
                addons = merged;
                // Prefer the metadata attached to the add-on match. The
                // server has already applied the user's metadata preference.
                added.forEach(item => cards.set(identity(item), item));
                for (const filter of ["all", "movie", "series"] as const) update(filter, combine(filter));
            } else if (event.kind === "provider") {
                provider[event.filter] = event.partial
                    ? { ...event.page, results: uniqueSearchItems([...provider[event.filter].results, ...event.page.results]),
                        totalResults: provider[event.filter].totalResults + event.page.totalResults }
                    : event.page;
                update(event.filter, { ...combine(event.filter), nextPage: event.partial ? 1 : 2, error: null });
            } else {
                update(event.filter, { error: event.message, nextPage: 1 });
            }
        },
        finishInitial(failure?: string) {
            for (const filter of filters) {
                const current = snapshot[filter];
                update(filter, { initialPending: false, error: current.error ?? (current.nextPage === 1 ? failure ?? "Search is unavailable. Try again." : null) });
            }
        },
        async loadMore(filter: SearchMediaFilter, retry = false) {
            const current = snapshot[filter];
            if (active !== filter || request || current.initialPending || (current.error && !retry) ||
                (current.nextPage > Math.min(500, current.totalPages) && !(retry && current.nextPage === 1))) return;
            const owner = { filter, controller: new AbortController(), previousError: current.error };
            request = owner;
            update(filter, { loading: true, error: null });
            try {
                const page = await load(filter, current.nextPage, owner.controller.signal);
                if (request !== owner || owner.controller.signal.aborted) return;
                if (current.nextPage === 1) provider[filter] = page;
                else provider[filter] = { ...page, results: uniqueSearchItems([...provider[filter].results, ...page.results]) };
                request = null;
                update(filter, { ...combine(filter), nextPage: current.nextPage + 1, loading: false });
            } catch (error) {
                if (request !== owner || owner.controller.signal.aborted) return;
                request = null;
                update(filter, { loading: false, error: error instanceof Error ? error.message : "Could not load more titles. Try again." });
            } finally {
                if (request === owner) request = null;
            }
        },
    };
}
