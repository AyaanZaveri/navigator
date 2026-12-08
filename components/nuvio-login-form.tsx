"use client";

import { useId, useRef, useState, type FormEvent } from "react";
import { signInToNuvio } from "@/app/actions/accounts";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/account-ui/input";
import { Label } from "@/components/account-ui/label";
import { ActivityTextShimmer } from "@/components/motion-primitives/activity-text-shimmer";
import { toast } from "sonner";

// The email and password part of LoginForm, for a Nuvio account.
export function NuvioLoginForm({ onSuccess }: { onSuccess: () => void }) {
    const id = useId();
    const pending = useRef(false);
    const [email, setEmail] = useState("");
    const [password, setPassword] = useState("");
    const [submitting, setSubmitting] = useState(false);
    const [error, setError] = useState("");

    async function submit(event: FormEvent) {
        event.preventDefault();
        if (pending.current) return;
        pending.current = true;
        setSubmitting(true);
        setError("");
        try {
            const result = await signInToNuvio(email.trim(), password);
            if (result.error) {
                setError(result.error);
                return;
            }
            setPassword("");
            toast.success("Signed in to Nuvio");
            onSuccess();
        } catch {
            setError("Couldn’t reach Nuvio. Try again.");
        } finally {
            pending.current = false;
            setSubmitting(false);
        }
    }

    return (
        <div className="flex flex-col gap-5">
            <form className="flex flex-col gap-4" onSubmit={submit} aria-busy={submitting}>
                <div className="flex flex-col gap-2">
                    <Label htmlFor={`${id}-email`}>Email</Label>
                    <Input id={`${id}-email`} className="h-10" type="email" autoComplete="username" required maxLength={320}
                        value={email} disabled={submitting} placeholder="you@example.com"
                        aria-invalid={Boolean(error)} aria-describedby={error ? `${id}-error` : undefined}
                        onChange={event => { setEmail(event.target.value); setError(""); }} />
                </div>
                <div className="flex flex-col gap-2">
                    <Label htmlFor={`${id}-password`}>Password</Label>
                    <Input id={`${id}-password`} className="h-10" type="password" autoComplete="current-password" required maxLength={4096}
                        value={password} disabled={submitting} placeholder="Password"
                        aria-invalid={Boolean(error)} aria-describedby={error ? `${id}-error` : undefined}
                        onChange={event => { setPassword(event.target.value); setError(""); }} />
                </div>
                {error && <p id={`${id}-error`} role="alert" className="text-sm text-destructive">{error}</p>}
                <Button type="submit" size="sm" className="h-10 w-full justify-center gap-2" disabled={submitting} aria-busy={submitting || undefined}>
                    {submitting ? <ActivityTextShimmer>Signing in…</ActivityTextShimmer> : "Sign in"}
                </Button>
            </form>
            <p className="text-center text-sm text-muted-foreground">
                {"Don’t have an account?"}{" "}
                <a draggable={false} href="https://nuvio.tv" target="_blank" rel="noreferrer" className="font-medium text-foreground underline decoration-foreground/30 underline-offset-4 transition-[text-decoration-color] duration-150 hover:decoration-foreground">Sign up</a>
            </p>
        </div>
    );
}
