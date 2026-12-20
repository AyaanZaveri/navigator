"use client";

import { useCallback, useEffect, useRef, useState, type CSSProperties } from "react";
import { getWordmarkBounds, getWordmarkDensity, getWordmarkLightBrightness } from "@/lib/wordmark-bounds";
import { publicArtworkUrl } from "@/lib/artwork";
import { cn } from "@/lib/utils";
import styles from "./hero-wordmark.module.css";

const fullBounds = { left: 0, top: 0, width: 1, height: 1 };

type WordmarkAnalysis = ReturnType<typeof measureWordmark>;

// Measurements by source and sampling mode, so a card that mounts again
// (rail recycling, a row scrolled back into view) sizes its logo on the
// first frame instead of measuring a canvas again.
const measured = new Map<string, WordmarkAnalysis>();
const MEASURED_LIMIT = 800;

function measureKey(src: string, canSample: boolean, adaptToLightBackdrop: boolean) {
  return `${src}|${canSample}|${adaptToLightBackdrop}`;
}

function remember(key: string, analysis: WordmarkAnalysis) {
  measured.delete(key);
  measured.set(key, analysis);
  if (measured.size > MEASURED_LIMIT) measured.delete(measured.keys().next().value!);
}

/** True when the logo is measured, so it draws at its final size on the first frame. */
export function isWordmarkMeasured(src: string, adaptToLightBackdrop = false) {
  return measured.has(measureKey(src, true, adaptToLightBackdrop)) || measured.has(measureKey(src, false, adaptToLightBackdrop));
}

/** Loads, decodes and measures a logo before its card shows, so the card
 * draws the logo at its final size with the artwork. Never rejects. */
export function prepareWordmark(src: string, adaptToLightBackdrop = false): Promise<void> {
  const key = measureKey(src, true, adaptToLightBackdrop);
  if (measured.has(key) || typeof Image === "undefined") return Promise.resolve();
  return new Promise<void>(resolve => {
    const image = new Image();
    // The same CORS mode as the card's own image, so both share one cache entry.
    if (publicArtworkUrl(src)) image.crossOrigin = "anonymous";
    image.src = src;
    const done = () => {
      if (image.naturalWidth && image.naturalHeight) remember(key, measureWordmark(image, true, adaptToLightBackdrop));
      resolve();
    };
    if (typeof image.decode === "function") void image.decode().then(done, () => resolve());
    else { image.onload = done; image.onerror = () => resolve(); }
  });
}

function measureWordmark(image: HTMLImageElement, canSample: boolean, adaptToLightBackdrop: boolean) {
  const { naturalWidth, naturalHeight } = image;
  const intrinsic = {
    bounds: fullBounds,
    aspect: naturalWidth / naturalHeight,
    dense: false,
    lightBrightness: undefined,
  };
  if (!canSample) return intrinsic;

  const canvas = document.createElement("canvas");
  const scale = Math.min(1, 160 / Math.max(naturalWidth, naturalHeight));
  canvas.width = Math.max(1, Math.round(naturalWidth * scale));
  canvas.height = Math.max(1, Math.round(naturalHeight * scale));
  const context = canvas.getContext("2d", { willReadFrequently: true });
  if (!context) return intrinsic;

  try {
    context.drawImage(image, 0, 0, canvas.width, canvas.height);
    const pixels = context.getImageData(0, 0, canvas.width, canvas.height).data;
    const bounds = getWordmarkBounds(pixels, canvas.width, canvas.height);
    if (!bounds) return intrinsic;
    return {
      bounds,
      dense: getWordmarkDensity(pixels, canvas.width, canvas.height, bounds) > .5,
      aspect: (naturalWidth * bounds.width) / (naturalHeight * bounds.height),
      lightBrightness: adaptToLightBackdrop ? getWordmarkLightBrightness(pixels) : undefined,
    };
  } catch {
    // Intrinsic dimensions are available even when the browser restricts pixel access.
    return intrinsic;
  }
}

export function HeroWordmark({ src, alt, className, fetchPriority, onError, adaptToLightBackdrop = false, loading = "eager", maxHeight, onReady }: {
  src: string;
  alt: string;
  className?: string;
  fetchPriority?: "high" | "low" | "auto";
  onError?: () => void;
  adaptToLightBackdrop?: boolean;
  /** Grids of cards load their logos as they near the screen. */
  loading?: "eager" | "lazy";
  /** A CSS height for the logo's visible ink, from its aspect ratio. Replaces
   * the class-based height limits, as the native composed poster does. */
  maxHeight?: (aspect: number) => string;
  /** Called once the logo is measured and drawn at its final size. */
  onReady?: () => void;
}) {
  const [analysis, setAnalysis] = useState<({ src: string } & ReturnType<typeof measureWordmark>) | null>(null);
  const [corsFailedSrc, setCorsFailedSrc] = useState<string | null>(null);
  const displayedImage = useRef<HTMLImageElement | null>(null);
  const settledImage = useRef<HTMLImageElement | null>(null);
  const cors = Boolean(publicArtworkUrl(src)) && corsFailedSrc !== src;

  const key = measureKey(src, corsFailedSrc !== src, adaptToLightBackdrop);

  const imageLoaded = useCallback((image: HTMLImageElement) => {
    if (image !== displayedImage.current || image === settledImage.current || !image.naturalWidth || !image.naturalHeight) return;
    settledImage.current = image;
    if (measured.has(key)) return;
    const analysis = measureWordmark(image, corsFailedSrc !== src, adaptToLightBackdrop);
    remember(key, analysis);
    setAnalysis({ src, ...analysis });
  }, [key, src, corsFailedSrc, adaptToLightBackdrop]);

  const imageFailed = useCallback((image: HTMLImageElement) => {
    if (image !== displayedImage.current || image === settledImage.current) return;
    settledImage.current = image;
    if (cors) setCorsFailedSrc(src);
    else onError?.();
  }, [cors, src, onError]);

  const attachImage = useCallback((image: HTMLImageElement | null) => {
    displayedImage.current = image;
    // Catch images that loaded or failed before React hydrated the markup.
    if (!image?.complete) return;
    if (image.naturalWidth) imageLoaded(image);
    else imageFailed(image);
  }, [imageLoaded, imageFailed]);

  const current = (analysis?.src === src ? analysis : null) ?? measured.get(key) ?? null;
  const ready = Boolean(current);
  useEffect(() => { if (ready) onReady?.(); }, [ready, src, onReady]);
  const bounds = current?.bounds ?? fullBounds;
  const aspect = current?.aspect ?? 800 / 310;
  const lightBrightness = adaptToLightBackdrop ? current?.lightBrightness : undefined;
  const style = lightBrightness === undefined && !maxHeight ? undefined : {
    ...(lightBrightness === undefined ? {} : { "--wordmark-light-brightness": lightBrightness }),
    ...(maxHeight ? { "--wordmark-max-height": maxHeight(aspect) } : {}),
  } as CSSProperties;
  return (
    <div
      className={cn(styles.root, className)}
      style={style}
      data-wide={aspect >= 3 || undefined}
      data-dense={current?.dense || undefined}
      data-ready={Boolean(current) || undefined}
    >
      <div
        className={styles.artwork}
        style={{
          width: `min(100%, calc(var(--wordmark-max-height) * ${aspect}))`,
          aspectRatio: aspect,
        }}
      >
        <div
          className={styles.image}
          style={{
            left: `${(-bounds.left / bounds.width) * 100}%`,
            top: `${(-bounds.top / bounds.height) * 100}%`,
            width: `${100 / bounds.width}%`,
            height: `${100 / bounds.height}%`,
          }}
        >
          <img
            key={`${src}:${cors}`}
            ref={attachImage}
            crossOrigin={cors ? "anonymous" : undefined}
            loading={loading}
            fetchPriority={fetchPriority}
            src={src}
            alt={alt}
            draggable={false}
            width={800}
            height={310}
            className="block size-full max-w-none object-contain"
            onLoad={event => imageLoaded(event.currentTarget)}
            onError={event => imageFailed(event.currentTarget)}
          />
        </div>
      </div>
    </div>
  );
}
