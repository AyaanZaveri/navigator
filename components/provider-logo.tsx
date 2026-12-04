import type { SyncProvider } from "@/lib/server/sync/types";

// Stremio: official asset from github.com/Stremio/stremio-brand.
// Nuvio: vector redraw of the official mark at nuvio.tv/assets/Logo_1080x1080.png.
// TorBox: official logo from torbox.app/assets/logo-bb7a9579.svg.
// Each identifies the service only. The services keep ownership of their marks.
const LOGOS: Record<SyncProvider | "torbox", string> = { stremio: "/logo/stremio.svg", nuvio: "/logo/nuvio.svg", torbox: "/logo/torbox.svg" };

/** Decorative service mark. The visible service name gives the accessible label. */
export function ProviderLogo({ provider, className = "size-4" }: { provider: SyncProvider | "torbox"; className?: string }) {
    // eslint-disable-next-line @next/next/no-img-element
    return <img src={LOGOS[provider]} alt="" aria-hidden="true" draggable={false} className={`${className} shrink-0 object-contain`} />;
}
