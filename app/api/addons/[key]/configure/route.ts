import { getAuthData } from "@/lib/server/auth";
import { addonLinks, findInstalledAddon, readAddonCollection } from "@/lib/addon-management";

export async function GET(request: Request, { params }: { params: Promise<{ key: string }> }) {
    try {
        const { backends } = await getAuthData();
        const { key } = await params;
        const addon = findInstalledAddon(await readAddonCollection(backends), key);
        const { configureUrl } = addonLinks(addon);
        if (!configureUrl) return new Response("This addon does not provide a settings page.", { status: 404 });
        // The desktop app opens external pages in the system browser, which has no
        // session. It asks for the address here, then opens only the add-on page.
        if (request.headers.get("accept")?.includes("application/json")) {
            return Response.json({ url: configureUrl }, { headers: { "Cache-Control": "no-store" } });
        }
        return new Response(null, {
            status: 303,
            headers: { Location: configureUrl, "Cache-Control": "no-store", "Referrer-Policy": "no-referrer" },
        });
    } catch (error) {
        if (error instanceof Error && error.message === "Not authenticated") {
            return new Response("Sign in to open add-on settings.", { status: 401 });
        }
        console.error("Addon settings failed:", error);
        return new Response("Could not open addon settings. Return to Addons, refresh the page, and try again.", { status: 400 });
    }
}
