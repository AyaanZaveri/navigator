"use client";

import { useCallback, useState } from "react";
import { ArtworkImage } from "@/components/artwork-image";
import { artworkSampleUrl, publicArtworkUrl } from "@/lib/artwork";
import styles from "./player-loading-wordmark.module.css";

type Stage = "direct" | "proxy" | "failed";

/** The image service rasterizes SVGs at their viewBox size, which can be
 * only a few dozen pixels. Request enough pixels for the largest wordmark box. */
function wordmarkProxyUrl(source: string): string {
    const proxy = artworkSampleUrl(source);
    return proxy !== source && /\.svg$/i.test(source) ? `${proxy}&w=1600` : proxy;
}

export function PlayerLoadingWordmark({ src, alt, loading }: {
    src: string;
    alt: string;
    loading: boolean;
}) {
    const [failure, setFailure] = useState<{ src: string; stage: Stage } | null>(null);
    const proxySrc = wordmarkProxyUrl(src);
    const cors = Boolean(publicArtworkUrl(src));
    const stage = failure?.src === src ? failure.stage : undefined;
    const imageSrc = stage === "proxy" ? proxySrc : src;
    const unavailable = useCallback(() => setFailure({
        src,
        // A CDN response cached from a no-CORS request fails a CORS reload.
        // Retry the original vector without CORS before rasterizing it.
        stage: !stage && cors ? "direct" : stage !== "proxy" && proxySrc !== src ? "proxy" : "failed",
    }), [src, stage, cors, proxySrc]);

    // CSS masks fetch anonymously. Match the artwork request so both can
    // share the browser cache, then attach the mask after the image decodes.
    const crossOrigin = stage === "proxy" || (!stage && cors) ? "anonymous" : undefined;
    // The no-CORS retry reuses the URL, so readiness also tracks the mode.
    const imageKey = `${imageSrc}:${crossOrigin || ""}`;
    const [readyKey, setReadyKey] = useState<string | null>(null);
    const ready = useCallback(() => setReadyKey(imageKey), [imageKey]);
    // A no-CORS image cannot supply mask pixels. Use the image service then.
    const maskSrc = stage === "direct" ? proxySrc : imageSrc;
    const maskImage = `url(${JSON.stringify(maskSrc)})`;

    return (
        <div className={styles.root} data-player-wordmark="" data-state={stage || "image"}>
            <div className={styles.logo} data-loading={loading || undefined}>
                {stage === "failed" ? <span className={styles.fallback}>{alt.replace(/ logo$/i, "")}</span> : <ArtworkImage
                    key={imageKey}
                    src={imageSrc}
                    fetchPriority="high"
                    decoding="async"
                    crossOrigin={crossOrigin}
                    alt={alt}
                    draggable={false}
                    className={styles.image}
                    waitForDecode
                    fallbackText=""
                    onReady={ready}
                    onUnavailable={unavailable}
                />}
                {loading && readyKey === imageKey && stage !== "failed" && (stage !== "direct" || maskSrc !== src) && (
                    <span
                        aria-hidden="true"
                        className={styles.mask}
                        style={{ maskImage, WebkitMaskImage: maskImage }}
                    >
                        <span className={styles.sheen} />
                    </span>
                )}
            </div>
        </div>
    );
}
