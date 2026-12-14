import list from "@/lib/blocked-bots.json";

// vercel.json denies these crawlers at the edge. the proxy checks the same
// list so hosts without that firewall (cloudflare, self-hosted) block them too.
const BLOCKED = new RegExp(list.block.join("|"), "i");
const ALLOWED = new RegExp(list.allow, "i");

export function isBlockedBot(userAgent: string | null | undefined): boolean {
    return !!userAgent && BLOCKED.test(userAgent) && !ALLOWED.test(userAgent);
}
