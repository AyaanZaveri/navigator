"use client";

import { useEffect } from "react";
import { useSearchParams } from "next/navigation";
import { toast } from "sonner";
import { TmdbSetupToast } from "@/components/tmdb-setup-toast";

const states = ["before", "after", "after-signed-out"] as const;
type State = typeof states[number];
const id = "tmdb-prompt-workbench";

/** `before` is the previous sonner action layout, kept only to compare against. */
function show(state: State) {
    toast.dismiss(id);
    if (state === "before") {
        toast("Add TMDB for more discovery options", {
            id, duration: Infinity, closeButton: true,
            description: "Browse and search with Cinemeta. Connect TMDB for people search and streaming availability.",
            action: { label: "Configure TMDB", onClick: () => {} },
        });
        return;
    }
    toast.custom(() => <TmdbSetupToast
        actionLabel={state === "after" ? "Configure TMDB" : "Sign in to configure"}
        onAction={() => {}} onClose={() => toast.dismiss(id)} />, { id, duration: Infinity });
}

export default function TmdbPromptWorkbench() {
    const requested = useSearchParams().get("state");
    const state = states.find(item => item === requested) ?? "after";
    useEffect(() => { show(state); return () => { toast.dismiss(id); }; }, [state]);
    return <main className="grid min-h-dvh place-items-center p-6 text-sm text-muted-foreground">
        <p>Home screen on first launch. States: {states.join(", ")}</p>
    </main>;
}
