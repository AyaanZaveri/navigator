"use client";

import { useEffect, useRef, useState } from "react";
import { disconnectSeerr, getSeerrConnection } from "@/app/actions/seerr";
import { AccountSheet } from "@/components/account-provider";
import { Button } from "@/components/ui/button";
import { ProviderLogo } from "@/components/provider-logo";
import { SeerrLoginForm } from "@/components/seerr-login-form";
import { ActivityTextShimmer } from "@/components/motion-primitives/activity-text-shimmer";
import { SEERR_STATUS_EVENT, type SeerrConnection } from "@/lib/seerr";
import { toast } from "sonner";
import styles from "@/app/(main)/settings/settings.module.css";

function hostOf(server: string | null) {
    try { return server ? new URL(server).host : ""; } catch { return server ?? ""; }
}

/** Connects a Seerr (Jellyseerr, Overseerr) server so title pages can request what the library lacks.
 * The form opens in the same sheet as sign-in, since it is a server sign-in too. */
export function SeerrSettings() {
    const [state, setState] = useState<SeerrConnection | null>(null);
    const [open, setOpen] = useState(false);
    const [pending, setPending] = useState(false);
    const [error, setError] = useState<string | null>(null);
    const [status, setStatus] = useState("");
    const mounted = useRef(true);
    const returnFocus = useRef<HTMLElement | null>(null);
    const disconnectButton = useRef<HTMLButtonElement | null>(null);
    const connectButton = useRef<HTMLButtonElement | null>(null);
    // the button that had focus goes away when the connection changes, so focus moves to the one that replaces it
    const moveFocus = useRef(false);
    useEffect(() => {
        if (!moveFocus.current || !state) return;
        moveFocus.current = false;
        (state.connected ? disconnectButton : connectButton).current?.focus();
    }, [state]);

    useEffect(() => {
        mounted.current = true;
        void getSeerrConnection().then(value => { if (mounted.current) setState(value); })
            .catch(() => { if (mounted.current) setError("Couldn’t load Seerr settings. Reload to try again."); });
        return () => { mounted.current = false; };
    }, []);

    function connected(connection: SeerrConnection) {
        // the dialog would return focus to the connect button, which is about to unmount
        returnFocus.current = null;
        moveFocus.current = true;
        setState(connection);
        setOpen(false);
        setError(null);
        setStatus("Seerr connected");
        toast.success("Connected to Seerr");
        window.dispatchEvent(new Event(SEERR_STATUS_EVENT));
    }

    async function disconnect() {
        setPending(true); setError(null); setStatus("");
        try {
            const result = await disconnectSeerr();
            if (!result.success) { setError(result.error); return; }
            moveFocus.current = true;
            setState(result.connection);
            setStatus("Seerr disconnected");
            window.dispatchEvent(new Event(SEERR_STATUS_EVENT));
        } catch { setError("Couldn’t disconnect Seerr. Try again."); }
        finally { setPending(false); }
    }

    return <section id="seerr" aria-labelledby="seerr-settings-title" className={styles.section} aria-busy={!state || pending}>
        <h2 id="seerr-settings-title">Requests</h2>
        {!state?.connected && <p className={styles.description}>Request movies and shows your server doesn’t have</p>}
        {state?.connected ? <div className="flex min-w-0 flex-col items-start gap-4">
            <div className="flex min-w-0 max-w-full items-center gap-3">
                <ProviderLogo provider="seerr" className="size-7" />
                <span className="flex min-w-0 flex-col text-sm">
                    <span className="truncate font-medium" title={state.userName ?? undefined}>{state.userName ?? "Seerr"}</span>
                    <span className="truncate text-[.8125rem] text-muted-foreground" title={state.server ?? undefined}>
                        {state.method === "key" ? "API key" : "Signed in"} · {hostOf(state.server)}
                    </span>
                </span>
            </div>
            <Button ref={disconnectButton} type="button" variant="outline" size="sm" disabled={pending} aria-busy={pending || undefined} onClick={() => void disconnect()}>
                {pending ? <ActivityTextShimmer>Disconnecting…</ActivityTextShimmer> : "Disconnect"}
            </Button>
        </div> : <div className="flex flex-wrap items-center gap-1">
            <Button ref={connectButton} type="button" variant="outline" size="sm" disabled={!state}
                onClick={event => { returnFocus.current = event.currentTarget; setError(null); setOpen(true); }}>
                <ProviderLogo provider="seerr" />
                Connect Seerr
            </Button>
        </div>}
        {error && <p role="alert" className="text-sm text-destructive">{error}</p>}
        <p role="status" className="sr-only">{status}</p>
        <AccountSheet open={open} onOpenChange={setOpen} finalFocus={returnFocus}
            title={<span className="inline-flex items-center gap-2"><ProviderLogo provider="seerr" className="size-5" />Connect Seerr</span>}
            description="Sign in to Seerr, Jellyseerr or Overseerr to request titles from their pages and see how each request is going.">
            <SeerrLoginForm localNetwork={state?.localNetwork ?? false} onSuccess={connected} />
        </AccountSheet>
    </section>;
}
