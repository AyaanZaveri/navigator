"use client";

import { useRouter } from "next/navigation";
import { Button } from "@/components/ui/button";

/** Shown when the Jellyfin server does not answer. Continue Watching above keeps its own state. */
export function JellyfinHomeUnavailable() {
    const router = useRouter();
    return <section className="relative z-10 mb-8 flex flex-wrap items-center gap-3">
        <p role="status" className="text-sm text-muted-foreground">Couldn’t reach your Jellyfin server. Check that it is on.</p>
        <Button type="button" variant="outline" size="sm" onClick={() => router.refresh()}>Try again</Button>
    </section>;
}
