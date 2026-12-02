/** Emit each source as soon as it settles. Closing the response also cancels
 * every upstream fetch, including when the browser replaces a search query. */
export function searchResponseStream<T>(request: Request, run: (_publish: (_event: T) => void, _signal: AbortSignal) => Promise<void>) {
    const controller = new AbortController();
    const encoder = new TextEncoder();
    let stop = () => {};
    const body = new ReadableStream<Uint8Array>({
        start(stream) {
            let closed = false;
            const close = () => {
                if (closed) return;
                closed = true;
                request.signal.removeEventListener("abort", abort);
                stream.close();
            };
            const abort = () => {
                controller.abort(request.signal.reason);
                close();
            };
            stop = () => {
                if (closed) return;
                closed = true;
                request.signal.removeEventListener("abort", abort);
                controller.abort();
            };
            if (request.signal.aborted) { abort(); return; }
            request.signal.addEventListener("abort", abort, { once: true });
            const publish = (event: T) => {
                if (!closed && !controller.signal.aborted) stream.enqueue(encoder.encode(JSON.stringify(event) + "\n"));
            };
            void run(publish, controller.signal).then(close, error => {
                if (closed) return;
                stop();
                stream.error(error);
            });
        },
        cancel() { stop(); },
    });
    return new Response(body, { headers: {
        "Content-Type": "application/x-ndjson; charset=utf-8",
        "Cache-Control": "private, no-store",
        "X-Content-Type-Options": "nosniff",
        "X-Accel-Buffering": "no",
    } });
}
