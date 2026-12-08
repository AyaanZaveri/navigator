import type { DesktopBridge, ExternalPlayerId } from "@/lib/desktop/bridge";

export type { ExternalPlayerId };

export type ExternalPlayer = {
  id: ExternalPlayerId;
  name: string;
  /** The player's mark. Without one, the menu shows a generic play icon. */
  logo?: string;
};

const players: Record<ExternalPlayerId, ExternalPlayer> = {
    iina: { id: "iina", name: "IINA", logo: "/logo/players/iina.webp" },
    vlc: { id: "vlc", name: "VLC", logo: "/logo/players/vlc.webp" },
    infuse: { id: "infuse", name: "Infuse", logo: "/logo/players/infuse.webp" },
    mpv: { id: "mpv", name: "mpv", logo: "/logo/players/mpv.webp" },
    // MPC-HC's only mark is the "321" clapperboard, which reads poorly at menu size.
    "mpc-hc": { id: "mpc-hc", name: "MPC-HC" },
};

export type BrowserPlatform = "macos" | "windows" | "ios" | "android" | "other";

/** Players a browser can reach through a URL scheme the player registers. */
const browserPlayers: Record<BrowserPlatform, ExternalPlayerId[]> = {
    macos: ["iina", "infuse", "mpv"],
    // Windows players register no URL scheme that a browser can open.
    windows: [],
    ios: ["vlc", "infuse"],
    android: ["vlc", "mpv"],
    other: [],
};

export function browserPlatform(nav: Pick<Navigator, "userAgent" | "platform" | "maxTouchPoints"> & { userAgentData?: { platform?: string } }): BrowserPlatform {
    const platform = (nav.userAgentData?.platform || nav.platform || "").toLowerCase();
    const agent = nav.userAgent.toLowerCase();
    if (/android/.test(agent)) return "android";
    if (/iphone|ipad|ipod/.test(agent) || (platform.startsWith("mac") && nav.maxTouchPoints > 1)) return "ios";
    if (platform.startsWith("mac")) return "macos";
    if (platform.startsWith("win")) return "windows";
    return "other";
}

/** Known players in the given order. Unknown ids are skipped. */
export function externalPlayersById(ids: readonly string[]): ExternalPlayer[] {
    return ids.filter((id): id is ExternalPlayerId => id in players).map(id => players[id]);
}

/** The desktop app reports installed players. Browsers get scheme players. */
export function availableExternalPlayers(bridge: Pick<DesktopBridge, "capabilities"> | undefined, platform: BrowserPlatform): ExternalPlayer[] {
    return externalPlayersById(bridge ? bridge.capabilities?.externalPlayers ?? [] : browserPlayers[platform]);
}

/** An absolute HTTP(S) stream address, or null for blob and other local sources. */
export function shareableStreamUrl(value: string | null | undefined, base: string): string | null {
    if (!value) return null;
    try {
        const url = new URL(value, base);
        return url.protocol === "http:" || url.protocol === "https:" ? url.href : null;
    } catch {
        return null;
    }
}

/** The link that opens a stream in a player from a browser. */
export function externalPlayerLink(id: ExternalPlayerId, streamUrl: string, platform: BrowserPlatform): string | null {
    const encoded = encodeURIComponent(streamUrl);
    switch (id) {
    case "iina": return `iina://weblink?url=${encoded}`;
    case "infuse": return `infuse://x-callback-url/play?url=${encoded}`;
    case "vlc":
        if (platform === "android") return androidIntent(streamUrl, "org.videolan.vlc");
        return `vlc-x-callback://x-callback-url/stream?url=${encoded}`;
    case "mpv":
        if (platform === "android") return androidIntent(streamUrl, "is.xyz.mpv");
        // mpv.app 0.40 and later registers mpv:// and plays the address after the prefix.
        return platform === "macos" ? `mpv://${streamUrl}` : null;
    default: return null;
    }
}

function androidIntent(streamUrl: string, packageName: string) {
    const url = new URL(streamUrl);
    const scheme = url.protocol.slice(0, -1);
    return `intent://${url.href.slice(url.protocol.length + 2)}#Intent;scheme=${scheme};action=android.intent.action.VIEW;type=video/*;package=${packageName};end`;
}
