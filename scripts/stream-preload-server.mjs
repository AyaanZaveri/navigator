// Serves Navigator's real desktop preload cache (lib/server/desktop-video-preload.ts)
// on loopback for the stream preload benchmark. Run with
// `node scripts/stream-preload-server.mjs <port>`. It needs no npm install.
//
// GET /prepare?url=<origin>&bytes=<n>  caches the first bytes, like the app's POST.
// GET|HEAD /preload?token=<token>       what the player loads, like the app's GET.
import http from "node:http";
import { registerHooks } from "node:module";
import { Readable } from "node:stream";

// The cache module marks itself server-only. Outside Next that import is empty.
registerHooks({ resolve: (specifier, context, next) => specifier === "server-only"
    ? { url: "data:text/javascript,", shortCircuit: true } : next(specifier, context) });
const { createDesktopVideoPreload } = await import("../lib/server/desktop-video-preload.ts");

const port = Number(process.argv[2] || 18770);
const cache = createDesktopVideoPreload((url, init) => fetch(url, init));

http.createServer(async (request, response) => {
    const url = new URL(request.url || "/", `http://127.0.0.1:${port}`);
    try {
        if (url.pathname === "/prepare") {
            const started = performance.now();
            const token = await cache.prepare(url.searchParams.get("url") || "", {},
                Number(url.searchParams.get("bytes")), AbortSignal.timeout(60_000));
            response.writeHead(200, { "Content-Type": "application/json" });
            response.end(JSON.stringify({ token, ms: performance.now() - started }));
            return;
        }
        if (url.pathname === "/preload") {
            const controller = new AbortController();
            response.on("close", () => controller.abort());
            const headers = request.headers.range ? { Range: request.headers.range } : {};
            const served = await cache.serve(url.searchParams.get("token") || "",
                new Request(url, { method: request.method, headers, signal: controller.signal }));
            response.writeHead(served.status, Object.fromEntries(served.headers));
            if (!served.body || request.method === "HEAD") { response.end(); return; }
            Readable.fromWeb(served.body).on("error", () => response.destroy()).pipe(response);
            return;
        }
        response.writeHead(404).end();
    } catch (error) {
        if (!response.headersSent) response.writeHead(500);
        response.end(String(error));
    }
}).listen(port, "127.0.0.1", () => console.log(`stream preload server on ${port}`));
