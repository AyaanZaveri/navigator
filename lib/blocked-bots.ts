import list from "@/lib/blocked-bots.json";

// vercel.json denies these crawlers at the edge. the proxy checks the same
// list so hosts without that firewall (cloudflare, self-hosted) block them too.
const BLOCKED = new RegExp(list.block.join("|"), "i");
const ALLOWED = new RegExp(list.allow, "i");

export function isBlockedBot(userAgent: string | null | undefined): boolean {
    return !!userAgent && BLOCKED.test(userAgent) && !ALLOWED.test(userAgent);
}

// Chat and social apps that fetch one page per shared link to build a
// preview card. Guests who are not one of these cannot open title pages.
const LINK_PREVIEW = /facebookexternalhit|facebot|twitterbot|discordbot|slackbot|telegrambot|whatsapp|linkedinbot|redditbot|skypeuripreview|iframely|embedly|mastodon\/|bluesky cardyb/i;

export function isLinkPreview(userAgent: string | null | undefined): boolean {
    return !!userAgent && LINK_PREVIEW.test(userAgent);
}
