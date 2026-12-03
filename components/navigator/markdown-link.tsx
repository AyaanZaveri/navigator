"use client";

import type { ComponentProps } from "react";
import { useRouter } from "next/navigation";
import { defaultComponents } from "streamdown";
import { useSetAtom } from "jotai";
import { isAIAskOpenAtom } from "@/lib/atoms";

function internalPath(href: string | undefined, origin: string): string | undefined {
    // Never reinterpret protocol-relative links or other URL schemes as app paths.
    if (!href || !(href.startsWith("/") && !href.startsWith("//") || /^https?:\/\//i.test(href))) return;
    try {
        const url = new URL(href, origin);
        if (url.origin !== origin || url.username || url.password || url.pathname.startsWith("//")) return;
        return `${url.pathname}${url.search}${url.hash}`;
    } catch { /* Keep malformed links under Streamdown's normal handling. */ }
}

/** Streamdown opens citations in a new window by default. App destinations
 * are different: route them in place, just like Navigator's result cards. */
export function NavigatorMarkdownLink({ href, onClick, ...props }: ComponentProps<typeof defaultComponents.a>) {
    const router = useRouter();
    const close = useSetAtom(isAIAskOpenAtom);
    const relative = href?.startsWith("/") && internalPath(href, "https://navigator.invalid");
    return <defaultComponents.a {...props} href={href} draggable={false}
        {...(relative ? { target: "_self" } : {})}
        onClick={event => {
            onClick?.(event);
            if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
            const path = internalPath(href, window.location.origin);
            if (!path) return;
            event.preventDefault();
            router.push(path);
            close(false);
        }} />;
}
