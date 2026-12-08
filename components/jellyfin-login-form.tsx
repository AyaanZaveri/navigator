"use client";

import { useId, useRef, useState, type FormEvent } from "react";
import { connectJellyfin } from "@/app/actions/jellyfin";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/account-ui/input";
import { Label } from "@/components/account-ui/label";
import { PasswordInput } from "@/components/account-ui/password-input";
import { ActivityTextShimmer } from "@/components/motion-primitives/activity-text-shimmer";
import { toast } from "sonner";

// The Nuvio form's layout, with the server address Jellyfin also needs.
export function JellyfinLoginForm({ localNetwork, onSuccess }: {
    /** True in the desktop app, where home network addresses work. */
    localNetwork: boolean;
    onSuccess: () => void;
}) {
    const id = useId();
    const pending = useRef(false);
    const [server, setServer] = useState("");
    const [username, setUsername] = useState("");
    const [password, setPassword] = useState("");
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
            const result = await connectJellyfin({ server, username: username.trim(), password });
            if (!result.success) {
                setError(result.error);
                return;
            }
            setPassword("");
            toast.success("Signed in to Jellyfin");
            onSuccess();
        } catch {
            setError("Couldn’t reach this server. Check the address and that the server is on.");
        } finally {
            pending.current = false;
            setSubmitting(false);
        }
    }

    const fieldProps = { className: "h-10", disabled: submitting, "aria-invalid": Boolean(error) } as const;
    return (
        <form className="flex flex-col gap-4" onSubmit={submit} aria-busy={submitting}>
            <div className="flex flex-col gap-2">
                <Label htmlFor={`${id}-server`}>Server address</Label>
                <Input {...fieldProps} id={`${id}-server`} name="server" type="text" inputMode="url" autoComplete="url" required maxLength={2048}
                    autoCapitalize="none" autoCorrect="off" spellCheck={false}
                    placeholder={localNetwork ? "192.168.1.20:8096" : "https://jellyfin.example.com"}
                    value={server} aria-describedby={describedBy(localNetwork ? undefined : `${id}-server-hint`)}
                    onChange={event => { setServer(event.target.value); setError(""); }} />
                {!localNetwork && <p id={`${id}-server-hint`} className="text-sm text-muted-foreground">
                    Home network addresses work in the desktop app
                </p>}
            </div>
            <div className="flex flex-col gap-2">
                <Label htmlFor={`${id}-username`}>Username</Label>
                <Input {...fieldProps} id={`${id}-username`} name="username" type="text" autoComplete="username" required maxLength={256}
                    autoCapitalize="none" autoCorrect="off" spellCheck={false}
                    placeholder="mark.scout" value={username} aria-describedby={describedBy()}
                    onChange={event => { setUsername(event.target.value); setError(""); }} />
            </div>
            <div className="flex flex-col gap-2">
                <Label htmlFor={`${id}-password`}>Password</Label>
                {/* Jellyfin allows an empty password, so the field is optional. */}
                <PasswordInput {...fieldProps} id={`${id}-password`} name="password" autoComplete="current-password" maxLength={4096}
                    placeholder="••••••••" value={password} aria-describedby={describedBy()}
                    onChange={event => { setPassword(event.target.value); setError(""); }} />
            </div>
            {error && <p id={`${id}-error`} role="alert" className="text-sm text-destructive">{error}</p>}
            <Button type="submit" size="sm" className="h-10 w-full justify-center gap-2" disabled={submitting} aria-busy={submitting || undefined}>
                {submitting ? <ActivityTextShimmer>Signing in…</ActivityTextShimmer> : "Sign in"}
            </Button>
        </form>
    );
}
