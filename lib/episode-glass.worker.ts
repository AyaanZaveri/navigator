import { renderEpisodeGlass, type EpisodeGlassPixels } from "./episode-glass";

self.addEventListener("message", (event: MessageEvent<{ id?: number; source: EpisodeGlassPixels; imageEnd: number }>) => {
    const glass = renderEpisodeGlass(event.data.source, event.data.imageEnd);
    const reply = event.data.id === undefined
        ? { width: glass.width, height: glass.height, data: glass.data }
        : { id: event.data.id, width: glass.width, height: glass.height, data: glass.data };
    self.postMessage(reply, { transfer: [glass.data.buffer] });
});
