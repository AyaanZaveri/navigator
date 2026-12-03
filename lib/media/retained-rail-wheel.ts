/** WKWebView's asynchronous horizontal wheel scrolling can expose tiles
 * before they paint, even when every card and image is already ready.
 * Use the main-thread scroll path for this small retained rail only. Native
 * wheel deltas (including momentum) still determine the distance. Vertical
 * wheel events bubble to the page; zoom, keyboard and touch stay native. */
export function installRetainedRailWheel(viewport: HTMLElement) {
    const wheel = (event: WheelEvent) => {
        if (!event.cancelable || event.defaultPrevented || event.ctrlKey || event.metaKey) return;
        const shifted = event.shiftKey && !event.deltaX;
        const horizontal = shifted ? event.deltaY : event.deltaX;
        const vertical = shifted ? 0 : event.deltaY;
        if (!horizontal || Math.abs(horizontal) <= Math.abs(vertical)) return;
        if (viewport.scrollWidth <= viewport.clientWidth) return;
        const unit = event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? viewport.clientWidth : 1;
        event.preventDefault();
        // Assignment uses WebKit's programmatic scroll path; no animation,
        // scroll-linked layout, or per-frame React state.
        viewport.scrollLeft += horizontal * unit;
    };
    viewport.addEventListener("wheel", wheel, { passive: false });
    return () => viewport.removeEventListener("wheel", wheel);
}

/** The Home page has the same paint gap when returning vertically from far
 * below its retained hero and resume rail. Keep that page on the synchronous
 * scroll path as well, without taking horizontal wheels from nested rails or
 * vertical wheels from independently scrollable controls. */
export function installRetainedHomeWheel(viewport: HTMLElement) {
    const wheel = (event: WheelEvent) => {
        if (!event.cancelable || event.defaultPrevented || event.ctrlKey || event.metaKey || event.shiftKey) return;
        if (!event.deltaY || Math.abs(event.deltaY) <= Math.abs(event.deltaX)) return;
        const maximum = viewport.scrollHeight - viewport.clientHeight;
        if (maximum <= 0) return;
        // Menus and other nested vertical scrollers keep their native input.
        for (const target of event.composedPath()) {
            if (target === viewport) break;
            if (!(target instanceof HTMLElement) || target.scrollHeight <= target.clientHeight) continue;
            const overflow = viewport.ownerDocument.defaultView?.getComputedStyle(target).overflowY;
            if (overflow === "auto" || overflow === "scroll" || overflow === "overlay") return;
        }
        const unit = event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? viewport.clientHeight : 1;
        const delta = event.deltaY * unit;
        // Preserve native overscroll at either end. Geometry and image state
        // never change in a wheel handler; only the scroll position does.
        if ((delta < 0 && viewport.scrollTop <= 0) || (delta > 0 && viewport.scrollTop >= maximum)) return;
        event.preventDefault();
        viewport.scrollTop = Math.max(0, Math.min(maximum, viewport.scrollTop + delta));
    };
    viewport.addEventListener("wheel", wheel, { passive: false });
    return () => viewport.removeEventListener("wheel", wheel);
}
