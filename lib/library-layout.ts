"use client";

import { useCallback, useSyncExternalStore } from "react";

/** How a library grid shows its titles. The Swift and Kotlin apps offer the same choice. */
export type LibraryLayout = "posters" | "landscape";

const listeners = new Set<() => void>();
// Holds choices when storage is unavailable, so they last until the page reloads.
const memory = new Map<string, LibraryLayout>();

function storageKey(library: string) {
    return `navigator:library-layout:${library}`;
}

function read(library: string): LibraryLayout {
    let stored: string | null = null;
    try { stored = localStorage.getItem(storageKey(library)); } catch { /* Use the session choice below. */ }
    if (stored) return stored === "landscape" ? "landscape" : "posters";
    return memory.get(library) ?? "posters";
}

function subscribe(listener: () => void) {
    listeners.add(listener);
    window.addEventListener("storage", listener);
    return () => {
        listeners.delete(listener);
        window.removeEventListener("storage", listener);
    };
}

/** The saved view for one library. The server renders posters, which is also the default. */
export function useLibraryLayout(library: string): [LibraryLayout, (_layout: LibraryLayout) => void] {
    const layout = useSyncExternalStore(subscribe, () => read(library), (): LibraryLayout => "posters");
    const setLayout = useCallback((next: LibraryLayout) => {
        memory.set(library, next);
        try { localStorage.setItem(storageKey(library), next); } catch { /* The session choice above still applies. */ }
        listeners.forEach(listener => listener());
    }, [library]);
    return [layout, setLayout];
}
