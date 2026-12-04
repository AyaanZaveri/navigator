import type { ReactNode } from "react";
import { Star, Zap } from "lucide-react";
import type { StremioStream } from "@/types/stremio";
import { Badge } from "@/components/ui/badge";
import { getStreamCardMetadata } from "@/lib/media/stream-card-metadata";
import styles from "./media-actions.module.css";

// Badge labels that have bundled format artwork. Other labels render as text.
// Logos are plain images, not CSS masks: Chromium-based browsers redraw masks
// at a different size when the pressed card gets a transform layer, so masked
// logos shrank on their own instead of scaling with the badge.
const formatLogos: Record<string, { key: string; src: string; width: number; height: number }> = {
    IMAX: { key: "imax", src: "/logo/formats/imax.png", width: 54, height: 10 },
    "Dolby Vision": { key: "dolby-vision", src: "/logo/formats/dolby-vision-stacked.png", width: 42, height: 15 },
    "HDR10+": { key: "hdr10plus", src: "/logo/formats/hdr10plus.svg", width: 50, height: 11 },
    "Dolby Atmos": { key: "dolby-atmos", src: "/logo/formats/dolby-atmos-stacked.png", width: 42, height: 15 },
    TrueHD: { key: "dolby-truehd", src: "/logo/formats/dolby-truehd.svg", width: 59, height: 14 },
    "DTS:X": { key: "dts-x", src: "/logo/formats/dts-x.svg", width: 39, height: 13 },
};

function StreamFormatBadge({ format }: { format: string }) {
    const logo = formatLogos[format];
    let content: ReactNode = format;
    if (logo) {
        // eslint-disable-next-line @next/next/no-img-element
        content = <img aria-hidden="true" alt="" className={styles.streamBadgeLogo} data-format-logo={logo.key} src={logo.src} width={logo.width} height={logo.height} draggable={false} />;
    } else if (format === "AV1") {
        content = <span aria-hidden="true" className={styles.streamBadgeAv1}>
            {/* eslint-disable-next-line @next/next/no-img-element */}
            <img className={styles.av1Black} src="/logo/formats/av1-black.svg" alt="" width="26" height="14" />
            {/* eslint-disable-next-line @next/next/no-img-element */}
            <img className={styles.av1White} src="/logo/formats/av1-white.svg" alt="" width="26" height="14" />
        </span>;
    } else if (format === "DD+" || format === "DD") {
        content = <span aria-hidden="true" className={styles.streamBadgeDolby}>
            {/* The double-D glyph from public/logo/formats/dolby-vision.svg. */}
            <svg viewBox="0 0 17.0869904 12.0119934" width="16" height="11.25">
                <path fill="currentColor" d="M0,12.0119934h1.7720032c3.3089905,0,6.0059967-2.697998,6.0059967-6.0059814C7.7779999,2.6960144,5.0809937,0,1.7720032,0H0V12.0119934z M17.0869904,0h-1.7719879c-3.3090057,0-6.0070038,2.6960144-6.0070038,6.006012c0,3.3079834,2.697998,6.0059814,6.0070038,6.0059814h1.7719879V0z" />
            </svg>
            {format}
        </span>;
    }
    return (
        <Badge variant="secondary" className={styles.streamBadge} role={content === format ? undefined : "img"}
            aria-label={content === format ? undefined : format} title={format}>
            {content}
        </Badge>
    );
}

/** Matches the Expo stream card: a quality heading with the file size, the
 * provider's own text, then format badges for dynamic range, codecs and audio. */
export function StreamSummary({ stream, fallbackLabel }: { stream: StremioStream; fallbackLabel: string }) {
    const { resolution, source, lightning, stars, badges, filename, fileSize, label, details } = getStreamCardMetadata(stream);
    const heading = resolution ?? source ?? label ?? fallbackLabel;
    const detailLines = details.filter(line => line !== heading);
    return (
        <>
            <span className={styles.streamHeader}>
                <span className={styles.streamName + " " + styles.streamHeading}>
                    <span>{heading}</span>
                    {lightning && (
                        <span role="img" aria-label="Lightning">
                            <Zap aria-hidden="true" className={styles.streamIcon + " " + styles.streamLightning} />
                        </span>
                    )}
                    {resolution && source && <span className={styles.streamSource}>{source}</span>}
                </span>
                {fileSize && <span className={styles.streamSize}>{fileSize}</span>}
            </span>
            {stars.length > 0 && (
                <span className={styles.streamStars} role="img" aria-label={stars.filter(Boolean).length + " of " + stars.length + " stars"}>
                    {stars.map((filled, index) => (
                        <Star key={index} aria-hidden="true" className={styles.streamIcon} fill={filled ? "currentColor" : "none"} />
                    ))}
                </span>
            )}
            {detailLines.map((line, index) => (
                <span key={index} className={styles.streamTitle}>{line}</span>
            ))}
            {filename && <span className={styles.streamFile}>{filename}</span>}
            {badges.length > 0 && (
                <span className={styles.streamBadges}>
                    {badges.map(badge => <StreamFormatBadge key={badge} format={badge} />)}
                </span>
            )}
        </>
    );
}
