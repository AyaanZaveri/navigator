"use client";

import { useEffect, useLayoutEffect, useRef, useState } from "react";
import { ArtworkImage } from "@/components/artwork-image";
import { episodeGlassGeometry, episodeGlassPosition } from "@/lib/episode-glass";
import { requestEpisodeGlass, type EpisodeGlassImage } from "@/lib/episode-glass-client";
import styles from "./season-episodes.module.css";

/** The sharp 16:9 still and the calibrated, edge-extended glass are separate
 * planes. A worker makes one static image, not a live backdrop filter. */
export function EpisodeGlassArtwork({ source, imageSrc, alt, onUnavailable }: {
    source: string;
    imageSrc: string;
    alt: string;
    onUnavailable: (source?: string) => void;
}) {
    const layer = useRef<HTMLDivElement>(null);
    const canvas = useRef<HTMLCanvasElement>(null);
    const [imageEnd, setImageEnd] = useState(0);
    const [visible, setVisible] = useState(false);
    const [ready, setReady] = useState<string>();
    const [result, setResult] = useState<{ key: string; glass: EpisodeGlassImage }>();
    const [drawn, setDrawn] = useState<string>();
    const key = JSON.stringify([imageSrc, imageEnd]);
    const glass = result?.key === key ? result.glass : undefined;

    useLayoutEffect(() => {
        const element = layer.current;
        if (!element) return;
        const measure = () => {
            const { clientWidth: width, clientHeight: height } = element;
            if (width && height) setImageEnd(episodeGlassGeometry(Math.round(width * 9 / 16), height));
        };
        measure();
        if (typeof ResizeObserver === "undefined") return;
        const observer = new ResizeObserver(measure);
        observer.observe(element);
        return () => observer.disconnect();
    }, []);

    useEffect(() => {
        const element = layer.current;
        if (!element) return;
        if (typeof IntersectionObserver === "undefined") {
            let mounted = true;
            queueMicrotask(() => { if (mounted) setVisible(true); });
            return () => { mounted = false; };
        }
        const observer = new IntersectionObserver(entries => setVisible(entries.some(entry => entry.isIntersecting)), { rootMargin: "160px" });
        observer.observe(element);
        return () => observer.disconnect();
    }, []);

    useEffect(() => {
        if (!visible || ready !== imageSrc || !imageEnd) return;
        // Preserve the sharp image alone when the system requests less transparency.
        if (window.matchMedia("(prefers-reduced-transparency: reduce)").matches) return;
        let current = true;
        const request = requestEpisodeGlass(source, imageEnd);
        void request.result.then(value => {
            if (current && value) setResult({ key, glass: value });
        });
        return () => { current = false; request.release(); };
    }, [visible, ready, imageSrc, source, imageEnd, key]);

    useLayoutEffect(() => {
        if (!glass || !canvas.current) return;
        const target = canvas.current;
        target.width = glass.width; target.height = glass.height;
        const context = target.getContext("2d");
        if (context) {
            context.putImageData(new ImageData(new Uint8ClampedArray(glass.data), glass.width, glass.height), 0, 0);
            setDrawn(key);
        }
    }, [glass, key]);

    const mask = `linear-gradient(to bottom, transparent ${episodeGlassPosition(0.40, imageEnd) * 100}%, #000 ${episodeGlassPosition(0.44, imageEnd) * 100}%)`;
    return (
        <div ref={layer} className={styles.episodeMaterial} data-glass-ready={drawn === key || undefined} aria-hidden="true">
            <div data-episode-artwork="" className={styles.episodeArtwork}>
                <ArtworkImage src={imageSrc} loading="lazy" alt={alt}
                    width={320} height={180} draggable={false} waitForDecode
                    className={styles.episodeStill + " absolute inset-0 block w-full h-full object-cover"}
                    onReady={() => setReady(imageSrc)} onUnavailable={onUnavailable} />
            </div>
            <canvas ref={canvas} className={styles.episodeGlassCanvas} aria-hidden="true"
                style={{ maskImage: mask, WebkitMaskImage: mask }} />
        </div>
    );
}
