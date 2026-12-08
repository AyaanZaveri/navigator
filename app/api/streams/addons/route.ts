import { NextResponse } from "next/server";
import { getInstalledAddons } from "@/app/actions/auth";
import type { StremioAddon } from "@/types/stremio";
import { createHash } from "node:crypto";
import { streamAddonIdentities } from "@/lib/server/stream-addon-identity";
import { cookies } from "next/headers";
import { JELLYFIN_COOKIE, readJellyfinSession } from "@/lib/server/jellyfin/session";
import { JELLYFIN_SOURCE_ID } from "@/lib/server/jellyfin/streams";

function addonSupportsStream(addon: StremioAddon, type?: string): boolean {
  return addon.manifest.resources.some((resource) => {
    if (typeof resource === "string") {
      return resource === "stream";
    }
    if (resource.name !== "stream") return false;
    if (!type) return true;
    if (!resource.types || resource.types.length === 0) return true;
    return resource.types.includes(type);
  });
}

export async function GET(request: Request) {
  try {
    const { searchParams } = new URL(request.url);
    const type = searchParams.get("type") ?? "movie";

    const addons = await getInstalledAddons();
    const streamAddons = streamAddonIdentities(addons)
      .filter(({ addon }) => addonSupportsStream(addon, type))
      .map(({ id, addon }) => ({
        id,
        name: addon.manifest.name || "Unknown addon",
        logo: addon.manifest.logo,
        transportUrl: addon.transportUrl,
      }));

    // A connected Jellyfin server is one more source. It has no transport URL, so the
    // client asks Navigator's own stream route, which keeps the server reachable from here.
    const jellyfin = type === "movie" || type === "series" ? await readJellyfinSession((await cookies()).get(JELLYFIN_COOKIE)?.value) : null;
    const sources = jellyfin ? [...streamAddons, { id: JELLYFIN_SOURCE_ID, name: jellyfin.serverName || "Jellyfin", logo: "/logo/jellyfin.svg" }] : streamAddons;

    const revision = createHash("sha256").update(JSON.stringify([
      addons.map(addon => [addon.transportUrl, addon.manifest]),
      jellyfin ? [jellyfin.server, jellyfin.userId, jellyfin.serverName] : null,
    ])).digest("hex");
    return NextResponse.json({ addons: sources, revision }, { headers: { "Cache-Control": "private, no-store" } });
  } catch (error: any) {
    if (error?.message?.includes("Not authenticated")) {
      return NextResponse.json({ addons: [] }, { status: 401 });
    }
    console.error("Failed to list stream addons:", error);
    return NextResponse.json({ addons: [] }, { status: 500 });
  }
}
