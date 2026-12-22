"use client";

import { useEffect, useState } from "react";
import { Check, CircleSlash, Clock, Download, Plus } from "lucide-react";
import { toast } from "sonner";
import { requestSeerrTitle } from "@/app/actions/seerr";
import { Button } from "@/components/ui/button";
import { SeerrSeasonDrawer } from "@/components/media-page/seerr-season-drawer";
import { ActivityTextShimmer } from "@/components/motion-primitives/activity-text-shimmer";
import { SEERR_STATUS_EVENT, seerrDisplayState, seerrOpenSeasons, seerrStateRequestable, seerrTimeLeft, type SeerrState, type SeerrTitleStatus } from "@/lib/seerr";
import { knownSeerrStatus, readSeerrStatus, rememberSeerrStatus } from "@/lib/seerr-client";

const LABELS: Record<SeerrState, string> = {
    available: "Available", partial: "Request more", downloading: "Downloading", processing: "Requested", pending: "Requested",
    declined: "Request", failed: "Request", blocked: "Blocked", requestable: "Request",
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
    const [status, setStatus] = useState<SeerrTitleStatus | null>(() => knownSeerrStatus({ type, id }));
    const [picking, setPicking] = useState(false);
    const [sending, setSending] = useState(false);
    const [error, setError] = useState<string | null>(null);

    useEffect(() => {
        let active = true;
        let retry: ReturnType<typeof setTimeout> | undefined;
        // seerr asks tmdb for every title, and one dropped answer hid the button for the whole visit, so ask twice
        const read = (last: boolean) => void readSeerrStatus({ type, id, tmdbId }).then(next => {
            if (!active) return;
            const failed = !next || (next.connected && next.error !== undefined);
            if (failed && !last) retry = setTimeout(() => read(true), 3000);
            else setStatus(next);
        });
        const load = () => { clearTimeout(retry); read(false); };
        load();
        // a request approved or finished elsewhere shows when the person comes back to the tab
        window.addEventListener(SEERR_STATUS_EVENT, load);
        window.addEventListener("focus", load);
        return () => { active = false; clearTimeout(retry); window.removeEventListener(SEERR_STATUS_EVENT, load); window.removeEventListener("focus", load); };
    }, [type, id, tmdbId]);

    // an expired sign-in or an unreachable server stays quiet on the title page; settings explains it
    if (!status?.connected || status.error !== undefined) return null;
    const open = seerrOpenSeasons(status.seasons);
    const state = seerrDisplayState(type, status.state, status.seasons);
    if (state === "available") return null;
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
            rememberSeerrStatus({ type, id }, result.status);
            setPicking(false);
            toast.success(`Requested ${name}`);
        } catch {
            const message = "Couldn’t reach Seerr. Try again in a moment.";
            if (picking) setError(message); else toast.error(message);
        } finally { setSending(false); }
    }

    function start() {
        if (type === "movie") { void send(); return; }
        setError(null);
        setPicking(true);
    }

    const label = LABELS[state];
    return <>
        {/* "Requested" is news, not an action that is switched off, so it keeps readable text instead of fading */}
        <Button type="button" variant="media-secondary" size="lg"
            className="h-10 min-w-0 gap-2 rounded-full px-4 text-[15px] font-semibold has-[>svg]:px-4 disabled:text-muted-foreground disabled:opacity-100"
            disabled={!requestable || sending} aria-busy={sending || undefined}
            aria-label={requestable ? `${label} ${name} on Seerr` : `${name}: ${label.toLowerCase()} on Seerr`}
            onClick={start}>
            <StateIcon state={requestable ? "requestable" : state} />
            {sending && type === "movie" ? <ActivityTextShimmer>Requesting…</ActivityTextShimmer>
                : label}
        </Button>
        {type === "series" && <SeerrSeasonDrawer name={name} seasons={status.seasons ?? []} poster={status.poster} open={picking}
            sending={sending} error={error} onOpenChange={setPicking} onRequest={seasons => void send(seasons)} />}
    </>;
}
