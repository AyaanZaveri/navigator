"use client";

import { useEffect, useId, useRef, useState } from "react";
import { Check, CircleDashed, Clock, Download, X } from "lucide-react";
import { ArtworkImage } from "@/components/artwork-image";
import { ActivityTextShimmer } from "@/components/motion-primitives/activity-text-shimmer";
import { Button } from "@/components/ui/button";
import { Checkbox } from "@/components/ui/checkbox";
import { Drawer, DrawerClose, DrawerContent, DrawerDescription, DrawerTitle } from "@/components/ui/drawer";
import { LabelSwap } from "@/components/motion-primitives/label-swap";
import { StatusGlyph } from "@/components/motion-primitives/status-glyph";
import { seerrOpenSeasons, type SeerrSeason } from "@/lib/seerr";
import floatingSurface from "@/components/arc/floating-surface.module.css";
import accountDrawerStyles from "@/components/account-ui/drawer.module.css";
import drawerStyles from "@/components/player-selection-controls.module.css";
import titleDrawerStyles from "@/components/media-actions.module.css";
import styles from "./seerr-season-drawer.module.css";

const LABELS: Record<SeerrSeason["state"], string> = {
    available: "Available", partial: "Partly available", downloading: "Downloading", processing: "Requested", pending: "Requested",
    declined: "Declined", failed: "Failed", requestable: "",
};

function StateIcon({ state }: { state: SeerrSeason["state"] }) {
    const props = { "aria-hidden": true, className: "size-4", strokeWidth: 2.5 } as const;
    if (state === "available") return <Check {...props} />;
    if (state === "partial") return <CircleDashed {...props} />;
    if (state === "downloading") return <Download {...props} />;
    return <Clock {...props} />;
}

/** The poster, then blurred copies of it that take over toward the foot, like an episode card's
 * still. Static filters on one small image, so a show with many seasons scrolls smoothly. */
function SeasonArt({ poster }: { poster?: string }) {
    const [failed, setFailed] = useState(false);
    if (!poster || failed) return null;
    return <span aria-hidden="true" className={styles.art}>
        <ArtworkImage src={poster} alt="" fallbackText="" onUnavailable={() => setFailed(true)} loading="lazy" />
        {[styles.soft, styles.medium, styles.deep].map(layer =>
            // eslint-disable-next-line @next/next/no-img-element
            <img key={layer} src={poster} alt="" loading="lazy" decoding="async" className={layer} />)}
    </span>;
}

/** Picks the seasons to request, each on its own poster. Opens from the right, or from the foot on a phone. */
export function SeerrSeasonDrawer({ name, seasons, poster, open, sending, error, onOpenChange, onRequest }: {
    name: string;
    seasons: SeerrSeason[];
    /** Stands in for a season without a poster. */
    poster?: string;
    open: boolean;
    sending: boolean;
    error: string | null;
    onOpenChange: (_open: boolean) => void;
    onRequest: (_seasons: number[]) => void;
}) {
    const id = useId();
    const close = useRef<HTMLButtonElement | null>(null);
    const [phone, setPhone] = useState(false);
    const [chosen, setChosen] = useState<number[]>([]);
    const choosable = seerrOpenSeasons(seasons).map(season => season.seasonNumber);
    const all = chosen.length === choosable.length;

    useEffect(() => {
        const query = window.matchMedia("(max-width: 639px)");
        const update = () => setPhone(query.matches);
        update();
        query.addEventListener("change", update);
        return () => query.removeEventListener("change", update);
    }, []);

    // every season that can still be requested starts checked, like seerr's own picker
    const [wasOpen, setWasOpen] = useState(false);
    if (open !== wasOpen) {
        setWasOpen(open);
        if (open) setChosen(choosable);
    }

    return <Drawer modal open={open} swipeDirection={phone ? "down" : "right"} showSwipeHandle={phone}
        onOpenChange={value => { if (!sending) onOpenChange(value); }}>
        <DrawerContent initialFocus={close} overlayClassName={`${titleDrawerStyles.titleOverlay} bg-black/25`}
            className={`${drawerStyles.popup} ${floatingSurface.surface} ${accountDrawerStyles.popup} ${titleDrawerStyles.titleDrawer} ${styles.drawer} rounded-2xl border border-border shadow-xl [--drawer-inset:1rem] after:hidden`}>
            {/* only the title and close: a second control in this corner crowded the x */}
            <div className="shrink-0 px-4 pt-3 pb-1">
                <div className="flex items-start justify-between gap-2">
                    <DrawerTitle className="min-w-0 pt-0.5 text-lg font-semibold">Request {name}</DrawerTitle>
                    {/* pulled out by its own padding, so the x ends on the posters' edge */}
                    <DrawerClose ref={close} render={<Button type="button" variant="ghost" size="icon-sm" className="-me-2" aria-label="Close" />}>
                        <X aria-hidden="true" />
                    </DrawerClose>
                </div>
                {/* a step above the muted color, which loses contrast where bright art shows through */}
                <DrawerDescription className="text-foreground/75">Choose the seasons to add</DrawerDescription>
            </div>
            <ul aria-label="Seasons" className={styles.list}>
                {seasons.map(season => {
                    const locked = !choosable.includes(season.seasonNumber);
                    const inputId = `${id}-${season.seasonNumber}`;
                    const count = season.episodeCount ? `${season.episodeCount} ${season.episodeCount === 1 ? "episode" : "episodes"}` : "No episodes yet";
                    return <li key={season.seasonNumber}>
                        <label htmlFor={locked ? undefined : inputId} data-locked={locked || undefined} className={styles.season}>
                            <SeasonArt key={season.poster ?? poster} poster={season.poster ?? poster} />
                            <span className={styles.shade} aria-hidden="true" />
                            <span className={styles.copy}>
                                <span className={styles.name}>{season.name}</span>
                                <span className={styles.detail}>{LABELS[season.state] || count}{season.progress ? ` ${season.progress.percent}%` : ""}</span>
                            </span>
                            <span className={styles.slot}>
                                {locked ? <StateIcon state={season.state} />
                                    : <Checkbox id={inputId} className={styles.checkbox} disabled={sending} checked={chosen.includes(season.seasonNumber)}
                                        onCheckedChange={value => setChosen(previous => value === true
                                            ? [...previous, season.seasonNumber] : previous.filter(number => number !== season.seasonNumber))} />}
                            </span>
                        </label>
                    </li>;
                })}
            </ul>
            {error && <p role="alert" className="px-4 pt-3 text-sm text-destructive">{error}</p>}
            {/* thumb-sized and full width on a phone, like the other bottom drawers; the standard 36px beside a pointer */}
            <div className="flex shrink-0 items-center justify-end gap-x-4 gap-y-2 p-4 pt-3 max-sm:flex-col max-sm:items-stretch">
                {/* beside the button whose count it changes. a checkbox, since "Clear all" here read as Cancel */}
                {choosable.length > 1 && <label htmlFor={`${id}-all`} className="me-auto flex min-h-9 cursor-pointer items-center gap-3 pe-2 text-sm font-medium select-none">
                    <Checkbox id={`${id}-all`} className={styles.checkbox} disabled={sending} checked={all || (chosen.length > 0 && "indeterminate")}
                        onCheckedChange={() => setChosen(all ? [] : choosable)} />
                    Select all
                </label>}
                <Button type="button" size={phone ? "md" : "sm"} className={`${phone ? "w-full" : "min-w-36"} ${sending ? "disabled:opacity-100" : ""}`} disabled={sending || !chosen.length} aria-busy={sending || undefined}
                    onClick={() => onRequest([...chosen].sort((a, b) => a - b))}>
                    {/* the title page's plus, so the wait turns the same way in both buttons */}
                    <StatusGlyph phase={sending ? "waiting" : "plus"} />
                    {/* full strength while sending: the disabled fade hid the shimmer.
                        always the count: "all" would be wrong once a season is already requested */}
                    <LabelSwap id={sending ? "asking" : "count"}>
                        {sending ? <ActivityTextShimmer>Requesting…</ActivityTextShimmer>
                            : !chosen.length ? "Request seasons"
                                : `Request ${chosen.length} ${chosen.length === 1 ? "season" : "seasons"}`}
                    </LabelSwap>
                </Button>
            </div>
        </DrawerContent>
    </Drawer>;
}
