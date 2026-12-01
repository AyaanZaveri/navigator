import { renderEpisodeGlass, type EpisodeGlassPixels } from "./episode-glass";

self.addEventListener("message", (event: MessageEvent<{ source: EpisodeGlassPixels; imageEnd: number }>) => {
    const glass = renderEpisodeGlass(event.data.source, event.data.imageEnd);
    const reply = { width: glass.width, height: glass.height, data: glass.data };
    self.postMessage(reply, { transfer: [glass.data.buffer] });
});
