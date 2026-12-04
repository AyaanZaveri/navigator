"use client";

import { useState, useEffect, useRef, useCallback, useMemo } from "react";
import type { MediaItem, StremioStream } from "@/types/stremio";
import {
  Empty,
  EmptyDescription,
  EmptyHeader,
  EmptyMedia,
  EmptyTitle,
} from "@/components/ui/empty";
import { LoadingPlaceholder } from "@/components/ui/loading-placeholder";
import { ActivityTextShimmer } from "@/components/motion-primitives/activity-text-shimmer";
import { Skeleton } from "@/components/ui/skeleton";
import { ChevronRight, CircleAlert, Layers, Puzzle, Search, SearchX, X } from "lucide-react";
import { streamUnplayableNote } from "@/lib/media/stream-playability-note";
import { usePlaybackActions } from "@/contexts/MediaPlayerContext";
import { fetchPlaybackProgress } from "@/app/actions";
import { Select } from "@/components/arc/select/select";
import styles from "./media-actions.module.css";
import drawerStyles from "./player-selection-controls.module.css";
import floatingSurface from "@/components/arc/floating-surface.module.css";
import accountDrawerStyles from "@/components/account-ui/drawer.module.css";
import { StreamSummary } from "@/components/stream-summary";
import { createPlaybackStreamRequest, type PlaybackStreamSnapshot, type StreamWithAddon } from "@/lib/media/fetch-playback-streams";
import { getAddonStreamErrorMessage } from "@/lib/media/fetch-addon-streams";
import { useStreamQueries } from "@/components/stream-query-provider";
import { usePlaybackWarmup } from "@/components/use-playback-warmup";
import { projectPlaybackDetails } from "@/lib/media/playback-details";
import { resumePlaybackTarget, safeResumePosition, type ResumeProgress } from "@/lib/media/resume-playback";
import { consumeEpisodeStreamDrawer, episodeStreamKey, subscribeEpisodeStreamDrawer } from "@/lib/media/episode-stream-intent";
import { WATCH_HISTORY_CHANGED } from "@/lib/watch-history";
import type { MediaToPlay } from "@/lib/atoms";
import { useAccountAccess } from "@/contexts/account-context";
import { Button } from "@/components/ui/button";
import { Avatar, AvatarFallback, AvatarImage } from "@/components/ui/avatar";
import { InputGroup, InputGroupAddon, InputGroupButton, InputGroupInput, InputGroupText } from "@/components/ui/input-group";
import { desktopBridge } from "@/lib/desktop/bridge";
import { StreamActionsMenu } from "@/components/stream-actions-menu";
import { SignInForStreams } from "@/components/sign-in-for-streams";
import { Drawer, DrawerClose, DrawerContent, DrawerTitle, DrawerTrigger } from "@/components/ui/drawer";
import { Drawer as DrawerPrimitive } from "@base-ui/react/drawer";
import { getStreamFilterTags } from "@/lib/media/stream-release-info";
import { getAvailableStreamFilterGroups, matchesStreamFilters, retainAvailableStreamFilters } from "@/lib/media/stream-filter-options";
import { StreamFilterPopover } from "@/components/stream-filter-popover";

interface MediaActionsProps {
  media?: MediaItem;
  movie?: MediaItem;
  preview?: boolean;
  previewStreams?: PlaybackStreamSnapshot;
  streamSelection?: { currentUrl: string | null; onSelect(_stream: StremioStream): void };
  pickerContainer?: HTMLElement | null;
}


const PREVIEW_COUNT = 3;
const RESULT_BATCH_SIZE = 40;

export function MediaActions({ media, movie, streamSelection, preview = false, previewStreams, pickerContainer }: MediaActionsProps) {
  const { authenticated } = useAccountAccess();
  const activeMedia = media ?? movie;
  const queries = useStreamQueries();
  const activeId = activeMedia?.id;
  const activeType = activeMedia?.type;
  const switchingStream = Boolean(streamSelection);
  const [initialStreams] = useState(() => preview ? previewStreams : switchingStream && authenticated && activeId && activeType
    ? queries?.peek({ id: activeId, type: activeType }) : undefined);
  const drawerSearch = useRef<HTMLInputElement>(null);
  const { setIsPlayerVisible, playMedia } = usePlaybackActions();
  const playbackWarmup = usePlaybackWarmup();
  const [streams, setStreams] = useState<StreamWithAddon[]>(initialStreams?.streams ?? []);
  const [loading, setLoading] = useState(preview && initialStreams?.complete === false);
  const [streamError, setStreamError] = useState<string | null>(null);
  const [streamRetry, setStreamRetry] = useState(0);
  const [hasCheckedStreams, setHasCheckedStreams] = useState(initialStreams?.complete ?? preview);
  const [pendingAddons, setPendingAddons] = useState(preview ? initialStreams?.pending ?? 0 : 0);
  const [totalAddons, setTotalAddons] = useState(initialStreams?.total ?? 0);
  const [streamSearchQuery, setStreamSearchQuery] = useState("");
  const [selectedAddon, setSelectedAddon] = useState("all");
  const [selectedStreamFilters, setStreamFilters] = useState<string[]>([]);
  const [drawerOpen, setDrawerOpen] = useState(false);
  const [drawerMounted, setDrawerMounted] = useState(false);
  // The heading and the footer button both open the same drawer.
  const [drawerHandle] = useState(() => DrawerPrimitive.createHandle());
  const [mobileDrawer, setMobileDrawer] = useState(false);
  const [titleDrawerContainer, setTitleDrawerContainer] = useState<HTMLDivElement | null>(null);
  const [visibleCount, setVisibleCount] = useState(RESULT_BATCH_SIZE);
  const drawerClose = useRef<HTMLButtonElement>(null);
  const afterClose = useRef<(() => void) | null>(null);
  const pickerResults = useRef<HTMLDivElement>(null);
  const nextBatchStart = useRef<number | null>(null);
  const libraryItemId = activeMedia?.seriesId || activeId;
  const targetVideoId = activeMedia?.episodeId || activeMedia?.mediaSourceId || activeId;
  const { imdbId, tmdbId } = activeMedia ?? {};
  const progressKey = `${activeType}:${libraryItemId}:${targetVideoId}:${imdbId}:${tmdbId}`;
  const progressRequest = useRef<{ key: string; promise: Promise<ResumeProgress | null | undefined> } | null>(null);
  const playIntent = useRef(0);

  // Stream discovery and progress lookup run in parallel. A stream may be
  // ready first, so keep the original lookup available to the play action.
  const readProgress = useCallback(() => {
    const identity = activeType === "movie" || activeType === "series"
      ? { type: activeType, imdbId, tmdbId } : undefined;
    const request = {
      key: progressKey,
      promise: libraryItemId
        ? fetchPlaybackProgress(libraryItemId, targetVideoId, identity).catch(() => undefined)
        : Promise.resolve(null),
    };
    progressRequest.current = request;
    return request;
  }, [libraryItemId, targetVideoId, progressKey, activeType, imdbId, tmdbId]);

  useEffect(() => {
    if (preview || !authenticated || !libraryItemId || switchingStream) return;
    const refresh = (event: Event) => {
      const changedId = (event as CustomEvent<{ id?: string }>).detail?.id;
      if (!changedId || changedId === libraryItemId || changedId === imdbId || (tmdbId && changedId === `tmdb:${tmdbId}`)) readProgress();
    };
    readProgress();
    if (typeof window !== "undefined") {
      window.addEventListener(WATCH_HISTORY_CHANGED, refresh);
      window.addEventListener("focus", refresh);
    }
    return () => {
      playIntent.current++;
      progressRequest.current = null;
      if (typeof window !== "undefined") {
        window.removeEventListener(WATCH_HISTORY_CHANGED, refresh);
        window.removeEventListener("focus", refresh);
      }
    };
  }, [libraryItemId, imdbId, tmdbId, authenticated, switchingStream, preview, readProgress]);

  useEffect(() => {
    if (preview || !authenticated || !activeId || !activeType) return;
    let cancelled = false;
    setStreamError(null);

    const lease = queries?.acquire({ id: activeId, type: activeType });
    const request = lease?.request || createPlaybackStreamRequest(activeId, activeType);
    let firstSnapshot = true;
    const unsubscribe = request.subscribe(snapshot => {
      if (cancelled) return;
      if (firstSnapshot) {
        setSelectedAddon("all");
        setStreamFilters([]);
        setStreamSearchQuery("");
        setVisibleCount(RESULT_BATCH_SIZE);
        firstSnapshot = false;
      }
      setLoading(!snapshot.complete);
      setHasCheckedStreams(snapshot.complete);
      if (!switchingStream || snapshot.complete || snapshot.streams.length) setStreams(snapshot.streams);
      setTotalAddons(snapshot.total);
      setPendingAddons(snapshot.pending);
    });
    void request.promise.then(() => {
      if (!cancelled) { setLoading(false); setHasCheckedStreams(true); }
    }).catch(error => {
      if (!cancelled) {
        const message = getAddonStreamErrorMessage(error);
        console.error("Failed to fetch streams:", message);
        setStreamError(message); setLoading(false); setHasCheckedStreams(true);
      }
    });
    return () => { cancelled = true; unsubscribe(); lease?.release(); };
  }, [activeId, activeType, queries, authenticated, streamRetry, switchingStream, preview]);

  useEffect(() => {
    setDrawerOpen(false);
    setDrawerMounted(false);
    afterClose.current = null;
  }, [activeId, activeType]);

  // "Choose a source when opening an episode": the episode card asks for the
  // stream list. The request can arrive before or after this page updates.
  const episodeKey = activeMedia?.type === "series" && activeMedia.seasonNumber !== undefined && activeMedia.episodeNumber !== undefined
    ? episodeStreamKey(activeMedia.seasonNumber, activeMedia.episodeNumber) : undefined;
  // The page can still swap its media id right after it mounts, which resets
  // the drawer above. Keep honoring a request for this episode briefly.
  const requestedOpen = useRef<{ key: string; until: number } | null>(null);
  const showRequestedDrawer = useCallback(() => {
    if (typeof window !== "undefined") setMobileDrawer(window.matchMedia("(max-width: 639px)").matches);
    setStreamSearchQuery("");
    setSelectedAddon("all");
    setStreamFilters([]);
    resetResultWindow();
    setDrawerMounted(true);
    setDrawerOpen(true);
  }, []);
  const openRequestedDrawer = useCallback(() => {
    if (preview || switchingStream || !episodeKey) return;
    if (consumeEpisodeStreamDrawer(episodeKey)) {
      requestedOpen.current = { key: episodeKey, until: Date.now() + 3_000 };
      showRequestedDrawer();
    } else if (requestedOpen.current?.key === episodeKey && requestedOpen.current.until > Date.now()) {
      showRequestedDrawer();
    }
  }, [episodeKey, preview, switchingStream, showRequestedDrawer]);
  useEffect(() => {
    openRequestedDrawer();
    return subscribeEpisodeStreamDrawer(openRequestedDrawer);
  }, [openRequestedDrawer, activeId]);

  useEffect(() => {
    if (switchingStream || typeof window === "undefined") return;
    const query = window.matchMedia("(max-width: 639px)");
    const update = () => setMobileDrawer(query.matches);
    update();
    query.addEventListener("change", update);
    return () => query.removeEventListener("change", update);
  }, [switchingStream]);

  useEffect(() => {
    const start = nextBatchStart.current;
    nextBatchStart.current = null;
    if (start === null || !pickerResults.current) return;
    const rows = Array.from(pickerResults.current.querySelectorAll<HTMLButtonElement>("[data-player-selection-choice]"));
    const next = rows.slice(start).find(row => !row.disabled);
    if (next) {
      next.focus({ preventScroll: true });
      next.scrollIntoView({ block: "nearest", inline: "nearest" });
    }
  }, [visibleCount]);

  // Index tags once per result snapshot. Search and selected quality filters
  // must not shrink the available choices.
  const indexedStreams = useMemo(() => streams.map(stream => ({
    stream, addonId: stream.addonId, tags: getStreamFilterTags(stream),
  })), [streams]);
  const availableFilterGroups = useMemo(() => getAvailableStreamFilterGroups(
    indexedStreams, selectedAddon === "all" ? null : selectedAddon.slice("addon:".length),
  ), [indexedStreams, selectedAddon]);
  const streamFilters = retainAvailableStreamFilters(selectedStreamFilters, availableFilterGroups);

  useEffect(() => {
    if (loading || !hasCheckedStreams) return;
    if (selectedAddon !== "all" && !indexedStreams.some(row => `addon:${row.addonId}` === selectedAddon)) {
      setSelectedAddon("all");
      return;
    }
    setStreamFilters(previous => retainAvailableStreamFilters(previous, availableFilterGroups));
  }, [loading, hasCheckedStreams, indexedStreams, selectedAddon, availableFilterGroups]);

  if (!activeMedia) return null;
  if (!authenticated) return <SignInForStreams />;

  const normalizedSearchQuery = streamSearchQuery.trim().toLowerCase();
  const hasActiveFilters = selectedAddon !== "all" || streamFilters.length > 0;
  const addonOptions = Array.from(new Map(streams.filter(stream => stream.addonId).map(stream => [stream.addonId, stream])),
    ([value, stream]) => ({
      value: `addon:${value}`,
      label: stream.addonName || value,
      icon: <Avatar className="size-4 rounded-[4px]">
        {stream.addonLogo && <AvatarImage src={stream.addonLogo} alt="" referrerPolicy="no-referrer" className="object-contain" />}
        <AvatarFallback className="rounded-[4px] bg-transparent text-muted-foreground"><Puzzle aria-hidden="true" className="size-3.5" /></AvatarFallback>
      </Avatar>,
    }));
  const streamSearchText = (stream: StreamWithAddon) => [
    getSourceLabel(stream), stream.title, stream.name, stream.description, stream.addonName, stream.behaviorHints?.filename,
  ].filter(Boolean).join(" ").toLowerCase();
  const filteredStreams = indexedStreams.filter(({ stream, tags }) => {
    if (selectedAddon !== "all" && selectedAddon !== `addon:${stream.addonId}`) return false;
    if (!normalizedSearchQuery && streamFilters.length === 0) return true;
    const searchableText = streamSearchText(stream);
    const searchIndex = tags.has("2160p") ? `${searchableText} 2160p 4k uhd` : searchableText;

    if (
      normalizedSearchQuery &&
      !searchIndex.includes(normalizedSearchQuery)
    ) {
      return false;
    }

    if (!matchesStreamFilters(tags, streamFilters)) return false;
    return true;
  }).map(({ stream }) => stream);
  // Preserve provider order, but do not fill the short preview with notices
  // when there are playable choices. The drawer still exposes every result.
  const playableStreams = streams.filter(stream => stream.url || stream.externalUrl);
  const featuredStreams = (playableStreams.length ? playableStreams : streams).slice(0, PREVIEW_COUNT);
  const isAddonLoading = loading && totalAddons > 0 && pendingAddons > 0;

  const streamTarget = (stream: StremioStream): MediaToPlay | undefined => {
    const streamUrl = stream.url || stream.externalUrl || undefined;
    if (!activeMedia || !streamUrl) return undefined;
    const isEpisode =
      activeMedia.type === "series" &&
      !!activeMedia.seriesId &&
      !!activeMedia.episodeId;

    const target: MediaToPlay = {
      details: projectPlaybackDetails({ ...activeMedia, id: activeMedia.seriesId || activeMedia.id, name: activeMedia.showName || activeMedia.name }),
      detailsLoaded: true,
      id: isEpisode ? activeMedia.seriesId! : activeMedia.id,
      name: isEpisode
        ? activeMedia.episodeTitle || activeMedia.name
        : activeMedia.name,
      type: activeMedia.type,
      resumePositionTicks: activeMedia.resumePositionTicks,
      streamUrl,
      mediaSourceId: isEpisode ? activeMedia.episodeId : activeMedia.id,
      seriesId: isEpisode ? activeMedia.seriesId : undefined,
      showName: isEpisode
        ? activeMedia.showName || activeMedia.name
        : undefined,
      episodeTitle: isEpisode
        ? activeMedia.episodeTitle || activeMedia.name
        : undefined,
      seasonNumber: isEpisode ? activeMedia.seasonNumber : undefined,
      episodeNumber: isEpisode ? activeMedia.episodeNumber : undefined,
      backdropUrl: activeMedia.background || activeMedia.poster,
      requestHeaders: stream.behaviorHints?.proxyHeaders?.request,
      subtitleFilename: stream.behaviorHints?.filename,
      subtitleVideoSize: stream.behaviorHints?.videoSize,
    };
    return target;
  };

  // The row already names its stream, so a hover can warm those exact bytes.
  // The player's own source picker never warms: playback owns the bandwidth.
  const warmStream = (stream: StremioStream) => {
    const target = streamSelection ? undefined : streamTarget(stream);
    if (target) playbackWarmup.intent({ ...target,
      resumePositionTicks: safeResumePosition(target.resumePositionTicks, activeMedia?.resumeDurationSeconds, activeType === "series") });
  };
  const leaveStream = (stream: StremioStream) => {
    const target = streamTarget(stream);
    if (target) playbackWarmup.leave(target);
  };
  /** Adds the warmed bytes to the final target. Its position comes from the saved progress. */
  const withWarmedBytes = (playback: MediaToPlay): MediaToPlay => {
    const prepared = playbackWarmup.take(playback);
    return prepared?.nativePreload ? { ...playback, nativePreload: prepared.nativePreload } : playback;
  };

  const handlePlay = async (stream: StremioStream) => {
    const target = streamTarget(stream);
    if (!target) return;
    if (streamSelection) {
      streamSelection.onSelect(stream);
      return;
    }

    if (preview) {
      await playMedia(withWarmedBytes(target));
    } else {
      const intent = ++playIntent.current;
      let request = progressRequest.current?.key === progressKey ? progressRequest.current : readProgress();
      let progress = await request.promise;
      // If a history refresh replaced the request while we were waiting, use
      // its result instead. Never launch an older selection or departed route.
      while (intent === playIntent.current && progressRequest.current?.key === progressKey && progressRequest.current !== request) {
        request = progressRequest.current;
        progress = await request.promise;
      }
      if (intent !== playIntent.current || progressRequest.current?.key !== progressKey) return;
      // A rejected action can fall back to exact metadata already on the
      // selected item. A successful empty/mismatched result clears the offset.
      const playback = progress === undefined
        ? { ...target, resumePositionTicks: safeResumePosition(activeMedia.resumePositionTicks, activeMedia.resumeDurationSeconds, activeType === "series") }
        : resumePlaybackTarget(target, progress);
      await playMedia(withWarmedBytes(playback));
    }
    setIsPlayerVisible(true);
  };

  function getSourceLabel(stream: StremioStream) {
    if (stream.name) return stream.name;
    if (stream.url || stream.externalUrl) {
      try {
        return new URL(stream.url || stream.externalUrl || "").hostname;
      } catch {
        return "Stream";
      }
    }
    return "Unknown source";
  }

  const showStreamLoader = loading || !hasCheckedStreams;
  const streamStatus = (count: number, picker: boolean) => isAddonLoading ? (
    <ActivityTextShimmer style={{ font: "inherit" }}>{pendingAddons} add-on{pendingAddons === 1 ? "" : "s"} loading</ActivityTextShimmer>
  ) : showStreamLoader ? (
    <ActivityTextShimmer style={{ font: "inherit" }}>Finding streams…</ActivityTextShimmer>
  ) : hasCheckedStreams || streams.length > 0 ? (
    <span>{count} stream{count === 1 ? "" : "s"}{picker ? "" : " found"}</span>
  ) : null;

  const resetResultWindow = () => {
    nextBatchStart.current = null;
    setVisibleCount(RESULT_BATCH_SIZE);
    if (pickerResults.current) pickerResults.current.scrollTop = 0;
  };
  const updateSearch = (value: string) => {
    setStreamSearchQuery(value);
    resetResultWindow();
  };
  const renderToolbar = () => (
    <div className={styles.pickerToolbar}>
        <InputGroup className="backdrop-blur-none [--text-input-fill:var(--stream-card-surface)]">
          <InputGroupInput ref={drawerSearch} type="search" aria-label="Search streams" placeholder="Search streams"
            autoComplete="off" value={streamSearchQuery} onChange={event => updateSearch(event.target.value)}
            className="[&::-webkit-search-cancel-button]:appearance-none" />
          <InputGroupAddon align="inline-start"><Search aria-hidden="true" /></InputGroupAddon>
          <InputGroupAddon align="inline-end" className="shrink-0">
            <span className="flex items-center gap-1.5">
              {streamSearchQuery && (
                <InputGroupButton size="icon-xs" aria-label="Clear search" onClick={() => {
                  updateSearch("");
                  drawerSearch.current?.focus();
                }}>
                  <X aria-hidden="true" />
                </InputGroupButton>
              )}
              <InputGroupText role="status" className="whitespace-nowrap text-xs">{streamStatus(filteredStreams.length, true)}</InputGroupText>
            </span>
          </InputGroupAddon>
        </InputGroup>
          <div className={styles.pickerSelects}>
            <Select label="Add-on" hideLabel value={selectedAddon} className={styles.pickerControl}
              options={[{ value: "all", label: "All add-ons", icon: <Layers aria-hidden="true" strokeWidth={1.75} className="text-muted-foreground" /> }, ...addonOptions]}
              portalContainer={switchingStream ? pickerContainer : titleDrawerContainer}
              onValueChange={value => {
                setSelectedAddon(value);
                const groups = getAvailableStreamFilterGroups(indexedStreams, value === "all" ? null : value.slice("addon:".length));
                setStreamFilters(previous => retainAvailableStreamFilters(previous, groups));
                resetResultWindow();
              }} />
            <StreamFilterPopover value={streamFilters} groups={availableFilterGroups} loading={showStreamLoader} triggerClassName={styles.pickerControl}
              container={switchingStream ? pickerContainer : titleDrawerContainer}
              onChange={value => { setStreamFilters(value); resetResultWindow(); }} />
          </div>
    </div>
  );

  const renderResults = (results: StreamWithAddon[], picker: boolean) => (
    <>
      {results.length > 0 && (
        <div className={styles.results}>
          <div className={styles.streamList}>
            {results.map((stream, index) => {
              const streamUrl = stream.url || stream.externalUrl;
              const filePath = stream.url?.split(/[?#]/, 1)[0];
              const downloadUrl = filePath && /^https?:\/\//i.test(filePath)
                && !/\.(m3u8|mpd)$/i.test(filePath) && !desktopBridge() ? stream.url : undefined;
              const current = Boolean(streamUrl && streamUrl === streamSelection?.currentUrl);
              const unplayableNote = streamUnplayableNote(stream);
              const row = (
                <button
                  type="button"
                  className={styles.streamRow}
                  disabled={!streamUrl}
                  aria-current={current || undefined}
                  data-player-selection-choice={picker ? "" : undefined}
                  aria-label={`Play ${getSourceLabel(stream)}${stream.title ? `: ${stream.title}` : ""}`}
                  onPointerEnter={event => { if (event.pointerType === "mouse") warmStream(stream); }}
                  onPointerLeave={() => leaveStream(stream)}
                  onFocus={event => { if (event.currentTarget.matches(":focus-visible")) warmStream(stream); }}
                  onBlur={() => leaveStream(stream)}
                  onClick={() => {
                    if (picker && !switchingStream) {
                      if (afterClose.current) return;
                      afterClose.current = () => { void handlePlay(stream); };
                      setDrawerOpen(false);
                    } else {
                      void handlePlay(stream);
                    }
                  }} draggable={false}
                >
                  <StreamSummary stream={stream} fallbackLabel={getSourceLabel(stream)} />
                  {unplayableNote && (
                    <span className={styles.streamNote}>
                      <CircleAlert aria-hidden="true" className={styles.streamNoteIcon} />
                      {unplayableNote}
                    </span>
                  )}
                </button>
              );
              return (
                <div key={`${stream.addonId}:${streamUrl ?? stream.title ?? stream.name}:${index}`} className={styles.streamEntry}>
                  {streamSelection ? row : (
                    <StreamActionsMenu label={getSourceLabel(stream)} url={streamUrl} downloadUrl={downloadUrl} filename={stream.behaviorHints?.filename}
                      portalContainer={picker ? titleDrawerContainer : undefined}>
                      {row}
                    </StreamActionsMenu>
                  )}
                </div>
              );
            })}
          </div>
        </div>
      )}

      {loading && streams.length === 0 && (
        <LoadingPlaceholder className={styles.results}>
          <div className={styles.streamList}>
            {Array.from({ length: picker ? 6 : PREVIEW_COUNT }, (_, item) => (
              <div key={item} className={styles.streamSkeleton}>
                <div className={`${styles.streamName} ${styles.streamSkeletonLine}`}>
                  <Skeleton className="h-3.5 w-12" />
                </div>
                <div className={`${styles.streamTitle} ${styles.streamSkeletonLine}`}>
                  <Skeleton className="h-3 w-2/5 max-w-32" />
                </div>
                <div className={`${styles.streamTitle} ${styles.streamSkeletonLine}`}>
                  <Skeleton className="h-3 w-3/5 max-w-48" />
                </div>
                <div className={styles.streamBadges}>
                  {[8, 10, 6].map(width => <Skeleton key={width} className="h-[1.625rem] rounded-full" style={{ width: `${width / 4}rem` }} />)}
                </div>
              </div>
            ))}
          </div>
        </LoadingPlaceholder>
      )}

      {results.length === 0 &&
        ((!loading && hasCheckedStreams) || streams.length > 0) && (
          <Empty className={styles.emptyState}>
            <EmptyHeader>
              <EmptyMedia variant="icon">
                <SearchX className="size-5" />
              </EmptyMedia>
              <EmptyTitle>
                {loading
                  ? "No matching streams yet"
                  : picker && (normalizedSearchQuery || hasActiveFilters)
                  ? hasActiveFilters ? "Your filters were a little too powerful" : "Nothing on our radar"
                  : streamError ? "Could not load streams"
                  : totalAddons === 0 ? "No stream add-ons connected"
                  : "No streams found"}
              </EmptyTitle>
              <EmptyDescription>
                {loading
                  ? "More add-ons are loading. Try a different search or filter."
                  : picker && (normalizedSearchQuery || hasActiveFilters)
                  ? hasActiveFilters ? "Try a different search or filter" : "Try a different search term"
                  : streamError ? streamError
                  : totalAddons === 0 ? "Install a stream add-on on the Add-ons page"
                  : "Your add-ons returned no streams. Try another title or check your add-ons."}
              </EmptyDescription>
            </EmptyHeader>
            {!loading && (!picker || (!normalizedSearchQuery && !hasActiveFilters)) && (streamError || totalAddons > 0) && (
              <Button variant="secondary" size="sm" onClick={() => {
                queries?.invalidate({ id: activeId!, type: activeType! });
                setStreamRetry(value => value + 1);
              }}>Try again</Button>
            )}
          </Empty>
        )}
    </>
  );

  const renderPicker = () => (
    <div className={`${styles.root} ${styles.picker}`} data-stream-picker="">
      {renderToolbar()}
      <div ref={pickerResults} className={styles.pickerResults}>
        {renderResults(filteredStreams.slice(0, switchingStream ? undefined : visibleCount), true)}
        {!switchingStream && filteredStreams.length > visibleCount && (
          <Button type="button" variant="outline" className="w-full"
            onClick={() => {
              nextBatchStart.current = visibleCount;
              setVisibleCount(count => count + RESULT_BATCH_SIZE);
            }}>
            Show {Math.min(RESULT_BATCH_SIZE, filteredStreams.length - visibleCount)} more
          </Button>
        )}
      </div>
    </div>
  );

  if (switchingStream) return renderPicker();

  const hasStreamDrawer = streams.length > featuredStreams.length || drawerMounted;

  return (
    <div className={styles.root} data-stream-preview="">
      <div className={styles.previewHeader}>
        <h2 className="text-lg font-semibold">
          {hasStreamDrawer ? (
            <DrawerTrigger handle={drawerHandle} className={styles.previewHeading}>
              Streams <ChevronRight aria-hidden="true" strokeWidth={2.5} className={styles.previewHeadingChevron} />
            </DrawerTrigger>
          ) : "Streams"}
        </h2>
        <span className={styles.loading} role="status">{streamStatus(streams.length, false)}</span>
      </div>
      {renderResults(featuredStreams, false)}
      {hasStreamDrawer && (
        <Drawer handle={drawerHandle} modal swipeDirection={mobileDrawer ? "down" : "right"} showSwipeHandle={mobileDrawer} open={drawerOpen} onOpenChange={open => {
          if (open) {
            if (typeof window !== "undefined") setMobileDrawer(window.matchMedia("(max-width: 639px)").matches);
            setStreamSearchQuery("");
            setSelectedAddon("all");
            setStreamFilters([]);
            resetResultWindow();
            setDrawerMounted(true);
          }
          setDrawerOpen(open);
        }} onOpenChangeComplete={open => {
          if (open) return;
          setDrawerMounted(false);
          const play = afterClose.current;
          afterClose.current = null;
          play?.();
        }}>
          <DrawerTrigger render={<Button type="button" variant="outline" size="sm" className={`gap-1 self-start ${styles.viewAll}`} />}>
            View all {streams.length} streams
            {/* Lucide's ChevronRight at rest, so it matches the app's other chevrons. On hover it slides onto Lucide's ArrowRight shaft (x 5 to 19); its arms stay 6 units, not ArrowRight's 7. */}
            <svg aria-hidden="true" className={styles.viewAllArrow} width="16" height="16" viewBox="0 0 24 24" fill="none"
              stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
              <path className={styles.viewAllArrowShaft} d="M5 12H19" />
              <path className={styles.viewAllArrowHead} d="M9 18L15 12L9 6" />
            </svg>
          </DrawerTrigger>
          {drawerMounted && (
            <DrawerContent ref={setTitleDrawerContainer}
              overlayClassName={`${styles.titleOverlay} bg-black/25`}
              className={`${drawerStyles.popup} ${floatingSurface.surface} ${accountDrawerStyles.popup} ${styles.titleDrawer} rounded-2xl border border-border shadow-xl [--drawer-inset:1rem] after:hidden`}
              initialFocus={drawerClose}>
              <div className="flex shrink-0 items-center justify-between gap-2 px-4 pt-3 pb-2">
                <DrawerTitle className="text-lg font-semibold">Streams</DrawerTitle>
                <DrawerClose ref={drawerClose} render={<Button type="button" variant="ghost" size="icon-sm" aria-label="Close" />}>
                  <X aria-hidden="true" />
                </DrawerClose>
              </div>
              <div className="flex min-h-0 flex-1 flex-col px-4 pt-1">
                {renderPicker()}
              </div>
            </DrawerContent>
          )}
        </Drawer>
      )}
    </div>
  );
}
