"use client";

import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import type { LibraryLink } from "@/lib/server/library-links";

function samePath(a: string, b: string) {
    const normalize = (path: string) => {
        try { return decodeURIComponent(path).replace(/\/+$/, ""); } catch { return path.replace(/\/+$/, ""); }
    };
    return normalize(a) === normalize(b);
}

/** Every library as a row of links: Jellyfin libraries and add-on catalogs.
 * A pressed chip shows as current at once, while its library loads. */
export function LibraryChips({ links }: { links: LibraryLink[] }) {
    const pathname = usePathname();
    // The chip pressed on this page. It no longer applies once the page changes.
    const [pressed, setPressed] = useState<{ from: string; href: string } | null>(null);
    // Forget it when the page changes, so Back to the same page does not bring it back.
    const [seenPath, setSeenPath] = useState(pathname);
    if (seenPath !== pathname) {
        setSeenPath(pathname);
        setPressed(null);
    }
    const selected = pressed?.from === pathname ? pressed.href : links.find(link => samePath(link.href, pathname))?.href;
    return <nav aria-label="Libraries" className="-mx-[var(--page-gutter)] overflow-x-auto px-[var(--page-gutter)] [scrollbar-width:none]">
        <ul className="flex w-max gap-2">
            {links.map(link => {
                const current = link.href === selected;
                return <li key={link.href}>
                    <Button asChild size="sm" variant={current ? "default" : "secondary"} className="rounded-full">
                        <Link href={link.href} draggable={false} aria-current={current ? "page" : undefined}
                            onClick={event => {
                                // A new tab or window keeps this page as it is.
                                if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
                                setPressed({ from: pathname, href: link.href });
                            }}>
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
    return <div className="flex min-h-[60vh] flex-col items-center justify-center gap-3 text-center">
        <h1 className="text-xl font-semibold text-foreground">{title}</h1>
        <p className="text-sm text-muted-foreground">{hint}</p>
        {retry && <Button type="button" variant="outline" size="sm" onClick={() => router.refresh()}>Try again</Button>}
    </div>;
}
