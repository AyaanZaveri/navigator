"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { Button } from "@/components/ui/button";
import type { LibraryLink } from "@/lib/server/library-links";

/** Every library as a row of links: Jellyfin libraries and add-on catalogs. The current one is marked. */
export function LibraryChips({ links, selected }: { links: LibraryLink[]; selected: string }) {
    return <nav aria-label="Libraries" className="-mx-[var(--page-gutter)] overflow-x-auto px-[var(--page-gutter)] [scrollbar-width:none]">
        <ul className="flex w-max gap-2">
            {links.map(link => {
                const current = link.href === selected;
                return <li key={link.href}>
                    <Button asChild size="sm" variant={current ? "default" : "secondary"} className="rounded-full">
                        <Link href={link.href} draggable={false} aria-current={current ? "page" : undefined}>
                            {link.name}
                        </Link>
                    </Button>
                </li>;
            })}
        </ul>
    </nav>;
}

/** A Libraries page with nothing to list, or a server that did not answer. */
export function LibrariesMessage({ title, hint, retry = false }: { title: string; hint: string; retry?: boolean }) {
    const router = useRouter();
    return <div className="relative z-10 flex min-h-[60vh] flex-col items-center justify-center gap-3 px-[var(--page-gutter)] text-center">
        <h1 className="text-xl font-semibold text-foreground">{title}</h1>
        <p className="text-sm text-muted-foreground">{hint}</p>
        {retry && <Button type="button" variant="outline" size="sm" onClick={() => router.refresh()}>Try again</Button>}
    </div>;
}
