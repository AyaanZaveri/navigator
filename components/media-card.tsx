"use client";

import { useMetadataIntent } from "@/components/metadata-preload";
import { projectPlaybackDetails } from "@/lib/media/playback-details";

import { ArtworkImage, ArtworkPlaceholder } from "@/components/artwork-image";
import { HeroWordmark, isWordmarkMeasured } from "@/components/hero-wordmark";

import { preloadPlayer } from "@/lib/preload-tools";

import React, { useCallback, useEffect, useRef, useState } from "react";
import { useHomePaletteScene } from "@/components/home-palette-provider";
import { mediaArtwork, backdropVariantUrl, publicArtworkUrl } from "@/lib/artwork";
import { IntentLink } from "@/components/intent-link";
import type { MediaItem } from "@/types/stremio";
import { Play } from "lucide-react";
import { usePlaybackActions } from "@/contexts/MediaPlayerContext";
import { buildEpisodePath, parseSeriesRouteId } from "@/lib/series-route";
import styles from "./media-card.module.css";
import { WatchedIndicator } from "@/components/watched-indicator";
import { formatTimeLeft } from "@/lib/format-runtime";
import { cachedCardArtwork, cardArtworkKey, isCardArtworkPrepared, loadCardArtwork, prepareCardArtwork, type CardArtwork } from "@/lib/card-artwork";
import { MediaCardMenu, type CardPlayback } from "@/components/media-card-menu";
import { useContinueWatchingWarmup } from "@/components/continue-watching-warmup";
import { usePlaybackWarmup } from "@/components/use-playback-warmup";
import type { MediaToPlay } from "@/lib/atoms";


const RESUME_IMAGE_SIZES = "(min-width: 1024px) 360px, (min-width: 720px) min(360px, calc((100vw - 48px) / 2.4)), min(264px, max(216px, 64vw))";

type ResumeArtworkPlane = { owner: string; uri: string; srcSet?: string; preferred: boolean; reveal: boolean };

// Titles the TMDB card lookup can resolve: IMDb ids and TMDB ids.
const CARD_ARTWORK_ID = /^(tt\d+|tmdb:[1-9]\d*)$/;

// A card waits this long for its textless poster before it shows the
// ordinary poster instead, so a slow lookup never leaves it empty.
const CARD_ARTWORK_WAIT_MS = 6000;

// Blur planes already painted this session, so a card that mounts again
// shows its blur with its poster instead of a frame later.
const paintedBlurs = new Set<string>();
// Card images already decoded this session, for the same reason.
const decodedImages = new Set<string>();

// The native composed poster sizes a logo by its visible ink: 21% of the card
// width for a 4:1 mark, taller for compact marks, within an 80% x 34% slot.
const posterLogoHeight = (aspect: number) =>
  `min(${(21 * Math.pow(aspect / 4, -.4)).toFixed(2)}cqi, 34cqi, ${(80 / aspect).toFixed(2)}cqi)`;

function resumeImageSet(source: string) {
  return source.startsWith("https://image.tmdb.org/t/p/")
    ? ([300, 780, 1280] as const).map(width => `${backdropVariantUrl(source, width)} ${width}w`).join(", ")
    : undefined;
}

export function MediaCard({
  item,
  continueWatching = false,
  fullWidth = false,
  landscape = false,
  cardBackdrop,
  subtitleContent,
  titleLines = 1,
  wordmark = false,
  revealArtwork = true,
  onRemovalIntent,
}: {
  item: MediaItem;
  continueWatching?: boolean;
  fullWidth?: boolean;
  landscape?: boolean;
  cardBackdrop?: string;
  subtitleContent?: React.ReactNode;
  titleLines?: 1 | 2;
  /** Lays the title logo over a landscape backdrop, as library grids do. */
  wordmark?: boolean;
  revealArtwork?: boolean;
  onRemovalIntent?: (_animate: boolean) => (() => void) | undefined;
}) {
  const { playMedia, setIsPlayerVisible } = usePlaybackActions();
  const originalTitleId = item.seriesId || (item.type === "series" ? parseSeriesRouteId(item.id).seriesId : item.id);
  const [historyIdentity, setHistoryIdentity] = useState<{ source: string; id: string } | null>(null);
  const historyId = historyIdentity?.source === originalTitleId ? historyIdentity.id : originalTitleId;
  const resolveHistoryId = useCallback((id: string) => setHistoryIdentity({ source: originalTitleId, id }), [originalTitleId]);
  const rawVideoId = item.mediaSourceId || item.episodeId;
  const historyVideoId = rawVideoId && (rawVideoId === originalTitleId || rawVideoId.startsWith(`${originalTitleId}:`))
    ? historyId + rawVideoId.slice(originalTitleId.length) : rawVideoId;
  const homeScene = useHomePaletteScene();
  const paletteOwner = useRef(Symbol("home-card"));
  useEffect(() => {
    const owner = paletteOwner.current;
    return () => homeScene?.release(owner);
  }, [homeScene, item.id, item.type, item.seriesId, continueWatching]);

  let linkHref = "";
  if (
    continueWatching &&
    item.type === "series" &&
    typeof item.seasonNumber === "number" &&
    typeof item.episodeNumber === "number"
  ) {
    linkHref = buildEpisodePath(item.id, item.seasonNumber, item.episodeNumber);
  } else if (item.type === "movie") {
    linkHref = `/movie/${item.id}`;
  } else if (item.type === "series") {
    linkHref = `/series/${item.id}`;
  } else {
    linkHref = `/movie/${item.id}`;
  }

  const artwork = mediaArtwork(item);
  const metadataIntent = useMetadataIntent({ ...item, details: item, backdropUrl: artwork.background });
  const warmup = useContinueWatchingWarmup();
  const playbackWarmup = usePlaybackWarmup();
  const cancelWarmup = useRef<(() => void) | null>(null);
  // Resume cards warm the whole card: the stream and its bytes at the resume
  // position. Other cards warm only from their Play button.
  const warmOnIntent = () => {
    metadataIntent.start();
    if (!continueWatching) return;
    cancelWarmup.current?.();
    cancelWarmup.current = warmup?.intent(item) ?? null;
    playbackWarmup.intent(cardMedia());
  };
  const leaveWarmup = () => { cancelWarmup.current?.(); playbackWarmup.leave(cardMedia()); };
  useEffect(() => () => { cancelWarmup.current?.(); }, [item.id, item.mediaSourceId]);
  // Search already supplies an exact TMDB poster. Reusing it avoids another
  // metadata request per card and preserves posters in the title's own language.
  const suppliedPoster = item.poster?.startsWith("https://image.tmdb.org/t/p/") ? item.poster : undefined;
  const [failedImages, setFailedImages] = useState<string[]>([]);
  // As on iOS, poster cards draw a textless poster with the title logo and
  // first genre at the foot. The card shows only its final art: it stays
  // on its surface until the lookup answers and the poster has decoded
  // with its logo measured, then shows poster, logo and genre together.
  // The ordinary poster shows only for a title with no textless poster.
  const cardKind = item.type === "movie" || item.type === "series" ? item.type : undefined;
  const cardTitle = !continueWatching && !landscape && cardKind && CARD_ARTWORK_ID.test(item.id)
    ? { id: item.id, type: cardKind } : undefined;
  const cardKey = cardTitle ? cardArtworkKey(cardTitle) : undefined;
  const [composed, setComposed] = useState<{ key: string; artwork: CardArtwork | null } | null>(() => {
    const cached = cardTitle ? cachedCardArtwork(cardTitle) : undefined;
    if (!cardKey || cached === undefined) return null;
    return cached === null || isCardArtworkPrepared(cached) ? { key: cardKey, artwork: cached } : null;
  });
  const composedSettled = !!composed && composed.key === cardKey;
  const composedArtwork = composedSettled ? composed.artwork ?? undefined : undefined;
  const composedPending = !!cardKey && !composedSettled;
  useEffect(() => {
    if (!cardKey || composed?.key === cardKey) return;
    const [type, ...rest] = cardKey.split(":");
    let live = true;
    const settle = (found: CardArtwork | null) => { if (live) setComposed({ key: cardKey, artwork: found }); };
    const timer = setTimeout(() => settle(null), CARD_ARTWORK_WAIT_MS);
    void loadCardArtwork({ id: rest.join(":"), type: type as "movie" | "series" }).then(found => {
      if (!found) return settle(null);
      void prepareCardArtwork(found, artwork.logo).then(ok => settle(ok ? found : null));
    });
    return () => { live = false; clearTimeout(timer); };
  }, [cardKey, composed?.key, artwork.logo]);
  const backdrop = backdropVariantUrl(artwork.background, 780);
  const wide = continueWatching || landscape;
  const textlessBackdrop = continueWatching && cardBackdrop ? backdropVariantUrl(publicArtworkUrl(cardBackdrop), 780) : undefined;
  // Posters typically include embedded title text. Do not layer a separate
  // logo over them when a landscape backdrop is unavailable.
  const candidates = continueWatching ? [textlessBackdrop, backdrop]
    : landscape ? [publicArtworkUrl(cardBackdrop), backdrop, artwork.poster] : [suppliedPoster, artwork.poster];
  const composedPoster = composedArtwork && !failedImages.includes(composedArtwork.poster) ? composedArtwork.poster : undefined;
  const candidate = composedPending ? undefined
    : composedPoster ?? candidates.find((source): source is string => !!source && !failedImages.includes(source));
  const [presentedResumeArtwork, setPresentedResumeArtwork] = useState<ResumeArtworkPlane | undefined>(undefined);
  // Sources whose sharp image has decoded. The blur planes mount only then.
  const [decodedResumeArtwork, setDecodedResumeArtwork] = useState<string[]>([]);
  const [paintedResumeBlur, setPaintedResumeBlur] = useState<string[]>([]);
  const blurPainted = (id: string) => paintedResumeBlur.includes(id) || paintedBlurs.has(id);
  const watchResumeBlur = (id: string) => (image: HTMLImageElement | null) => {
    if (!image || blurPainted(id)) return;
    const done = () => {
      if (!image.isConnected || !image.complete || image.naturalWidth <= 0) return;
      paintedBlurs.add(id);
      setPaintedResumeBlur(previous => previous.includes(id) ? previous : [...previous, id]);
    };
    if (typeof image.decode === "function") void image.decode().then(done, done);
    else if (image.complete) done();
  };
  // Match the native card: keep a decoded image during metadata refreshes,
  // replacing ordinary artwork only after a textless backdrop displays.
  const retainedResumeArtwork = continueWatching && presentedResumeArtwork?.owner === originalTitleId && !failedImages.includes(presentedResumeArtwork.uri)
    ? presentedResumeArtwork : undefined;
  const requestedResumeArtwork = continueWatching && candidate ? {
    owner: originalTitleId, uri: candidate, srcSet: resumeImageSet(candidate),
    preferred: candidate === textlessBackdrop, reveal: !retainedResumeArtwork,
  } : undefined;
  const preferredResumeArtwork = retainedResumeArtwork && (retainedResumeArtwork.preferred || !requestedResumeArtwork?.preferred)
    ? retainedResumeArtwork : requestedResumeArtwork;
  const currentResumeArtwork = retainedResumeArtwork ?? preferredResumeArtwork;
  const pendingResumeArtwork = preferredResumeArtwork?.uri !== currentResumeArtwork?.uri ? preferredResumeArtwork : undefined;
  const resumeLayers = currentResumeArtwork
    ? (pendingResumeArtwork ? [currentResumeArtwork, pendingResumeArtwork] : [currentResumeArtwork]) : [];
  const imageUrl = continueWatching ? currentResumeArtwork?.uri : candidate;
  const failImage = useCallback((source?: string) => {
    if (source) setFailedImages(previous => previous.includes(source) ? previous : [...previous, source]);
  }, [setFailedImages]);
  const [failedLogo, setFailedLogo] = useState<string | undefined>(undefined);
  const resumeLogo = continueWatching && artwork.logo !== failedLogo ? artwork.logo : undefined;
  // Only over a backdrop: posters already carry their title.
  const posterLogo = composedPoster ? [composedArtwork?.logo, artwork.logo].find(logo => logo && logo !== failedLogo) : undefined;
  const posterGenre = item.genres?.find(genre => genre.trim())?.trim();
  const backdropLogo = wordmark && landscape && !continueWatching && imageUrl && imageUrl !== artwork.poster && artwork.logo !== failedLogo ? artwork.logo : undefined;
  // A card with a logo shows as one picture. The image, blur, shade, logo
  // and genre stay hidden until every part is ready, then fade in together.
  // A card whose parts were all ready this session shows at once, with no fade.
  const compositeLogo = composedPoster ? posterLogo : backdropLogo;
  const compositeKey = !continueWatching && imageUrl && (composedPoster || backdropLogo) ? `${imageUrl}|${compositeLogo ?? ""}` : undefined;
  const [readyLogos, setReadyLogos] = useState<string[]>([]);
  // This card's own image element must be ready, not only the same source
  // elsewhere: a cached image is complete when it attaches, before paint.
  const [attachedImage, setAttachedImage] = useState<string | undefined>(undefined);
  const imageReady = !!imageUrl && (attachedImage === imageUrl || decodedResumeArtwork.includes(imageUrl));
  const logoMeasured = !compositeLogo || readyLogos.includes(compositeLogo) || isWordmarkMeasured(compositeLogo);
  const compositeParts = imageReady && ["soft", "strong"].every(layer => blurPainted(`${imageUrl} ${layer}`)) && logoMeasured;
  const [forcedComposite, setForcedComposite] = useState<string | undefined>(undefined);
  const compositeReady = !!compositeKey && (compositeParts || forcedComposite === compositeKey);
  // Every part was ready earlier this session, so the card shows without a fade.
  const [shownAtMount] = useState(() => compositeKey && imageUrl && decodedImages.has(imageUrl) && logoMeasured
    && ["soft", "strong"].every(layer => paintedBlurs.has(`${imageUrl} ${layer}`)) ? compositeKey : undefined);
  // If a blur plane or logo never reports ready, show the card after a while.
  useEffect(() => {
    if (!compositeKey || !imageReady || compositeParts) return;
    const timer = setTimeout(() => setForcedComposite(compositeKey), 3000);
    return () => clearTimeout(timer);
  }, [compositeKey, imageReady, compositeParts]);
  const compositeState = !compositeKey ? undefined : !compositeReady ? "pending" : compositeKey === shownAtMount ? "shown" : "fade";
  const logoReady = (logo: string) => () => setReadyLogos(previous => previous.includes(logo) ? previous : [...previous, logo]);
  const pressSurface = useRef<HTMLDivElement>(null);
  // Press feedback is local to this paint surface. Updating the attribute
  // in the input handler avoids a React render of the decoded artwork.
  const setPressed = (pressed: boolean) => {
    const surface = pressSurface.current;
    if (!surface) return;
    if (pressed) surface.dataset.pressed = "true";
    else delete surface.dataset.pressed;
  };
  const subtitle = typeof item.year === "number" && item.year >= 1888 ? item.year.toString() : item.releaseInfo || "";
  const resumeCaption = item.type === "series"
    ? item.progressLabel || (typeof item.seasonNumber === "number" && typeof item.episodeNumber === "number"
      ? `S${item.seasonNumber} • E${item.episodeNumber}` : undefined) : undefined;
  const duration = item.resumeDurationSeconds;
  const position = item.resumePositionTicks;
  const remaining = continueWatching && typeof duration === "number" && Number.isFinite(duration) && duration > 0
    && typeof position === "number" && Number.isFinite(position) && position >= 0
    ? formatTimeLeft(duration - position) : undefined;
  const resumeProgress = remaining !== undefined ? position! / duration! * 100 : item.progressPercent;
  const progressPercent = continueWatching && typeof resumeProgress === "number" && Number.isFinite(resumeProgress)
    ? Math.min(100, Math.max(0, resumeProgress)) : null;

  function cardMedia(options?: CardPlayback): MediaToPlay {
    const episode = options?.videoId ? parseSeriesRouteId(options.videoId) : null;
    return {
      details: projectPlaybackDetails({ ...item, id: item.seriesId || item.id, name: item.showName || item.name }),
      detailsPath: linkHref,
      id: options?.titleId || item.id,
      name: item.episodeTitle || item.name,
      type: item.type,
      resumePositionTicks: options ? options.resumePosition : item.resumePositionTicks,
      streamUrl: item.streamUrl,
      mediaSourceId: options?.videoId || item.mediaSourceId,
      seriesId: item.type === "series" ? options?.titleId || item.seriesId || item.id : undefined,
      showName: item.type === "series" ? item.showName || item.name : undefined,
      episodeTitle:
        item.type === "series" ? item.episodeTitle : undefined,
      seasonNumber: episode?.season ?? item.seasonNumber,
      episodeNumber: episode?.episode ?? item.episodeNumber,
      backdropUrl: artwork.background,
      subtitleFilename: item.subtitleFilename,
      subtitleVideoSize: item.subtitleVideoSize,
    };
  }

  const playCard = async (options?: CardPlayback, animateEntrance = true) => {
    const target = cardMedia(options);
    // A warmed stream starts at once; otherwise a resume card hands over its stream list.
    const prepared = options ? undefined : playbackWarmup.take(target);
    await playMedia(prepared ? { ...prepared, animateEntrance }
      : { ...target, animateEntrance, streamRequest: continueWatching ? warmup?.claim(item) : undefined });
    setIsPlayerVisible(true);
  };

  const handlePlayClick = async (e: React.MouseEvent) => {
    e.preventDefault(); e.stopPropagation();
    await playCard(undefined, e.detail > 0);
  };

  return (
    <MediaCardMenu item={item} continueWatching={continueWatching} detailsHref={linkHref} onPlay={playCard} onResolvedId={resolveHistoryId} onRemovalIntent={onRemovalIntent}>
    <div
      data-home-aurora-card=""
      data-aurora-primary={imageUrl}
      data-aurora-fallback={imageUrl ? (continueWatching ? artwork.poster : artwork.background) : undefined}
      data-continue-watching={continueWatching || undefined}
      data-reveal-artwork={continueWatching || revealArtwork || undefined}
      onPointerEnter={event => {
        if (event.pointerType !== "mouse" || !window.matchMedia("(hover: hover) and (pointer: fine)").matches) return;
        warmOnIntent();
        homeScene?.hover(paletteOwner.current, {
          primary: continueWatching ? (currentResumeArtwork?.preferred ? currentResumeArtwork.uri : artwork.background) : artwork.poster,
          fallback: continueWatching ? artwork.poster : artwork.background,
        });
      }}
      onPointerDownCapture={event => {
        if (event.button === 0 && event.isPrimary !== false) setPressed(true);
      }}
      onPointerUpCapture={() => setPressed(false)}
      onPointerCancelCapture={() => setPressed(false)}
      onPointerLeave={() => { setPressed(false); homeScene?.leave(paletteOwner.current); leaveWarmup(); metadataIntent.cancel(); }}
      onBlurCapture={event => { if (!(event.relatedTarget instanceof Node) || !event.currentTarget.contains(event.relatedTarget)) { setPressed(false); leaveWarmup(); metadataIntent.cancel(); } }}
      onFocusCapture={event => {
        // Pointer clicks focus links too; only keyboard focus selects instantly.
        if (!(event.target instanceof Element) || !event.target.matches(":focus-visible")) return;
        if (event.relatedTarget instanceof Node && event.currentTarget.contains(event.relatedTarget)) return;
        warmOnIntent();
        homeScene?.focus(paletteOwner.current, {
          primary: continueWatching ? (currentResumeArtwork?.preferred ? currentResumeArtwork.uri : artwork.background) : artwork.poster,
          fallback: continueWatching ? artwork.poster : artwork.background,
        });
      }}
      className={`${styles.card} relative cursor-pointer select-none ${
        continueWatching ? styles.resumeCard : fullWidth ? "w-full" : landscape ? styles.landscape : "w-36"
      }`}
    >
      <IntentLink href={linkHref} scroll={false} draggable={false}
        className={`${styles.detailsLink} absolute inset-0 z-10`}
        aria-label={`View details for ${item.name || "Untitled"}`} />
      <div ref={pressSurface} data-home-aurora-artwork="" className={`${styles.surface} ${continueWatching ? styles.resumeSurface : ""} relative w-full ${wide ? "aspect-video" : "aspect-[2/3]"}`}>
        <div className={`${styles.frame} absolute inset-0 overflow-hidden`}>
          {continueWatching ? resumeLayers.map(plane => (
            <div key={plane.uri} data-resume-current={plane.uri === imageUrl}
              className={`${styles.artworkBounds} absolute inset-0`}>
              <ArtworkImage
                reveal={plane.reveal} waitForDecode src={plane.uri} srcSet={plane.srcSet} sizes={RESUME_IMAGE_SIZES}
                width={320} height={180} loading="eager" data-prefetch-artwork=""
                onReady={() => {
                  setDecodedResumeArtwork(previous => previous.includes(plane.uri) ? previous : [...previous, plane.uri]);
                  setPresentedResumeArtwork(previous => previous?.owner === plane.owner && previous.preferred
                    && !plane.preferred && !failedImages.includes(previous.uri) ? previous
                    : previous?.owner === plane.owner && previous.uri === plane.uri ? previous : plane);
                }}
                onUnavailable={failImage}
                alt="" className={`${styles.artwork} block w-full h-full object-cover`} draggable={false}
              />
              {/* WebKit can skip painting a masked, filtered image that
                  decoded while hidden or before its plane became current,
                  leaving the card without blur. Insert the blur planes only
                  for the visible plane, after the same source has decoded. */}
              <div className={styles.artworkGlass} aria-hidden="true">
                {plane.uri === imageUrl && decodedResumeArtwork.includes(plane.uri) && ["soft", "strong"].map(layer => (
                  <div className={styles.resumeBlurPlane} data-resume-blur={layer} key={layer}
                    data-blur-ready={paintedResumeBlur.includes(`${plane.uri} ${layer}`) || undefined}>
                    <img ref={watchResumeBlur(`${plane.uri} ${layer}`)} src={plane.uri} srcSet={plane.srcSet} sizes={RESUME_IMAGE_SIZES}
                      width={320} height={180} loading="eager" decoding="async" alt="" draggable={false}
                      className={styles.resumeBlurImage} />
                  </div>
                ))}
              </div>
            </div>
          )) : (
            /* Definite bounds keep WebKit image heights inside the poster frame. */
            <div className={`${styles.artworkBounds} absolute inset-0`} data-composite={compositeState}>
              {imageUrl ? (
                <ArtworkImage
                  // A card with a logo fades in as a whole, below; only a plain cold image fades by itself.
                  reveal={compositeKey || imageUrl === composedPoster ? false : "late"} waitForDecode={false}
                  src={imageUrl} sizes={landscape ? "320px" : undefined}
                  width={landscape ? 320 : 144} height={landscape ? 180 : 216} loading={imageUrl === composedPoster ? "eager" : "lazy"}
                  onUnavailable={failImage}
                  ref={compositeKey ? (image: HTMLImageElement | null) => {
                    if (image?.complete && image.naturalWidth > 0) setAttachedImage(imageUrl);
                  } : undefined}
                  onReady={backdropLogo || composedPoster ? () => {
                    decodedImages.add(imageUrl);
                    setDecodedResumeArtwork(previous => previous.includes(imageUrl) ? previous : [...previous, imageUrl]);
                  } : undefined}
                  alt="" className={`${styles.artwork} block w-full h-full ${landscape && imageUrl === artwork.poster ? "object-contain" : "object-cover"}`}
                  draggable={false}
                />
              ) : composedPending ? null : <ArtworkPlaceholder className="w-full h-full" aria-hidden="true" />}
              {/* As on the iOS landscape card: the logo sits at the foot over the
                  Continue Watching blur planes and shade, which keep it legible on
                  bright backdrops. The planes wait for the image, as there. */}
              {(backdropLogo || composedPoster) && imageUrl && (
                <div className={`${styles.artworkGlass} ${composedPoster ? styles.posterGlass : styles.backdropGlass}`} aria-hidden="true">
                  {/* The planes mount once the image has decoded; a prepared textless poster has already. */}
                  {imageReady && ["soft", "strong"].map(layer => (
                    <div className={styles.resumeBlurPlane} data-resume-blur={layer} key={layer}
                      data-blur-ready={blurPainted(`${imageUrl} ${layer}`) || undefined}>
                      <img ref={watchResumeBlur(`${imageUrl} ${layer}`)} src={imageUrl} width={landscape ? 320 : 144} height={landscape ? 180 : 216}
                        loading="eager" decoding="async" alt="" draggable={false} className={styles.resumeBlurImage} />
                    </div>
                  ))}
                </div>
              )}
              {backdropLogo && (
                <div className={styles.backdropWordmark} aria-hidden="true">
                  {/* Sized by its visible ink, not its transparent canvas, as on iOS. */}
                  <HeroWordmark key={backdropLogo} src={backdropLogo} alt="" loading="lazy"
                    className={styles.backdropWordmarkSlot} onReady={logoReady(backdropLogo)} onError={() => setFailedLogo(backdropLogo)} />
                </div>
              )}
              {composedPoster && (
                <div className={styles.posterTitle} data-genre={posterGenre ? "" : undefined} aria-hidden="true">
                  {posterLogo ? (
                    <HeroWordmark key={posterLogo} src={posterLogo} alt="" maxHeight={posterLogoHeight}
                      className={styles.posterWordmarkSlot} onReady={logoReady(posterLogo)} onError={() => setFailedLogo(posterLogo)} />
                  ) : <span className={styles.posterFallbackTitle}>{item.name}</span>}
                  {posterGenre && <span className={styles.posterGenre}>{posterGenre}</span>}
                </div>
              )}
            </div>
          )}
        </div>
        <div className={`${styles.playOverlay} absolute inset-0 z-30 flex items-center justify-center`}>
          <button type="button" aria-label={`Play ${item.episodeTitle || item.name}`}
            onClick={handlePlayClick}
            onPointerEnter={() => { preloadPlayer(); if (!continueWatching) playbackWarmup.intent(cardMedia()); }}
            onFocus={() => { preloadPlayer(); if (!continueWatching) playbackWarmup.intent(cardMedia()); }}
            onPointerLeave={() => { if (!continueWatching) playbackWarmup.leave(cardMedia()); }}
            onBlur={() => { if (!continueWatching) playbackWarmup.leave(cardMedia()); }}
            className={`${styles.playButton} relative z-40 rounded-full p-3 backdrop-blur-md`} draggable={false}>
            <Play className="h-6 w-6 text-white fill-white" aria-hidden="true" />
          </button>
        </div>
        <div className={`${styles.status} pointer-events-none absolute inset-0 z-40`}>
          <WatchedIndicator
            id={historyId}
            type={item.type}
            videoId={historyVideoId || (item.type === "series" && item.seasonNumber !== undefined && item.episodeNumber !== undefined
              ? `${historyId}:${item.seasonNumber}:${item.episodeNumber}` : undefined)}
            aboveProgress={progressPercent !== null}
          />

        </div>
        {continueWatching && <>
          <div className={styles.resumeTitleArea} aria-hidden="true" />
          <div className={styles.resumeTitleOverlay} aria-hidden="true">
            {resumeLogo ? (
              <div className={styles.resumeWordmarkSlot} aria-hidden="true">
                <ArtworkImage key={resumeLogo} src={resumeLogo} alt="" waitForDecode reveal="late"
                  data-resume-wordmark="" className={styles.resumeWordmark} draggable={false} loading="eager"
                  onUnavailable={setFailedLogo} />
              </div>
            ) : <span className={styles.resumeFallbackTitle} aria-hidden="true">{item.name}</span>}
          </div>
          <div className={styles.resumeMetadata}>
            <div className={styles.resumeStatus}>
              <span className={styles.resumeIndicator} aria-hidden="true">
                <Play size={12} fill="currentColor" />
              </span>
              {progressPercent !== null && (
                <div role="progressbar" aria-label={`${item.name} playback progress`} aria-valuemin={0} aria-valuemax={100}
                  aria-valuenow={progressPercent} aria-valuetext={remaining !== undefined ? remaining.spoken : item.progressLabel || undefined}
                  className={styles.resumeTrack}>
                  <div className={styles.resumeFill} style={{ width: `${progressPercent}%` }} />
                </div>
              )}
              {!!resumeCaption && <span className={styles.resumeCaption}>{resumeCaption}</span>}
            </div>
            {remaining !== undefined && <span className={styles.resumeRemaining}>{remaining.label}</span>}
          </div>
        </>}
      </div>
      {!continueWatching && <div className="px-1">
        <div className={`mt-2.5 text-sm font-medium text-foreground ${titleLines === 2 ? "line-clamp-2 break-words leading-snug" : "truncate"}`}>
          {item.name}
        </div>
        <div className="text-xs text-muted-foreground mt-0.5">
          {subtitleContent ?? subtitle}
        </div>
      </div>}
    </div>
    </MediaCardMenu>
  );
}
