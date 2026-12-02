/** WKWebView's asynchronous horizontal wheel scrolling can expose tiles
 * before they paint, even when every card and image is already ready.
 * Use the main-thread scroll path for this small retained rail only. Native
 * wheel deltas (including momentum) still determine the distance; vertical
 * scrolling, zoom, keyboard, touch, and browser scrolling are unchanged. */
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
