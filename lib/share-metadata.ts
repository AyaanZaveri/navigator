import type { Metadata } from "next";

/**
 * Title, description and artwork for link previews in Discord, iMessage,
 * Slack, X and similar apps. The image is the provider's own URL (TMDB or
 * the add-on), so a preview never renders an image on Navigator's server.
 */
export function shareMetadata({ title, description, image, wide }: {
    title: string;
    description?: string | null;
    image?: string | null;
    /** A landscape backdrop. Portrait posters and photos use the small card. */
    wide?: boolean;
}): Metadata {
    const text = description?.replace(/\s+/g, " ").trim();
    const cut = text ? text.lastIndexOf(" ", 197) : -1;
    const summary = text && text.length > 200 ? `${text.slice(0, cut > 100 ? cut : 197)}…` : text || undefined;
    const artwork = image && /^https?:\/\//.test(image) ? image : undefined;
    return {
        title: `${title} · Navigator`,
        description: summary,
        openGraph: { title, description: summary, siteName: "Navigator", type: "website", images: artwork ? [artwork] : undefined },
        twitter: { card: artwork && wide ? "summary_large_image" : "summary", title, description: summary, images: artwork ? [artwork] : undefined },
    };
}
