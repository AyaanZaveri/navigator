import type { SearchCatalogSection } from "@/types/stremio";
import type { SearchInitialEvent } from "@/lib/search-presentation";

async function readSearchStream<T>(path: string, query: string, onEvent: (_event: T) => void, signal: AbortSignal): Promise<void> {
    const response = await fetch(`${path}?${new URLSearchParams({ q: query })}`, { signal, cache: "no-store" });
    if (!response.ok) {
        const data = await response.json().catch(() => ({})) as { error?: string };
        throw new Error(data.error || "Search is unavailable");
    }
    if (!response.body) throw new Error("Search is unavailable");
    const reader = response.body.getReader();
    const decoder = new TextDecoder();
    let pending = "";
    const cancel = () => { void reader.cancel().catch(() => {}); };
    signal.addEventListener("abort", cancel, { once: true });
    const publish = (line: string) => {
        if (!line.trim()) return;
        const message = JSON.parse(line) as T;
        signal.throwIfAborted();
        onEvent(message);
    };
    try {
        signal.throwIfAborted();
        while (true) {
            const { value, done } = await reader.read();
            signal.throwIfAborted();
            pending += decoder.decode(value, { stream: !done });
            let newline: number;
            while ((newline = pending.indexOf("\n")) !== -1) {
                publish(pending.slice(0, newline));
                pending = pending.slice(newline + 1);
            }
            if (done) { publish(pending); return; }
        }
    } catch (error) {
        await reader.cancel().catch(() => {});
        throw error;
    } finally {
        signal.removeEventListener("abort", cancel);
        reader.releaseLock();
    }
}

export function fetchSearchSuggestions(query: string, onSections: (_sections: SearchCatalogSection[]) => void, signal: AbortSignal) {
    return readSearchStream<{ sections?: SearchCatalogSection[]; error?: string }>("/api/search/suggestions", query, message => {
        if (message.error) throw new Error(message.error);
        if (Array.isArray(message.sections)) onSections(message.sections);
    }, signal);
}

export function fetchInitialSearchResults(query: string, onEvent: (_event: SearchInitialEvent) => void, signal: AbortSignal) {
    return readSearchStream<SearchInitialEvent>("/api/search/results/stream", query, onEvent, signal);
}
