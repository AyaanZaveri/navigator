import { SearchResultsView } from "@/components/search-results-view";
import { SearchSectionLoading } from "@/components/search-section-loading";
import { SearchIcon } from "lucide-react";
import { Suspense } from "react";
import Link from "next/link";
import { Button } from "@/components/ui/button";
import { Empty, EmptyDescription, EmptyHeader, EmptyMedia, EmptyTitle } from "@/components/ui/empty";
import { SearchPageHeading } from "@/components/search-page-controls";
import styles from "@/components/search-page.module.css";

function first(value: string | string[] | undefined) {
    return (Array.isArray(value) ? value[0] : value)?.trim() || "";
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
                        <SearchResultsView key={query} query={query} />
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
