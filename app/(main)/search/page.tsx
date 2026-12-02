import { searchDiscovery } from "@/lib/discovery";
import { mergeAddonResults, searchAddonCatalogs } from "@/lib/addon-search";
import { SearchResultsView } from "@/components/search-results-view";
import { SearchSectionLoading } from "@/components/search-section-loading";
import { SearchIcon } from "lucide-react";
import { Suspense } from "react";
import Link from "next/link";
import { Button } from "@/components/ui/button";
import { Empty, EmptyDescription, EmptyHeader, EmptyMedia, EmptyTitle } from "@/components/ui/empty";
import { SearchPageHeading, SearchRetryButton } from "@/components/search-page-controls";
import type { SearchResultPage, SearchResultSet } from "@/lib/search-presentation";
import type { MediaItem } from "@/types/stremio";
import styles from "@/components/search-page.module.css";

function first(value: string | string[] | undefined) {
    return (Array.isArray(value) ? value[0] : value)?.trim() || "";
}

/** Put installed-addon matches first on page one. Later pages stay provider-only. */
function withAddonResults(page: SearchResultPage, addonItems: MediaItem[]): SearchResultPage {
    if (!addonItems.length) return page;
    const results = mergeAddonResults(addonItems, page.results) as SearchResultPage["results"];
    const added = Math.max(0, results.length - page.results.length);
    return { ...page, results, totalResults: page.totalResults + added, totalPages: Math.max(1, page.totalPages) };
}

async function SearchResults({ query }: { query: string }) {
    let peopleAvailable = true;
    let initialResults: SearchResultSet | undefined;
    let failure = "Search is unavailable. Try again.";
    try {
        const [movie, series, all, person, addonItems] = await Promise.all([
            searchDiscovery(query, undefined, "movie", 1),
            searchDiscovery(query, undefined, "series", 1),
            searchDiscovery(query, undefined, undefined, 1),
            searchDiscovery(query, undefined, "person", 1),
            searchAddonCatalogs(query),
        ]);
        peopleAvailable = all.provider === "TMDB";
        initialResults = {
            page: 1, person,
            movie: withAddonResults(movie, addonItems.filter(item => item.type === "movie")),
            series: withAddonResults(series, addonItems.filter(item => item.type === "series")),
            all: withAddonResults(all, addonItems),
        };
    } catch (error) {
        if (error instanceof Error && error.message) failure = error.message;
    }
    if (!initialResults) return <Empty role="alert" className={styles.empty}>
        <EmptyHeader><EmptyTitle>Couldn’t load search results</EmptyTitle><EmptyDescription>{failure}</EmptyDescription></EmptyHeader>
        <div className={styles.emptyActions}><SearchRetryButton /><Button asChild variant="outline"><Link draggable={false} href="/settings/connections">Connection settings</Link></Button></div>
    </Empty>;
    return <SearchResultsView key={query} query={query} initialResults={initialResults} peopleAvailable={peopleAvailable} />;
}

export default async function Search({ searchParams }: {
    searchParams: Promise<{ [key: string]: string | string[] | undefined }>;
}) {
    const params = await searchParams;
    const query = first(params.q);
    return (
        <div className={styles.page}>
            <div className={styles.content}>
                <SearchPageHeading query={query.length > 300 ? "" : query} />
                {query.length > 300 ? <p role="alert">Enter up to 300 characters</p> : query ? (
                    <Suspense key={query} fallback={<SearchSectionLoading />}>
                        <SearchResults query={query} />
                    </Suspense>
                ) : (
                    <Empty className={styles.empty}><EmptyHeader>
                        <EmptyMedia variant="icon"><SearchIcon aria-hidden="true" /></EmptyMedia>
                        <EmptyTitle>Search movies, TV shows, and people</EmptyTitle>
                        <EmptyDescription>Search for a title or person, or browse titles</EmptyDescription>
                    </EmptyHeader><Button asChild variant="secondary"><Link draggable={false} href="/">Browse titles</Link></Button></Empty>
                )}
            </div>
        </div>
    );
}
