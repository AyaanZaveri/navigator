"use client";

import { useMetadataIntent } from "@/components/metadata-preload";
import { preloadPlayer } from "@/lib/preload-tools";

import { useEffect, useState } from "react";
import { Play, RotateCw } from "lucide-react";
import { Button } from "@/components/ui/button";
import { usePlaybackActions, type MediaToPlay } from "@/contexts/MediaPlayerContext";
import { fetchPlaybackProgress } from "@/app/actions";
import { Tooltip, TooltipContent, TooltipTrigger } from "@/components/ui/tooltip";
import { formatResumePosition, resumePlaybackTarget, type ResumeEpisode, type ResumeProgress } from "@/lib/media/resume-playback";
import { WATCH_HISTORY_CHANGED } from "@/lib/watch-history";
import { WatchToggleButton } from "@/components/media-page/watch-toggle-button";
import { ShuffleEpisodeButton } from "@/components/media-page/shuffle-episode-button";
import { usePathname, useRouter } from "next/navigation";
import { useAccountAccess } from "@/contexts/account-context";
import { useSettings } from "@/contexts/settings-context";
import { episodeStreamKey, requestEpisodeStreamDrawer } from "@/lib/media/episode-stream-intent";
import { useSeriesOverviewPlayback } from "@/components/series-overview-playback";
import { useTitlePlaybackWarmup } from "@/components/media-page/use-title-playback-warmup";
import { SeerrRequestButton } from "@/components/media-page/seerr-request-button";
import type { MediaItem } from "@/types/stremio";

export function MediaPlayButton({ media, titleIds, requestTmdbId, episodes, previewProgress }: {
    media: MediaToPlay; titleIds?: Pick<MediaItem, "imdbId" | "tmdbId">;
    /** The TMDB ID for a Seerr request when `titleIds` is left out on purpose, as on show pages. */
    requestTmdbId?: number;
    episodes?: ResumeEpisode[]; previewProgress?: ResumeProgress | null;
}) {
    const { authenticated, requestSignIn } = useAccountAccess();
    const { playMedia } = usePlaybackActions();
    const { playbackPreferences: { openStreamsOnEpisodeSelect } } = useSettings();
    const router = useRouter();
    const pathname = usePathname();
    const id = media.seriesId || media.id;
    const sourceId = media.mediaSourceId;
    const { imdbId, tmdbId } = titleIds ?? {};
    const overview = media.type === "series" && !sourceId;
    const seriesPlayback = useSeriesOverviewPlayback();
    const overviewPlayback = overview ? seriesPlayback : null;
    const sharedProgress = !!overviewPlayback;
    const key = `${media.type}:${id}:${sourceId || "overview"}`;
    const [saved, setSaved] = useState<{ key: string; progress: ResumeProgress | null } | null>(null);
    useEffect(() => {
        if (!authenticated || sharedProgress || previewProgress !== undefined) return;
        const type = media.type;
        const identity = type === "movie" || type === "series" ? { type, imdbId, tmdbId } : undefined;
        let cancelled = false;
        let generation = 0;
        const load = () => {
            const request = ++generation;
            void fetchPlaybackProgress(id, sourceId || (type === "movie" ? id : undefined), identity)
                .then(progress => {
                    if (!cancelled && request === generation) setSaved({ key, progress });
                }).catch(() => {
                    if (!cancelled && request === generation) setSaved({ key, progress: null });
                });
        };
        const refresh = (event: Event) => {
            const changedId = (event as CustomEvent<{ id?: string }>).detail?.id;
            if (!changedId || changedId === id || changedId === imdbId || (tmdbId && changedId === `tmdb:${tmdbId}`)) load();
        };
        load();
        window.addEventListener(WATCH_HISTORY_CHANGED, refresh);
        window.addEventListener("focus", refresh);
        return () => {
            cancelled = true;
            window.removeEventListener(WATCH_HISTORY_CHANGED, refresh);
            window.removeEventListener("focus", refresh);
        };
    }, [id, sourceId, imdbId, tmdbId, key, media.type, authenticated, sharedProgress, previewProgress]);

    const checkingProgress = previewProgress !== undefined ? false : overviewPlayback?.pending ?? saved?.key !== key;
    const target = overviewPlayback?.target ?? resumePlaybackTarget(media, previewProgress !== undefined ? previewProgress : checkingProgress ? {
        resumePositionTicks: media.resumePositionTicks, videoId: sourceId,
    } : saved?.progress ?? null, episodes);
    const metadataIntent = useMetadataIntent(target);
    const resume = typeof target.resumePositionTicks === "number" && target.resumePositionTicks > 0;
    const context = overview && target.mediaSourceId
        ? `S${String(target.seasonNumber).padStart(2, "0")}E${String(target.episodeNumber).padStart(2, "0")}`
        : resume ? `from ${formatResumePosition(target.resumePositionTicks!)}` : "";

    // With "Choose a source", Play and Resume open the episode's stream list.
    // The saved position still applies when a stream is picked there.
    const showRoute = /^\/series\/[^/]+/.exec(pathname)?.[0];
    const chooseSource = authenticated && openStreamsOnEpisodeSelect && previewProgress === undefined
        && media.type === "series" && !!showRoute
        && target.seasonNumber !== undefined && target.episodeNumber !== undefined;
    // Prepare the stream that Play would start, unless Play opens the stream list.
    const titleWarmup = useTitlePlaybackWarmup(target, authenticated && previewProgress === undefined && !checkingProgress && !chooseSource);
    const warm = () => {
        if (!authenticated || previewProgress !== undefined) return;
        preloadPlayer(); metadataIntent.start(); titleWarmup.intent();
    };
    const play = (media: MediaToPlay) => playMedia(titleWarmup.take(media) ?? media);
    const chooseEpisodeSource = () => {
        const destination = `${showRoute}/${target.seasonNumber}/${target.episodeNumber}`;
        requestEpisodeStreamDrawer(episodeStreamKey(target.seasonNumber!, target.episodeNumber!));
        if (pathname.replace(/\/$/, "") !== destination) router.push(destination);
    };

    return (
        <div data-media-play-actions="" className="mt-3 flex max-w-full flex-wrap items-center gap-2">
            <Button
                type="button"
                variant="media-primary"
                size="lg" onPointerEnter={warm} onFocus={warm} onPointerLeave={metadataIntent.cancel} onBlur={metadataIntent.cancel}
                className="h-10 min-w-0 gap-2 rounded-full bg-foreground px-5 text-[15px] font-semibold text-background has-[>svg]:px-5 hover:bg-foreground/90 hover:ring-2 hover:ring-offset-2 hover:ring-primary hover:ring-offset-accent hover:shadow-xl hover:shadow-primary/30"
                disabled={authenticated && checkingProgress}
                aria-busy={(authenticated && checkingProgress) || undefined}
                aria-label={!authenticated ? `Sign in to play ${media.name}` : `${resume ? "Resume" : "Play"} ${media.name}${context ? ` ${context}` : ""}`}
                onClick={() => !authenticated ? requestSignIn() : chooseSource ? chooseEpisodeSource() : previewProgress === undefined && play(target)}
            >
                <Play aria-hidden="true" data-icon="inline-start" className="size-4 fill-current" />
                <span>
                    {!authenticated ? "Sign in to play" : resume ? "Resume" : "Play"}
                    {authenticated && context && <> <span className="font-medium tabular-nums text-background/60">{context}</span></>}
                </span>
            </Button>
            {authenticated && resume && (
                <Tooltip delayDuration={600}>
                    <TooltipTrigger asChild>
                        <Button
                            type="button"
                            variant="media-secondary"
                            size="icon-lg"
                            className="shrink-0 rounded-full"
                            aria-label="Play from start"
                            disabled={checkingProgress}
                            onClick={() => { if (previewProgress === undefined) play({ ...target, resumePositionTicks: 0 }); }}
                        >
                            <RotateCw aria-hidden="true" strokeWidth={2.5} className="size-4" />
                        </Button>
                    </TooltipTrigger>
                    <TooltipContent sideOffset={8}>Play from start</TooltipContent>
                </Tooltip>
            )}
            {authenticated && (media.type === "movie" || (media.type === "series" && sourceId)) && (
                <WatchToggleButton key={key} media={media} />
            )}
            {authenticated && overview && <ShuffleEpisodeButton key={id} media={media} episodes={episodes} preview={previewProgress !== undefined} />}
            {/* seerr asks for whole titles, so only the movie and show pages offer it, never an episode page */}
            {authenticated && previewProgress === undefined && (media.type === "movie" || overview) && (
                <SeerrRequestButton type={media.type === "movie" ? "movie" : "series"} id={id} tmdbId={tmdbId ?? requestTmdbId} name={media.name} />
            )}
        </div>
    );
}
