/**
 * The seek-preview fixture source. Thumbnail byte reads never reach this
 * route: the stage's fetch fixture serves or holds them. Only the player's
 * fallback <video> decoder requests it, and it stalls until the stage closes
 * so a pending thumbnail stays pending.
 */
export async function GET(request: Request) {
    if (process.env.NODE_ENV !== "development") return new Response(null, { status: 404 });
    await new Promise(resolve => request.signal.addEventListener("abort", resolve, { once: true }));
    return new Response(null, { status: 499 });
}
