/** Keep the rail at the same vertical position while a series overview or episode
 * is replaced by another episode header. The page may become shorter during Suspense,
 * so restoring a raw scrollTop would put the selected episode offscreen. */
export function captureEpisodeRailAnchor(rail: HTMLElement) {
    const viewport = rail.closest<HTMLElement>("[data-page-scroll]");
    if (!viewport) return null;
    const offset = rail.getBoundingClientRect().top - viewport.getBoundingClientRect().top;
    let active = true;
    let restored = false;
    let observer: ResizeObserver | undefined;
    let frame: number | undefined;
    const inputEvents = ["wheel", "touchstart", "pointerdown", "keydown"] as const;

    const restore = () => {
        if (!active || !rail.isConnected || !viewport.isConnected) return;
        const current = rail.getBoundingClientRect().top - viewport.getBoundingClientRect().top;
        const delta = current - offset;
        if (Math.abs(delta) > 0.5) viewport.scrollTop += delta;
    };

    const release = () => {
        if (!active) return;
        active = false;
        observer?.disconnect();
        if (frame !== undefined) cancelAnimationFrame(frame);
        for (const event of inputEvents) window.removeEventListener(event, release, true);
    };

    // User input always wins, including while the new route is still loading.
    for (const event of inputEvents) window.addEventListener(event, release, { capture: true, passive: true });

    return {
        restoreAfterNavigation() {
            if (!active || restored) return;
            restored = true;
            restore();
            // Read again after the browser has applied scroll anchoring. Keep
            // the same rail visible when a streamed episode header changes size.
            frame = requestAnimationFrame(() => { frame = undefined; restore(); });
            if (typeof ResizeObserver !== "undefined") {
                observer = new ResizeObserver(restore);
                observer.observe(rail);
                if (rail.parentElement) observer.observe(rail.parentElement);
                const details = rail.previousElementSibling;
                if (details) observer.observe(details);
            }
        },
        release,
    };
}
