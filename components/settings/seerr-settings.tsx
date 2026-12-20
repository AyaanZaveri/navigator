"use client";

import { useEffect, useId, useRef, useState, type FormEvent } from "react";
import { connectSeerr, disconnectSeerr, getSeerrConnection } from "@/app/actions/seerr";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/account-ui/input";
import { Label } from "@/components/account-ui/label";
import { PasswordInput } from "@/components/account-ui/password-input";
import { ActivityTextShimmer } from "@/components/motion-primitives/activity-text-shimmer";
import { SEERR_STATUS_EVENT, type SeerrConnection } from "@/lib/seerr";
import styles from "@/app/(main)/settings/settings.module.css";

function hostOf(server: string | null) {
    try { return server ? new URL(server).host : ""; } catch { return server ?? ""; }
}

/** Connects a Seerr (Jellyseerr, Overseerr) server so title pages can request what the library lacks.
 * The Jellyfin sign-in is the default because Seerr then files requests under the person's own name. */
export function SeerrSettings() {
    const id = useId();
    const [state, setState] = useState<SeerrConnection | null>(null);
    const [method, setMethod] = useState<"account" | "key">("account");
    const [server, setServer] = useState("");
    const [username, setUsername] = useState("");
    const [password, setPassword] = useState("");
    const [apiKey, setApiKey] = useState("");
    const [pending, setPending] = useState<"connect" | "disconnect" | null>(null);
    const [error, setError] = useState<string | null>(null);
    const [status, setStatus] = useState("");
    const mounted = useRef(true);

    useEffect(() => {
        mounted.current = true;
        void getSeerrConnection().then(value => { if (mounted.current) setState(value); })
            .catch(() => { if (mounted.current) setError("Couldn’t load Seerr settings. Reload to try again."); });
        return () => { mounted.current = false; };
    }, []);

    async function connect(event: FormEvent) {
        event.preventDefault();
        if (pending) return;
        setPending("connect"); setError(null); setStatus("");
        try {
            const result = await connectSeerr(method === "key"
                ? { server, method, apiKey }
                : { server, method, username: username.trim(), password });
            if (!result.success) { setError(result.error); return; }
            setState(result.connection);
            setPassword(""); setApiKey("");
            setStatus("Seerr connected");
            window.dispatchEvent(new Event(SEERR_STATUS_EVENT));
        } catch { setError("Couldn’t reach this server. Check the address and that Seerr is running."); }
        finally { setPending(null); }
    }

    async function disconnect() {
        setPending("disconnect"); setError(null); setStatus("");
        try {
            const result = await disconnectSeerr();
            if (!result.success) { setError(result.error); return; }
            setState(result.connection);
            setStatus("Seerr disconnected");
            window.dispatchEvent(new Event(SEERR_STATUS_EVENT));
        } catch { setError("Couldn’t disconnect Seerr. Try again."); }
        finally { setPending(null); }
    }

    const fieldProps = { className: "h-10", disabled: !state || !!pending, "aria-invalid": Boolean(error) } as const;
    const describedBy = (hint?: string) => [hint, error && `${id}-error`].filter(Boolean).join(" ") || undefined;
    return <section id="seerr" aria-labelledby="seerr-settings-title" className={styles.section} aria-busy={!state || !!pending}>
        <h2 id="seerr-settings-title">Requests</h2>
        {!state?.connected && <p className={styles.description}>Connect Seerr, Jellyseerr or Overseerr to request movies and shows that aren’t on your server</p>}
        {state?.connected ? <div className="flex min-w-0 flex-col items-start gap-4">
            <span className="flex min-w-0 max-w-full flex-col text-sm">
                <span className="truncate font-medium" title={state.userName ?? undefined}>{state.userName ?? "Seerr"}</span>
                <span className="truncate text-[.8125rem] text-muted-foreground" title={state.server ?? undefined}>
                    {state.method === "key" ? "Connected with an API key" : "Signed in"} · {hostOf(state.server)}
                </span>
            </span>
            <Button type="button" variant="outline" size="sm" disabled={!!pending} aria-busy={pending === "disconnect" || undefined} onClick={() => void disconnect()}>
                {pending === "disconnect" ? <ActivityTextShimmer>Disconnecting…</ActivityTextShimmer> : "Disconnect"}
            </Button>
        </div> : <form className="flex max-w-md flex-col gap-4" onSubmit={connect} aria-busy={!!pending}>
            <div className="flex flex-col gap-2">
                <Label htmlFor={`${id}-server`}>Server address</Label>
                <Input {...fieldProps} id={`${id}-server`} name="server" type="text" inputMode="url" autoComplete="url" required maxLength={2048}
                    autoCapitalize="none" autoCorrect="off" spellCheck={false}
                    placeholder={state?.localNetwork ? "192.168.1.20:5055" : "https://requests.example.com"}
                    value={server} aria-describedby={describedBy(state && !state.localNetwork ? `${id}-server-hint` : undefined)}
                    onChange={event => { setServer(event.target.value); setError(null); }} />
                {state && !state.localNetwork && <p id={`${id}-server-hint`} className="text-sm text-muted-foreground">
                    Home network addresses work in the desktop app
                </p>}
            </div>
            {method === "account" ? <>
                <div className="flex flex-col gap-2">
                    <Label htmlFor={`${id}-username`}>Username or email</Label>
                    <Input {...fieldProps} id={`${id}-username`} name="username" type="text" autoComplete="username" required maxLength={256}
                        autoCapitalize="none" autoCorrect="off" spellCheck={false}
                        placeholder="mark.scout" value={username} aria-describedby={describedBy(`${id}-account-hint`)}
                        onChange={event => { setUsername(event.target.value); setError(null); }} />
                    <p id={`${id}-account-hint`} className="text-sm text-muted-foreground">Use the account you sign in to Seerr with, usually your Jellyfin one</p>
                </div>
                <div className="flex flex-col gap-2">
                    <Label htmlFor={`${id}-password`}>Password</Label>
                    <PasswordInput {...fieldProps} id={`${id}-password`} name="password" autoComplete="current-password" maxLength={4096}
                        placeholder="••••••••" value={password} aria-describedby={describedBy()}
                        onChange={event => { setPassword(event.target.value); setError(null); }} />
                </div>
            </> : <div className="flex flex-col gap-2">
                <Label htmlFor={`${id}-key`}>API key</Label>
                <PasswordInput {...fieldProps} id={`${id}-key`} name="seerr-api-key" autoComplete="off" required maxLength={512}
                    placeholder="abc123…" value={apiKey} aria-describedby={describedBy(`${id}-key-hint`)}
                    onChange={event => { setApiKey(event.target.value); setError(null); }} />
                <p id={`${id}-key-hint`} className="text-sm text-muted-foreground">Find it in Seerr under Settings, General. Requests then come from the key’s owner, usually the admin.</p>
            </div>}
            {error && <p id={`${id}-error`} role="alert" className="text-sm text-destructive">{error}</p>}
            <div className="flex flex-wrap items-center gap-1">
                <Button type="submit" variant="outline" size="sm" disabled={!state || !!pending} aria-busy={pending === "connect" || undefined}>
                    {pending === "connect" ? <ActivityTextShimmer>Connecting…</ActivityTextShimmer> : "Connect Seerr"}
                </Button>
                <Button type="button" variant="ghost" size="sm" disabled={!state || !!pending}
                    onClick={() => { setMethod(method === "account" ? "key" : "account"); setError(null); }}>
                    {method === "account" ? "Use an API key" : "Sign in instead"}
                </Button>
            </div>
        </form>}
        {state?.connected && error && <p role="alert" className="text-sm text-destructive">{error}</p>}
        <p role="status" className="sr-only">{status}</p>
    </section>;
}
