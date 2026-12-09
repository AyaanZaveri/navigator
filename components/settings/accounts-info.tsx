"use client";

import { Info } from "lucide-react";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/arc/popover/popover";
import { Button } from "@/components/ui/button";

/** Explains how the services combine and what a profile holds, so the account cards need no extra text. */
export function AccountsInfo() {
    return <Popover>
        <PopoverTrigger asChild>
            <Button type="button" variant="ghost" size="icon-sm" className="text-muted-foreground" aria-label="How accounts work">
                <Info aria-hidden="true" />
            </Button>
        </PopoverTrigger>
        <PopoverContent aria-label="How accounts work" className="flex flex-col gap-2 text-[0.8125rem] leading-[1.5] text-muted-foreground">
            <p className="m-0 text-pretty">
                Navigator combines Stremio, Nuvio and Jellyfin. Continue Watching and watched history come from each one, and your progress saves to each one.
            </p>
            <p className="m-0 text-pretty">
                Each Stremio and Nuvio profile has its own library, progress and add-ons. Add or edit profiles in that service.
            </p>
        </PopoverContent>
    </Popover>;
}
