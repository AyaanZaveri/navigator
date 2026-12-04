// Remembers the header search when a suggestion opens a title, so Back can
// reopen the same results instead of leaving the person with an empty field.
export interface SearchReturn<T> {
    /** The page (path and query string) the suggestion was chosen on. */
    from: string;
    query: string;
    suggestions: T[];
}

let pending: SearchReturn<unknown> | null = null;

export function rememberSearchReturn<T>(entry: SearchReturn<T>) {
    pending = entry.query.trim() ? entry : null;
}

/**
 * Call on every page change. Returns the saved search only when history
 * navigation lands back on the page it was chosen on. Arriving there through
 * a new navigation, such as the logo link, discards it.
 */
export function takeSearchReturn<T>(href: string, poppedHistory: boolean): SearchReturn<T> | null {
    if (!pending || pending.from !== href) return null;
    const entry = pending as SearchReturn<T>;
    pending = null;
    return poppedHistory ? entry : null;
}
