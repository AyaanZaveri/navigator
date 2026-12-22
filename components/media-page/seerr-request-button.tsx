"use client";

import { useEffect, useId, useState } from "react";
import { Check, CircleSlash, Clock, Download, Plus } from "lucide-react";
import { toast } from "sonner";
import { getSeerrTitleStatus, requestSeerrTitle } from "@/app/actions/seerr";
import { Button } from "@/components/ui/button";
import { Checkbox } from "@/components/ui/checkbox";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { ActivityTextShimmer } from "@/components/motion-primitives/activity-text-shimmer";
import { SEERR_STATUS_EVENT, seerrStateRequestable, type SeerrSeason, type SeerrState, type SeerrTitleStatus } from "@/lib/seerr";

const LABELS: Record<SeerrState, string> = {
    available: "Available", partial: "Request more", downloading: "Downloading", processing: "Requested", pending: "Requested",
    declined: "Request", failed: "Request", blocked: "Blocked", requestable: "Request",
};
const SEASON_LABELS: Record<SeerrSeason["state"], string> = {
    available: "Available", partial: "Partly available", downloading: "Downloading", processing: "Requested", pending: "Requested", declined: "Declined", failed: "Failed", requestable: "",
};

function StateIcon({ state }: { state: SeerrState }) {
    const props = { "aria-hidden": true, className: "size-4", strokeWidth: 2.5 } as const;
    if (state === "pending" || state === "processing") return <Clock {...props} />;
    if (state === "downloading") return <Download {...props} />;
    if (state === "available") return <Check {...props} />;
    if (state === "blocked") return <CircleSlash {...props} />;
    return <Plus {...props} />;
}

/** Requests a title through the connected Seerr server, and shows how far an earlier request got.
 * Renders nothing without a Seerr connection or when the whole title is already on the server. */
export function SeerrRequestButton({ type, id, tmdbId, name }: { type: "movie" | "series"; id: string; tmdbId?: number; name: string }) {
    const [status, setStatus] = useState<SeerrTitleStatus | null>(null);
    const [picking, setPicking] = useState(false);
    const [chosen, setChosen] = useState<number[]>([]);
    const [sending, setSending] = useState(false);
    const [error, setError] = useState<string | null>(null);
    const titleId = useId();

    useEffect(() => {
        let active = true;
        const load = () => void getSeerrTitleStatus({ type, id, tmdbId })
            .then(next => { if (active) setStatus(next); })
            .catch(() => { if (active) setStatus(null); });
        load();
        // a request approved or finished elsewhere shows when the person comes back to the tab
        window.addEventListener(SEERR_STATUS_EVENT, load);
        window.addEventListener("focus", load);
        return () => { active = false; window.removeEventListener(SEERR_STATUS_EVENT, load); window.removeEventListener("focus", load); };
    }, [type, id, tmdbId]);

    // an expired sign-in or an unreachable server stays quiet on the title page; settings explains it
    if (!status?.connected || status.error !== undefined || status.state === "available") return null;
    const open = status.seasons?.filter(season => season.state === "requestable" || season.state === "declined" || season.state === "failed") ?? [];
    // a show whose missing seasons are all requested reads as requested, not as "request more"
    const seasonStates = new Set(status.seasons?.map(season => season.state));
    const state: SeerrState = type === "series" && status.seasons && !open.length && seerrStateRequestable(status.state)
        ? seasonStates.has("processing") ? "processing" : seasonStates.has("pending") ? "pending" : status.state
        : status.state;
    const requestable = status.canRequest && seerrStateRequestable(state) && (type === "movie" || open.length > 0);

    async function send(seasons?: number[]) {
        if (sending) return;
        setSending(true); setError(null);
        try {
            const result = await requestSeerrTitle({ type, id, tmdbId, seasons });
            if (!result.success) {
                if (picking) setError(result.error); else toast.error(result.error);
                return;
            }
            setStatus(result.status);
            setPicking(false);
            toast.success(`Requested ${name}`);
        } catch {
            const message = "Couldn’t reach Seerr. Try again in a moment.";
            if (picking) setError(message); else toast.error(message);
        } finally { setSending(false); }
    }

    function start() {
        if (type === "movie") { void send(); return; }
        // every season that can still be requested starts checked, like Seerr's own picker
        setChosen(open.map(season => season.seasonNumber));
        setError(null);
        setPicking(true);
    }

    const label = LABELS[state];
    return <>
        <Button type="button" variant="media-secondary" size="lg"
            className="h-10 min-w-0 gap-2 rounded-full px-4 text-[15px] font-semibold has-[>svg]:px-4"
            disabled={!requestable || sending} aria-busy={sending || undefined}
            aria-label={requestable ? `${label} ${name} on Seerr` : `${name}: ${label.toLowerCase()} on Seerr`}
            onClick={start}>
            <StateIcon state={requestable ? "requestable" : state} />
            {sending && type === "movie" ? <ActivityTextShimmer>Requesting…</ActivityTextShimmer> : label}
        </Button>
        {type === "series" && <Dialog open={picking} onOpenChange={value => { if (!sending) setPicking(value); }}>
            <DialogContent className="max-w-sm">
                <DialogHeader>
                    <DialogTitle id={titleId}>Request {name}</DialogTitle>
                    <DialogDescription>Choose the seasons to add to your server</DialogDescription>
                </DialogHeader>
                <ul aria-labelledby={titleId} className="flex max-h-[50vh] flex-col gap-1 overflow-y-auto">
                    {status.seasons?.map(season => {
                        const choosable = open.includes(season);
                        const checked = choosable ? chosen.includes(season.seasonNumber) : season.state !== "requestable";
                        const inputId = `${titleId}-season-${season.seasonNumber}`;
                        return <li key={season.seasonNumber} className="flex min-h-10 items-center gap-3 rounded-[10px] px-2">
                            <Checkbox id={inputId} checked={checked} disabled={!choosable || sending}
                                onCheckedChange={value => setChosen(previous => value === true
                                    ? [...previous, season.seasonNumber] : previous.filter(number => number !== season.seasonNumber))} />
                            <label htmlFor={inputId} className="flex min-w-0 flex-1 items-baseline justify-between gap-3 text-sm">
                                <span className="truncate font-medium">{season.name}</span>
                                <span className="shrink-0 text-[.8125rem] text-muted-foreground tabular-nums">
                                    {SEASON_LABELS[season.state] || (season.episodeCount ? `${season.episodeCount} episodes` : "")}
                                </span>
                            </label>
                        </li>;
                    })}
                </ul>
                {error && <p role="alert" className="text-sm text-destructive">{error}</p>}
                <DialogFooter>
                    <Button type="button" variant="ghost" size="sm" disabled={sending} onClick={() => setPicking(false)}>Cancel</Button>
                    <Button type="button" size="sm" disabled={sending || !chosen.length} aria-busy={sending || undefined}
                        onClick={() => void send(chosen)}>
                        {sending ? <ActivityTextShimmer>Requesting…</ActivityTextShimmer>
                            : chosen.length === open.length && open.length > 1 ? "Request all" : `Request ${chosen.length} season${chosen.length === 1 ? "" : "s"}`}
                    </Button>
                </DialogFooter>
            </DialogContent>
        </Dialog>}
    </>;
}
