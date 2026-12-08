"use client";

import { ActionToast } from "@/components/ui/action-toast";

/** The first-launch prompt to connect TMDB. */
export function TmdbSetupToast({ actionLabel, onAction, onClose }: {
    actionLabel: string;
    onAction: () => void;
    onClose: () => void;
}) {
    return <ActionToast title="Add TMDB for more discovery options"
        description="Browse and search with Cinemeta. Connect TMDB for people search and streaming availability."
        primary={{ label: actionLabel, onClick: onAction }} onClose={onClose} />;
}
