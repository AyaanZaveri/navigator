"use client";

import { X } from "lucide-react";
import { Button } from "@/components/ui/button";
import floatingSurface from "@/components/arc/floating-surface.module.css";

/** The first-launch prompt to connect TMDB. The action sits under the text so
 * a long label never squeezes the message into a narrow column. */
export function TmdbSetupToast({ actionLabel, onAction, onClose }: {
    actionLabel: string;
    onAction: () => void;
    onClose: () => void;
}) {
    return (
        <div role="status" className={`${floatingSurface.surface} relative flex w-[min(356px,calc(100vw-2rem))] flex-col items-start gap-3 rounded-2xl border border-border p-4 text-popover-foreground shadow-lg`}>
            <div className="flex flex-col gap-1">
                <p className="pe-8 text-sm font-medium leading-[1.4] tracking-[var(--tracking-body)]">Add TMDB for more discovery options</p>
                <p className="text-[0.8125rem] leading-normal text-muted-foreground">
                    Browse and search with Cinemeta. Connect TMDB for people search and streaming availability.
                </p>
            </div>
            <Button type="button" size="sm" onClick={onAction}>{actionLabel}</Button>
            <Button type="button" variant="ghost" size="icon-sm" aria-label="Close" onClick={onClose} className="absolute end-2 top-2 text-muted-foreground">
                <X aria-hidden="true" />
            </Button>
        </div>
    );
}
