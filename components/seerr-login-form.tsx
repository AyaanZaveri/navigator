"use client";

import { useId, useRef, useState, type FormEvent } from "react";
import { connectSeerr } from "@/app/actions/seerr";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/account-ui/input";
import { Label } from "@/components/account-ui/label";
import { PasswordInput } from "@/components/account-ui/password-input";
import SegmentedControl from "@/components/arc/segmented-control/segmented-control";
import { ActivityTextShimmer } from "@/components/motion-primitives/activity-text-shimmer";
import type { SeerrConnection } from "@/lib/seerr";

type Method = "account" | "key";
const METHODS = [{ value: "account", label: "Sign in" }, { value: "key", label: "API key" }];

// the jellyfin form's layout, with a choice between a seerr account and an api key
export function SeerrLoginForm({ localNetwork, onSuccess }: {
    /** True in the desktop app, where home network addresses work. */
    localNetwork: boolean;
    onSuccess: (_connection: SeerrConnection) => void;
}) {
    const id = useId();
    const pending = useRef(false);
    const [method, setMethod] = useState<Method>("account");
    const [server, setServer] = useState("");
    const [username, setUsername] = useState("");
    const [password, setPassword] = useState("");
    const [apiKey, setApiKey] = useState("");
    const [submitting, setSubmitting] = useState(false);
    const [error, setError] = useState("");
    const describedBy = (hint?: string) => [hint, error && `${id}-error`].filter(Boolean).join(" ") || undefined;

    async function submit(event: FormEvent) {
        event.preventDefault();
        if (pending.current) return;
        pending.current = true;
        setSubmitting(true);
        setError("");
        try {
            const result = await connectSeerr(method === "key"
                ? { server, method, apiKey }
                : { server, method, username: username.trim(), password });
            if (!result.success) { setError(result.error); return; }
            setPassword(""); setApiKey("");
            onSuccess(result.connection);
        } catch {
            setError("Couldn’t reach this server. Check the address and that Seerr is running.");
        } finally {
            pending.current = false;
            setSubmitting(false);
        }
    }

    const fieldProps = { className: "h-10", disabled: submitting, "aria-invalid": Boolean(error) } as const;
    return (
        <form className="flex flex-col gap-4" onSubmit={submit} aria-busy={submitting}>
            <SegmentedControl label="Connect with" value={method} fill options={METHODS}
                onValueChange={next => { setMethod(next === "key" ? "key" : "account"); setError(""); }} />
            <div className="flex flex-col gap-2">
                <Label htmlFor={`${id}-server`}>Server address</Label>
                <Input {...fieldProps} id={`${id}-server`} name="server" type="text" inputMode="url" autoComplete="url" required maxLength={2048}
                    autoCapitalize="none" autoCorrect="off" spellCheck={false}
                    placeholder={localNetwork ? "192.168.1.20:5055" : "https://requests.example.com"}
                    value={server} aria-describedby={describedBy(localNetwork ? undefined : `${id}-server-hint`)}
                    onChange={event => { setServer(event.target.value); setError(""); }} />
                {!localNetwork && <p id={`${id}-server-hint`} className="text-sm text-muted-foreground">
                    Home network addresses work in the desktop app
                </p>}
            </div>
            {method === "account" ? <>
                <div className="flex flex-col gap-2">
                    <Label htmlFor={`${id}-username`}>Username or email</Label>
                    <Input {...fieldProps} id={`${id}-username`} name="username" type="text" autoComplete="username" required maxLength={256}
                        autoCapitalize="none" autoCorrect="off" spellCheck={false}
                        placeholder="mark.scout" value={username} aria-describedby={describedBy(`${id}-account-hint`)}
                        onChange={event => { setUsername(event.target.value); setError(""); }} />
                    <p id={`${id}-account-hint`} className="text-sm text-muted-foreground">The account you use for Seerr, usually your Jellyfin one</p>
                </div>
                <div className="flex flex-col gap-2">
                    <Label htmlFor={`${id}-password`}>Password</Label>
                    {/* jellyfin allows an empty password, and seerr passes jellyfin sign-ins through */}
                    <PasswordInput {...fieldProps} id={`${id}-password`} name="password" autoComplete="current-password" maxLength={4096}
                        placeholder="••••••••" value={password} aria-describedby={describedBy()}
                        onChange={event => { setPassword(event.target.value); setError(""); }} />
                </div>
            </> : <div className="flex flex-col gap-2">
                <Label htmlFor={`${id}-key`}>API key</Label>
                <PasswordInput {...fieldProps} id={`${id}-key`} name="seerr-api-key" autoComplete="off" required maxLength={512}
                    placeholder="abc123…" value={apiKey} aria-describedby={describedBy(`${id}-key-hint`)}
                    onChange={event => { setApiKey(event.target.value); setError(""); }} />
                <p id={`${id}-key-hint`} className="text-sm text-muted-foreground">In Seerr, open Settings, General. Requests come from the key’s owner, usually the admin.</p>
            </div>}
            {error && <p id={`${id}-error`} role="alert" className="text-sm text-destructive">{error}</p>}
            <Button type="submit" size="sm" className="h-10 w-full justify-center gap-2" disabled={submitting} aria-busy={submitting || undefined}>
                {submitting ? <ActivityTextShimmer>Connecting…</ActivityTextShimmer> : "Connect"}
            </Button>
        </form>
    );
}
