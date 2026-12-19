import { NextResponse } from "next/server";
import type { NextRequest } from "next/server";
import { readSession, SESSION_COOKIE } from "@/lib/server/session";
import { NUVIO_SESSION_COOKIE, nuvioNeedsRefresh, readNuvioSession, refreshNuvioSession, sealNuvioSession } from "@/lib/server/sync/nuvio/session";
import { SESSION_SECONDS } from "@/lib/server/session";
import { cookieRequiresHttps } from "@/lib/cookie-policy";
import { JELLYFIN_COOKIE, readJellyfinSession } from "@/lib/server/jellyfin/session";
import { isBlockedBot, isLinkPreview } from "@/lib/blocked-bots";
import { guestTitlesAllowed } from "@/lib/guest-access";

export async function proxy(request: NextRequest) {
    const path = request.nextUrl.pathname;
    if (isBlockedBot(request.headers.get("user-agent"))) {
        return new NextResponse(null, { status: 403 });
    }
    // Workbenches are local development tools, not signed-in app features.
    if (path === "/states" || path.startsWith("/states/")) {
        const local = ["localhost", "127.0.0.1", "[::1]"].includes(request.nextUrl.hostname);
        return process.env.NODE_ENV === "development" && local
            ? NextResponse.next()
            : new NextResponse(null, { status: 404 });
    }
    const isStaticAsset =
        path.startsWith("/_next/") ||
        path.startsWith("/_vercel/") ||
        path === "/favicon.ico" ||
        path === "/manifest.json" ||
        path === "/apple-icon.png" ||
        path === "/icon0.svg" ||
        path === "/icon1.png" || path === "/manifest.webmanifest" ||
        ["/logo/", "/flags/", "/images/", "/webgpu-player/"].some(prefix => path.startsWith(prefix)) ||
        ["/file.svg", "/next.svg", "/globe.svg", "/window.svg", "/vercel.svg"].includes(path);

    if (isStaticAsset) {
        return NextResponse.next();
    }

    // Public discovery reads built-in metadata providers. Account pages and add-on operations
    // retain their own session gates, including direct API/Server Action calls.
    const isTitlePage = /^\/person\/[1-9]\d*\/?$/.test(path)
        || /^\/movie\/(?:tmdb(?::|%3A)[1-9]\d*|tt\d+)\/?$/i.test(path)
        || /^\/series\/(?:tmdb(?::|%3A)[1-9]\d*|tt\d+)(?:\/\d+\/[1-9]\d*)?\/?$/i.test(path);
    // Title pages render many provider requests and link to each other
    // without end, so guests see them only when the host opts in.
    const isPublicPath = path === "/" || path === "/search" || path === "/login" || path === "/settings/about"
        || (isTitlePage && guestTitlesAllowed());

    const nuvio = await refreshedNuvioSession(request);
    // Any one service is a sign-in, Jellyfin included.
    const isAuthenticated = !!await readSession(request.cookies.get(SESSION_COOKIE)?.value) || !!nuvio?.session
        || !!await readJellyfinSession(request.cookies.get(JELLYFIN_COOKIE)?.value);

    // A shared title link still gets its preview card. The share route sends
    // only the card tags, and the CDN caches it, so it renders no page.
    if (!isAuthenticated && !isPublicPath && isTitlePage && isLinkPreview(request.headers.get("user-agent"))) {
        const card = new URL("/api/share", request.nextUrl);
        card.search = "";
        card.searchParams.set("path", path);
        return NextResponse.rewrite(card);
    }

    let response: NextResponse;
    if (isPublicPath && isAuthenticated && path === "/login") {
        response = NextResponse.redirect(new URL("/", request.nextUrl));
    } else if (!isPublicPath && !isAuthenticated) {
        response = NextResponse.redirect(new URL("/?signIn=1", request.nextUrl));
    } else if (nuvio?.cookie !== undefined) {
        // Server components read cookies from the request, so pass the
        // refreshed token to this render as well as to the browser.
        if (nuvio.cookie) request.cookies.set(NUVIO_SESSION_COOKIE, nuvio.cookie);
        else request.cookies.delete(NUVIO_SESSION_COOKIE);
        response = NextResponse.next({ request: { headers: request.headers } });
    } else {
        response = NextResponse.next();
    }
    if (nuvio?.cookie) {
        response.cookies.set(NUVIO_SESSION_COOKIE, nuvio.cookie, {
            path: "/", maxAge: SESSION_SECONDS, sameSite: "lax", secure: cookieRequiresHttps(), httpOnly: true,
        });
    } else if (nuvio?.cookie === null) {
        response.cookies.delete(NUVIO_SESSION_COOKIE);
    }
    return response;
}

/** Nuvio access tokens expire, and only a response can store a new one.
 * `cookie` is a new value, null to remove a revoked session, or undefined. */
async function refreshedNuvioSession(request: NextRequest) {
    const session = await readNuvioSession(request.cookies.get(NUVIO_SESSION_COOKIE)?.value);
    if (!session || !nuvioNeedsRefresh(session)) return session ? { session, cookie: undefined } : null;
    try {
        const refreshed = await refreshNuvioSession(session);
        if (!refreshed) return { session: null, cookie: null };
        return { session: refreshed, cookie: await sealNuvioSession(refreshed) };
    } catch {
        // Nuvio is unreachable. Keep the session while the token still works.
        return { session: session.expiresAt > Date.now() ? session : null, cookie: undefined };
    }
}

// See "Matching Paths" below to learn more, this matcher is used to apply the proxy only to specific paths
export const config = {
    matcher: [
    /*
     * Match all request paths except for the ones starting with:
     * - api (API routes)
     * - _next (Next.js internals)
     * - _vercel (Vercel analytics/speed-insights scripts)
     * - robots.txt (crawlers must read it to learn they are not welcome)
     * - favicon.ico, the app icons, the manifest and public asset folders, so they never start a function
     *   (every page load fetches the icon and manifest, so a scraper paid a proxy run for each)
     * Public assets are enumerated above; a dot in a media ID must not bypass authentication.
     */
        "/((?!api|_next|_vercel|robots.txt|favicon.ico|icon0.svg|icon1.png|apple-icon.png|manifest.json|manifest.webmanifest|web-app-manifest-|logo/|flags/|images/|webgpu-player/).*)",
    ],
};
