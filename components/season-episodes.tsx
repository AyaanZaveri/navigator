"use client";

import { EpisodeGlassArtwork } from "@/components/episode-glass-artwork";

import React, {
  useState,
  useEffect,
  useLayoutEffect,
  useCallback,
  useRef,
  useMemo,
} from "react";
import { acquireSeriesSeason, peekSeriesSeason } from "@/lib/media/series-season";
import { useMetadataIntent, useSeasonMetadataIntent } from "@/components/metadata-preload";
import { safeResumePosition } from "@/lib/media/resume-playback";
import { observeCarouselControls } from "@/lib/media/carousel-controls";
import { captureEpisodeRailAnchor } from "@/lib/media/episode-rail-anchor";
import { Button } from "@/components/ui/button";
import { CarouselAction } from "@/components/carousel-action";
import { LoadingPlaceholder } from "@/components/ui/loading-placeholder";
import { Skeleton } from "@/components/ui/skeleton";
import { Empty, EmptyDescription, EmptyHeader, EmptyTitle } from "@/components/ui/empty";
import { Select } from "@/components/arc/select/select";
import {
  fetchSeasons,
  fetchEpisodes,
  type Season,
  type Episode,
} from "@/app/actions/tv-shows";
import type { PlaybackProgressState } from "@/app/actions/media";
import { IntentLink } from "@/components/intent-link";
import { ChevronLeft, ChevronRight, Film, Play, Star } from "lucide-react";
import { ScrollArea, ScrollBar } from "./ui/scroll-area";
import { buildEpisodePath } from "@/lib/series-route";
import { episodeThumbnailUrl, episodeHeroStillUrl, publicArtworkUrl } from "@/lib/artwork";
import type { StremioVideo } from "@/types/stremio";
import { usePlaybackActions } from "@/contexts/MediaPlayerContext";
import { usePlaybackWarmup } from "@/components/use-playback-warmup";
import type { MediaToPlay } from "@/lib/atoms";
import { useSettings } from "@/contexts/settings-context";
import { requestEpisodeStreamDrawer } from "@/lib/media/episode-stream-intent";
import cardStyles from "./media-card.module.css";
import styles from "./season-episodes.module.css";
import { smoothScrollBy } from "@/lib/smooth-scroll";
import { WatchedIndicator } from "@/components/watched-indicator";

interface SeasonEpisodesProps {
  showId: string;
  routeId?: string;
  backdrop?: string;
  prefetchedVideos?: StremioVideo[];
  initialSeasons?: Season[];
  /** All episodes and seasons are supplied, including a possible empty result. */
  prefetchedComplete?: boolean;
  previewPlayback?: boolean;
  currentSeasonNumber?: number;
  currentEpisodeNumber?: number;
  hasEpisodeRoute?: boolean;
  progress?: PlaybackProgressState | null;
  progressEpisode?: { season: number; episode: number };
}

// Cache episodes per series+season key
const episodesCache = new Map<string, Episode[]>();
const seasonsCache = new Map<string, Season[]>();

function getInitialSeasonState(showId: string, currentSeasonNumber?: number) {
  const cachedSeasons = seasonsCache.get(showId);
  const selectedSeason =
    currentSeasonNumber ??
    (cachedSeasons && cachedSeasons.length > 0 ? cachedSeasons[0].number : null);

  return {
    seasons: cachedSeasons ?? [],
    selectedSeason,
    loading: !cachedSeasons,
  };
}

function getInitialEpisodesState(showId: string, selectedSeason: number | null) {
  if (selectedSeason === null) {
    return [];
  }
  const cacheKey = `${showId}:${selectedSeason}`;
  return episodesCache.get(cacheKey) ?? [];
}

function normalizeVideosToEpisodes(
  showId: string,
  videos?: StremioVideo[]
): Episode[] {
  if (!videos?.length) return [];

  return videos
    .map((video) => {
      const season = video.season ?? 1;
      const episode = video.episode ?? 1;
      return {
        id: video.id || `${showId}:${season}:${episode}`,
        title: video.title || video.name || `Episode ${episode}`,
        season,
        episode,
        overview: video.overview,
        thumbnail: episodeThumbnailUrl(video.thumbnail, showId, season, episode),
        released: video.released,
        runtime: video.runtime,
        resumePositionTicks:
          typeof video.resumePositionTicks === "number"
            ? video.resumePositionTicks
            : undefined,
        progressPercent:
          typeof video.progressPercent === "number"
            ? video.progressPercent
            : undefined,
      };
    })
    .sort((a, b) => {
      if (a.season !== b.season) {
        if (a.season === 0) return 1;
        if (b.season === 0) return -1;
        return a.season - b.season;
      }
      return a.episode - b.episode;
    });
}

function episodesToSeasons(episodes: Episode[]): Season[] {
  const seasonMap = new Map<number, number>();
  for (const episode of episodes) {
    seasonMap.set(episode.season, (seasonMap.get(episode.season) || 0) + 1);
  }

  return Array.from(seasonMap.entries())
    .sort(([a], [b]) => {
      if (a === 0) return 1;
      if (b === 0) return -1;
      return a - b;
    })
    .map(([number, episodeCount]) => ({
      number,
      name: number === 0 ? "Special" : `Season ${number}`,
      episodeCount,
    }));
}

function EpisodeCardPlaceholder() {
  return (
    <div className={styles.episodeBody}>
      <Skeleton className={styles.episodeArtworkSpace + " w-full rounded-none"} />
      <div className={styles.episodeInfo}>
        <Skeleton className="h-3 w-20" />
        <Skeleton className="h-5 w-5/6" />
        <Skeleton className="h-4 w-full" />
        <Skeleton className="h-4 w-5/6" />
        <Skeleton className="h-4 w-3/4" />
        <div className={styles.episodeFooter}><Skeleton className="h-3 w-32 max-w-full" /></div>
      </div>
    </div>
  );
}

export function SeasonEpisodesPlaceholder({ hasEpisodeRoute = false }: { hasEpisodeRoute?: boolean }) {
  return (
    <LoadingPlaceholder className={styles.root} data-episode-overview={!hasEpisodeRoute || undefined}>
      <div className={`${styles.seasonHeader} mb-4 flex items-center justify-between gap-4 px-1`}>
        <Skeleton className="h-9 w-48 max-w-full" />
        <div className={`${styles.carouselControls} flex gap-2`}>
          <Skeleton className="size-8 rounded-full" />
          <Skeleton className="size-8 rounded-full" />
        </div>
      </div>
      <div
        className={`${styles.placeholderTrack} flex gap-3 overflow-hidden px-1 ${hasEpisodeRoute ? "mb-4" : "mb-8"}`}
      >
        {[1, 2, 3, 4, 5].map((item) => (
          <div key={item} className={`${styles.placeholderCard} shrink-0`}>
            <EpisodeCardPlaceholder />
          </div>
        ))}
      </div>
    </LoadingPlaceholder>
  );
}

export const SeasonEpisodes = React.memo(function SeasonEpisodes({
  showId,
  routeId = showId,
  backdrop,
  prefetchedVideos,
  initialSeasons,
  prefetchedComplete = false,
  previewPlayback = false,
  currentSeasonNumber,
  currentEpisodeNumber,
  hasEpisodeRoute = !!currentEpisodeNumber,
  progress,
  progressEpisode,
}: SeasonEpisodesProps) {
  const prefetchedEpisodes = useMemo(
    () => normalizeVideosToEpisodes(showId, prefetchedVideos),
    [showId, prefetchedVideos]
  );
  const hasPrefetchedEpisodes = prefetchedEpisodes.length > 0;
  const prefetchedSeasons = useMemo(
    () => initialSeasons?.length ? [...initialSeasons].sort((a, b) =>
      a.number === b.number ? 0 : a.number === 0 ? 1 : b.number === 0 ? -1 : a.number - b.number
    ) : episodesToSeasons(prefetchedEpisodes),
    [prefetchedEpisodes, initialSeasons]
  );

  const hasPrefetchedSeasons = prefetchedComplete || prefetchedSeasons.length > 0;
  const initialSeasonState = hasPrefetchedSeasons
    ? {
        seasons: prefetchedSeasons,
        selectedSeason:
          currentSeasonNumber ??
          (prefetchedSeasons.length > 0 ? prefetchedSeasons[0].number : null),
        loading: false,
      }
    : getInitialSeasonState(showId, currentSeasonNumber);

  const initialEpisodes = hasPrefetchedEpisodes || prefetchedComplete
    ? initialSeasonState.selectedSeason === null
      ? []
      : prefetchedEpisodes.filter(
          (episode) => episode.season === initialSeasonState.selectedSeason
        )
    : getInitialEpisodesState(showId, initialSeasonState.selectedSeason);

  const [seasons, setSeasons] = useState<Season[]>(initialSeasonState.seasons);
  const [selectedSeason, setSelectedSeason] = useState<number | null>(
    initialSeasonState.selectedSeason
  );
  const seasonIntent = useSeasonMetadataIntent(showId, selectedSeason, previewPlayback || prefetchedComplete);
  const [loading, setLoading] = useState(initialSeasonState.loading);
  const [episodes, setEpisodes] = useState<Episode[]>(initialEpisodes);
  const [episodesLoading, setEpisodesLoading] = useState(!prefetchedComplete && initialSeasonState.selectedSeason !== null && initialEpisodes.length === 0);
  const [episodeError, setEpisodeError] = useState<string | null>(null);
  const [episodeRetry, setEpisodeRetry] = useState(0);
  const resumePosition = safeResumePosition(progress?.resumePositionTicks, progress?.totalDuration, true);
  const episodesBottomSpacingClass = hasEpisodeRoute ? "mb-4" : "mb-8";
  const lastScrolledEpisodeRef = useRef<string | null>(null);
  const pointerSelectionRef = useRef<string | null>(null);
  const episodeAnchorRef = useRef<{ routeId: string; key: string; anchor: NonNullable<ReturnType<typeof captureEpisodeRailAnchor>> } | null>(null);
  const scrollContentRef = useRef<HTMLDivElement>(null);
  const viewportRef = useRef<HTMLDivElement>(null);
  const [carouselPosition, setCarouselPosition] = useState({ overflow: false, start: true, end: true });
  const focusEpisodeIndex = useMemo(() => {
    if (selectedSeason === currentSeasonNumber && currentEpisodeNumber) {
      const activeIndex = episodes.findIndex(
        (episode) => episode.season === currentSeasonNumber && episode.episode === currentEpisodeNumber
      );
      if (activeIndex >= 0) return activeIndex;
    }
    return 0;
  }, [episodes, selectedSeason, currentSeasonNumber, currentEpisodeNumber]);

  useLayoutEffect(() => {
    const track = episodesLoading ? null : scrollContentRef.current;
    const viewport = track?.closest('[data-slot="scroll-area"]')
      ?.querySelector<HTMLDivElement>('[data-slot="scroll-area-viewport"]') ?? null;
    viewportRef.current = viewport;
    if (!viewport) {
      setCarouselPosition(previous => previous.overflow ? { overflow: false, start: true, end: true } : previous);
      return;
    }
    return observeCarouselControls(viewport, next => setCarouselPosition(previous =>
      previous.overflow === next.overflow && previous.start === next.start && previous.end === next.end ? previous : next));
  }, [episodesLoading, episodes, selectedSeason]);

  useEffect(() => {
    if (hasPrefetchedSeasons) {
      setLoading(false);
      setSeasons(prefetchedSeasons);
      const initial =
        currentSeasonNumber ??
        (prefetchedSeasons.length > 0 ? prefetchedSeasons[0].number : null);
      setSelectedSeason(initial);
      return;
    }

    let cancelled = false;

    const loadSeasons = async () => {
      const cacheKey = showId;
      if (seasonsCache.has(cacheKey)) {
        const cached = seasonsCache.get(cacheKey)!;
        if (cancelled) return;
        setLoading(false);
        setSeasons(cached);
        const initial =
          currentSeasonNumber ??
          (cached.length > 0 ? cached[0].number : null);
        setSelectedSeason(initial);
        return;
      }

      setLoading(true);
      try {
        const seasonsData = await fetchSeasons(showId);
        if (cancelled) return;
        seasonsCache.set(cacheKey, seasonsData);
        setSeasons(seasonsData);
        const initial =
          currentSeasonNumber ??
          (seasonsData.length > 0 ? seasonsData[0].number : null);
        setSelectedSeason(initial);
      } catch (error) {
        console.error("Failed to fetch seasons:", error);
      } finally {
        if (!cancelled) {
          setLoading(false);
        }
      }
    };

    loadSeasons();

    return () => {
      cancelled = true;
    };
  }, [showId, currentSeasonNumber, hasPrefetchedSeasons, prefetchedSeasons]);

  useEffect(() => {
    if (currentSeasonNumber === undefined) {
      return;
    }

    setSelectedSeason((previousSeason) =>
      previousSeason === currentSeasonNumber
        ? previousSeason
        : currentSeasonNumber
    );
  }, [currentSeasonNumber]);

  useEffect(() => {
    if (selectedSeason === null) {
      setEpisodes([]);
      setEpisodesLoading(false);
      return;
    }

    const seasonEpisodes = prefetchedEpisodes.filter(episode => episode.season === selectedSeason);
    // Embedded add-on metadata can have titles and dates without TMDB stills.
    // Keep it visible, but resolve the selected season instead of treating it as complete.
    if (prefetchedComplete || (seasonEpisodes.length > 0 && seasonEpisodes.every(episode =>
      episode.thumbnail || (episode.released && Date.parse(episode.released) > Date.now())
    ))) {
      setEpisodes(seasonEpisodes);
      setEpisodesLoading(false);
      return;
    }

    let cancelled = false;
    let request: ReturnType<typeof acquireSeriesSeason> | undefined;
    const cacheKey = `${showId}:${selectedSeason}`;
    const warmed = peekSeriesSeason(showId, selectedSeason);
    if (warmed) {
      setEpisodes(warmed.length ? warmed : seasonEpisodes);
      setEpisodeError(null);
      setEpisodesLoading(false);
      return;
    }
    if (episodesCache.has(cacheKey)) {
      setEpisodes(episodesCache.get(cacheKey)!);
      setEpisodesLoading(false);
      return;
    }

    const loadEpisodes = async () => {
      setEpisodesLoading(true);
      try {
        request = /^tmdb:[1-9]\d*$/.test(showId) ? acquireSeriesSeason(showId, selectedSeason) : undefined;
        const episodesData = request ? await request.promise : await fetchEpisodes(showId, selectedSeason);
        if (cancelled) return;
        setEpisodeError(null);
        if (!/^tmdb:/.test(showId)) {
          episodesCache.set(cacheKey, episodesData);
          if (episodesCache.size > 48) episodesCache.delete(episodesCache.keys().next().value!);
        }
        setEpisodes(episodesData.length ? episodesData : seasonEpisodes);
      } catch (error) {
        if (!cancelled) {
          setEpisodes(seasonEpisodes);
          setEpisodeError(`${showId}:${selectedSeason}`);
          console.error("Failed to fetch episodes:", error);
        }
      } finally {
        if (!cancelled) {
          setEpisodesLoading(false);
        }
      }
    };

    loadEpisodes();

    return () => {
      cancelled = true;
      request?.release();
    };
  }, [showId, selectedSeason, hasPrefetchedEpisodes, prefetchedEpisodes, episodeRetry, prefetchedComplete]);

  useLayoutEffect(() => {
    if (selectedSeason !== currentSeasonNumber) {
      lastScrolledEpisodeRef.current = null;
      return;
    }
    if (
      episodesLoading ||
      currentSeasonNumber === undefined ||
      !currentEpisodeNumber
    ) {
      return;
    }

    const key = `${currentSeasonNumber}:${currentEpisodeNumber}`;
    const identity = `${showId}:${key}`;
    if (lastScrolledEpisodeRef.current === identity) {
      return;
    }

    const element = scrollContentRef.current?.querySelector<HTMLElement>(`[data-episode-key="${key}"]`);
    const viewport = viewportRef.current;
    if (!element || !viewport) return;
    const animateSelection = pointerSelectionRef.current === identity;
    pointerSelectionRef.current = null;
    const offset = element.getBoundingClientRect().left - viewport.getBoundingClientRect().left;
    smoothScrollBy(viewport, { left: offset - (viewport.clientWidth - element.clientWidth) / 2 }, animateSelection);
    lastScrolledEpisodeRef.current = identity;
  }, [episodes, episodesLoading, showId, currentSeasonNumber, currentEpisodeNumber, selectedSeason]);

  useLayoutEffect(() => {
    const selection = episodeAnchorRef.current;
    if (!selection) return;
    if (selection.routeId !== routeId || (hasEpisodeRoute && selection.key !== `${currentSeasonNumber}:${currentEpisodeNumber}`)) {
      selection.anchor.release();
      episodeAnchorRef.current = null;
      return;
    }
    if (!hasEpisodeRoute) return;
    selection.anchor.restoreAfterNavigation();
    return () => {
      selection.anchor.release();
      if (episodeAnchorRef.current === selection) episodeAnchorRef.current = null;
    };
  }, [hasEpisodeRoute, routeId, currentSeasonNumber, currentEpisodeNumber]);

  useEffect(() => () => episodeAnchorRef.current?.anchor.release(), []);

  const { playbackPreferences: { openStreamsOnEpisodeSelect } } = useSettings();
  const handleEpisodeSelection = useCallback((event: React.MouseEvent<HTMLAnchorElement>, key: string) => {
    if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) {
      return;
    }
    // The episode page still opens as usual. Ask it to show the stream list too.
    if (openStreamsOnEpisodeSelect && !previewPlayback) requestEpisodeStreamDrawer(key);
    const identity = `${showId}:${key}`;
    pointerSelectionRef.current = event.detail > 0 && identity !== lastScrolledEpisodeRef.current
      ? identity : null;
    // Both the overview and episode headers can change height as the
    // next route streams. Keep the selected rail at the same screen position.
    if (!hasEpisodeRoute || key !== `${currentSeasonNumber}:${currentEpisodeNumber}`) {
      episodeAnchorRef.current?.anchor.release();
      const rail = event.currentTarget?.closest<HTMLElement>("[data-series-episode-rail]");
      const anchor = rail ? captureEpisodeRailAnchor(rail) : null;
      episodeAnchorRef.current = anchor ? { routeId, key, anchor } : null;
    }
  }, [showId, routeId, hasEpisodeRoute, currentSeasonNumber, currentEpisodeNumber, openStreamsOnEpisodeSelect, previewPlayback]);

  const scrollEpisodes = (direction: -1 | 1, keyboard: boolean) => {
    const card = scrollContentRef.current?.querySelector<HTMLElement>("[data-episode-id]");
    const step = (card?.clientWidth || 288) + 12;
    if (viewportRef.current) smoothScrollBy(viewportRef.current, { left: direction * step }, !keyboard);
  };

  if (loading) {
    return <SeasonEpisodesPlaceholder hasEpisodeRoute={hasEpisodeRoute} />;
  }

  if (seasons.length === 0) {
    return (
      <div className="mt-3 text-muted-foreground">No seasons available</div>
    );
  }

  return (
    <div data-episode-overview={!hasEpisodeRoute || undefined} className={styles.root}>
      <div className={`${styles.seasonHeader} mb-4 flex flex-wrap items-center justify-between gap-4 px-1`}>
        <div className={`${styles.seasonSelect} w-48 min-w-0 max-w-full`}>
          <Select
            label="Season"
            className={styles.seasonTrigger}
            hideLabel
            value={selectedSeason?.toString() ?? ""}
            onOptionIntent={seasonIntent}
            onValueChange={(value) => {
              const season = Number(value);
              const warmed = peekSeriesSeason(showId, season);
              if (warmed?.length) {
                setEpisodes(warmed);
                setEpisodeError(null);
                setEpisodesLoading(false);
              }
              setSelectedSeason(season);
            }}
            placeholder="Select season"
            options={seasons.map((season) => ({
              value: season.number.toString(),
              label: season.name,
            }))}
          />
        </div>
        {!episodesLoading && carouselPosition.overflow && <div className={`${styles.carouselControls} ms-auto flex shrink-0 items-center gap-2`}>
          <CarouselAction
            size="icon-sm"
            aria-label="Scroll left"
            disabled={carouselPosition.start}
            onClick={event => scrollEpisodes(-1, event.detail === 0)}
          >
            <ChevronLeft className="h-4 w-4" />
          </CarouselAction>
          <CarouselAction
            size="icon-sm"
            aria-label="Scroll right"
            disabled={carouselPosition.end}
            onClick={event => scrollEpisodes(1, event.detail === 0)}
          >
            <ChevronRight className="h-4 w-4" />
          </CarouselAction>
        </div>}
      </div>

      {episodesLoading ? (
        <LoadingPlaceholder>
          <ScrollArea className={`${styles.episodeScroll} w-full whitespace-nowrap -ml-3`}>
            <div
              ref={scrollContentRef}
              className={`${styles.episodeTrack} flex w-max gap-3 ${episodesBottomSpacingClass} px-4`}
            >
              {[1, 2, 3, 4, 5].map((i) => (
                <div key={i} className={`${styles.episodeCard} shrink-0`}>
                  <EpisodeCardPlaceholder />
                </div>
              ))}
            </div>
            <ScrollBar orientation="horizontal" className="opacity-0" />
          </ScrollArea>
        </LoadingPlaceholder>
      ) : episodes.length === 0 ? (
        episodeError === `${showId}:${selectedSeason}` ? (
          <SeasonMessage
            alert
            className={episodesBottomSpacingClass}
            title="Couldn’t load this season"
            description="Check your connection, then try again."
          >
            <Button variant="secondary" size="sm" onClick={() => setEpisodeRetry(value => value + 1)}>Try again</Button>
          </SeasonMessage>
        ) : <SeasonMessage
          className={episodesBottomSpacingClass}
          title="No episodes yet"
          description={seasons.length > 1 ? "This season has no episode list. Choose another season." : "This season has no episode list."}
        />
      ) : (
        <ScrollArea className={`${styles.episodeScroll} w-full rounded-md -ml-3`}>
          <div
            ref={scrollContentRef}
            className={`${styles.episodeTrack} flex w-max gap-3 ${episodesBottomSpacingClass} px-4`}
          >
            {episodes.map((episode, index) => {
              const saved = progress && (episode.id === progress.videoId ||
                (episode.season === progressEpisode?.season && episode.episode === progressEpisode.episode));
              return (
                <EpisodeCard
                  key={episode.id}
                  episode={saved ? {
                    ...episode,
                    progressPercent: progress.progressPercent ?? episode.progressPercent,
                    resumePositionTicks: resumePosition,
                  } : episode}
                  showId={showId}
                  routeId={routeId}
                  backdrop={backdrop}
                  onSelect={handleEpisodeSelection}
                  previewPlayback={previewPlayback}
                  glassPriority={Math.abs(index - focusEpisodeIndex)}
                  isActive={
                    selectedSeason === currentSeasonNumber &&
                    episode.season === currentSeasonNumber &&
                    episode.episode === currentEpisodeNumber
                  }
                />
              );
            })}
          </div>
          <ScrollBar orientation="horizontal" className="opacity-0" />
        </ScrollArea>
      )}
    </div>
  );
});

/** Stands in for the episode row at the same height and edges, so the page
 * below doesn't jump when a season fails, retries or loads. */
function SeasonMessage({ title, description, alert = false, className, children }: {
  title: string;
  description: string;
  alert?: boolean;
  className?: string;
  children?: React.ReactNode;
}) {
  return (
    <div className={`${styles.seasonMessage} grid ${className ?? ""}`}>
      {/* a hidden card sets the height, which follows the card's own responsive width */}
      <div aria-hidden="true" className={`${styles.episodeCard} invisible`}><EpisodeCardPlaceholder /></div>
      <Empty role={alert ? "alert" : undefined} className={`${styles.seasonMessagePanel} gap-4 border border-solid border-border/60 bg-background/40 p-6 md:p-6`}>
        <EmptyHeader className="gap-1">
          <EmptyTitle className="text-base">{title}</EmptyTitle>
          <EmptyDescription>{description}</EmptyDescription>
        </EmptyHeader>
        {children}
      </Empty>
    </div>
  );
}

/** A pointer that rests this long on an episode row warms that episode. */
const ROW_WARM_DELAY_MS = 400;

const EpisodeCard = React.memo(function EpisodeCard({
  episode,
  showId,
  routeId,
  backdrop,
  onSelect,
  previewPlayback = false,
  glassPriority = 100,
  isActive = false,
}: {
  episode: Episode;
  showId: string;
  routeId: string;
  backdrop?: string;
  onSelect: (event: React.MouseEvent<HTMLAnchorElement>, key: string) => void;
  glassPriority?: number;
  isActive?: boolean;
  previewPlayback?: boolean;
}) {
  const { playMedia } = usePlaybackActions();
  const playbackWarmup = usePlaybackWarmup();
  const metadataIntent = useMetadataIntent({ id: showId, type: "series", name: episode.title, seriesId: showId,
    seasonNumber: episode.season, episodeNumber: episode.episode, mediaSourceId: episode.id,
    backdropUrl: episodeHeroStillUrl(episode.thumbnail) });
  const episodeMedia = (): MediaToPlay => ({
    id: showId,
    name: episode.title || "Episode " + episode.episode,
    type: "series",
    seriesId: showId,
    mediaSourceId: episode.id,
    episodeTitle: episode.title || "Episode " + episode.episode,
    seasonNumber: episode.season,
    episodeNumber: episode.episode,
    resumePositionTicks: episode.resumePositionTicks,
    backdropUrl: episode.thumbnail,
  });
  // A row warms after a longer rest than its Play button, since people scan lists.
  const warmEpisode = (delay?: number) => { if (!previewPlayback && !isUpcoming) playbackWarmup.intent(episodeMedia(), delay); };
  const leaveEpisode = () => playbackWarmup.leave(episodeMedia());
  const handlePlay = (event: React.MouseEvent) => {
    event.preventDefault();
    event.stopPropagation();
    if (previewPlayback) return;
    const media = episodeMedia();
    void playMedia(playbackWarmup.take(media) ?? media);
  };
  const still = episodeThumbnailUrl(episode.thumbnail, showId, episode.season, episode.episode);
  const fallback = publicArtworkUrl(backdrop);
  const preferred = (source?: string) => source
    ?.replace(/\/t\/p\/w(\d+)\//, (match, width) => Number(width) < 1280 ? "/t/p/w1280/" : match)
    .replace(/\/w(\d+)(\.jpg)$/i, (match, width, extension) =>
      source.startsWith("https://episodes.metahub.space/") && Number(width) < 1280 ? `/w1280${extension}` : match);
  const [failed, setFailed] = useState<string[]>([]);
  const failArtwork = useCallback((source?: string) => {
    if (source) setFailed(previous => previous.includes(source) ? previous : [...previous, source]);
  }, [setFailed]);
  const imageSrc = [...new Set([preferred(still), still, preferred(fallback), fallback])]
    .find((source): source is string => !!source && !failed.includes(source));

  const formatDate = useCallback((dateString: string | undefined) => {
    if (!dateString) return null;
    const date = new Date(dateString);
    if (isNaN(date.getTime())) return null;
    return date.toLocaleDateString("en-US", {
      month: "short",
      day: "numeric",
      year: "numeric",
    });
  }, []);
  const releaseDate = episode.released ? new Date(episode.released) : null;
  const releaseTimestamp = releaseDate?.getTime();
  const hasValidReleaseDate =
    typeof releaseTimestamp === "number" && !Number.isNaN(releaseTimestamp);
  const isUpcoming = hasValidReleaseDate && releaseTimestamp > Date.now();
  const formattedReleaseDate = formatDate(episode.released);
  const runtime = typeof episode.runtime === "number" && episode.runtime > 0 ? `${episode.runtime} min` : typeof episode.runtime === "string" ? episode.runtime.trim() : "";
  const rating = typeof episode.communityRating === "number" && Number.isFinite(episode.communityRating) && episode.communityRating > 0 && episode.communityRating <= 10
    ? episode.communityRating.toFixed(1) : undefined;
  const imdb = episode.ratingSource?.toLowerCase() === "imdb";
  const progress = typeof episode.progressPercent === "number" && Number.isFinite(episode.progressPercent) && episode.progressPercent > 0
    ? Math.min(100, episode.progressPercent) : undefined;
  const episodeKey = `${episode.season}:${episode.episode}`;

  return (
    <div
      className={cardStyles.card + " " + styles.episodeCard + " relative shrink-0 group"}
      data-upcoming={isUpcoming || undefined}
      data-episode-id={episode.id}
      data-episode-key={episodeKey}
    >
      <IntentLink
        href={buildEpisodePath(routeId, episode.season, episode.episode)}
        className="block"
        draggable={false}
        scroll={false}
        onClick={event => onSelect(event, episodeKey)}
        onPointerEnter={event => { if (!previewPlayback && !isUpcoming && event.pointerType === "mouse") { metadataIntent.start(); warmEpisode(ROW_WARM_DELAY_MS); } }}
        onPointerLeave={() => { metadataIntent.cancel(); leaveEpisode(); }}
        onFocus={event => { if (!previewPlayback && !isUpcoming && event.currentTarget.matches(":focus-visible")) { metadataIntent.start(); warmEpisode(ROW_WARM_DELAY_MS); } }}
        onBlur={() => { metadataIntent.cancel(); leaveEpisode(); }}
        aria-current={isActive || undefined}
      >
        <div className={styles.episodeBody}>
          {!isUpcoming && imageSrc && (
            <EpisodeGlassArtwork source={imageSrc} imageSrc={imageSrc} alt="" priority={glassPriority} onUnavailable={failArtwork} />
          )}
          <div className={styles.episodeArtworkSpace}>
            {isUpcoming ? (
              <div className={styles.episodePlaceholder}>
                <span className="px-4 text-center text-sm">This episode is still in the oven. Serving starts {formattedReleaseDate ? `on ${formattedReleaseDate}` : "soon"}.</span>
              </div>
            ) : !imageSrc ? (
              <div className={styles.episodePlaceholder}>
                <Film aria-hidden="true" size={28} />
              </div>
            ) : null}
          </div>
          <div className={styles.episodeInfo}>
            <div className={styles.episodeCopy}>
              <div className={styles.episodeEyebrow}><span className="sr-only">Season {episode.season}, </span>EPISODE {episode.episode}</div>
              <h3 className={styles.episodeTitle} title={episode.title || "Untitled episode"}>{episode.title || "Untitled episode"}</h3>
              {episode.overview && <p className={styles.episodeDescription}>{episode.overview}</p>}
            </div>
            <div className={styles.episodeFooter}>
              <div className={styles.episodeFacts}>
                {progress !== undefined && (
                  <span className={styles.episodeProgress} role="progressbar" aria-label="Playback progress" aria-valuemin={0} aria-valuemax={100} aria-valuenow={progress}>
                    <span style={{ width: `${progress}%` }} />
                  </span>
                )}
                {!!runtime && <span>{runtime}</span>}
                {rating && <span className={styles.episodeRating} aria-label={`${episode.ratingSource ?? "Episode"} rating ${rating} out of 10`}>
                  {imdb ? <span aria-hidden="true" className={styles.imdbIcon} /> : <Star size={12} fill="currentColor" aria-hidden="true" />}
                  {rating}
                </span>}
                {formattedReleaseDate && <span>{formattedReleaseDate}</span>}
              </div>
              <div className={styles.episodeWatched}>
                <WatchedIndicator id={showId} type="series" videoId={episode.id} />
              </div>
            </div>
          </div>
        </div>
      </IntentLink>
      {!isUpcoming && (
        <div className={cardStyles.playOverlay + " " + styles.episodePlayOverlay}>
          <div className={styles.episodePlayArea + " flex items-center justify-center"}>
            <button
              type="button"
              aria-label={"Play " + (episode.title || "Episode " + episode.episode)}
              onClick={handlePlay}
              onPointerEnter={event => { if (!previewPlayback && event.pointerType === "mouse") { metadataIntent.start(); warmEpisode(); } }}
              onPointerLeave={() => { metadataIntent.cancel(); leaveEpisode(); }}
              onFocus={event => { if (!previewPlayback && event.currentTarget.matches(":focus-visible")) { metadataIntent.start(); warmEpisode(); } }}
              onBlur={() => { metadataIntent.cancel(); leaveEpisode(); }}
              className={cardStyles.playButton + " relative rounded-full p-3 backdrop-blur-md"} draggable={false}
            >
              <Play aria-hidden="true" className="h-6 w-6 text-white fill-white" />
            </button>
          </div>
        </div>
      )}
    </div>
  );
});
