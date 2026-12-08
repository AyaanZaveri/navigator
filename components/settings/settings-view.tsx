"use client";
import { useStreamQueries } from "@/components/stream-query-provider";

import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ComponentType, type ReactNode } from "react";
import { Cerebras, Claude, Gemini, Groq, Ollama, OpenAI, OpenRouter } from "@lobehub/icons";
import { ArrowUpRight, Check, Copy, Eye, EyeOff, Hexagon, KeyRound, Link2, Loader2, UserRound } from "lucide-react";
import Image from "next/image";
import { OpenCodeIcon } from "@/components/opencode-icon";
import { useProviderModels } from "./use-provider-models";
import { ModelIcon } from "@/components/model-icon";
import { Switch } from "@/components/arc/switch/switch";
import { Select } from "@/components/arc/select/select";
import { ActivityTextShimmer } from "@/components/motion-primitives/activity-text-shimmer";
import { Combobox } from "@/components/arc/combobox/combobox";
import {
    InputGroup,
    InputGroupAddon,
    InputGroupButton,
    InputGroupInput,
} from "@/components/ui/input-group";
import {
    Field,
    FieldContent,
    FieldDescription,
    FieldError,
    FieldGroup,
    FieldLabel,
    FieldTitle,
} from "@/components/ui/field";
import {
    type AIProvider,
    CerebrasReasoningEffort,
    OpenRouterReasoningEffort,
    useSettings,
} from "@/contexts/settings-context";
import { isSmallModelProvider, latestSmallModel, OPENAI_DEFAULT_BASE_URL, type ModelsDevModel } from "@/lib/models-dev";
import { Button } from "@/components/ui/button";
import { Separator } from "@/components/ui/separator";
import { getArtworkSettings, saveArtworkToken, removeArtworkToken, saveMetadataProvider, savePreferAddonMetadata, type ArtworkSettingsState } from "@/app/actions/artwork-settings";
import { getMDBListSettings, saveMDBListKey, removeMDBListKey, type MDBListSettingsState } from "@/app/actions/mdblist-settings";
import { disconnectTorbox, finishTorboxSignIn, getTorboxStatus, saveTorboxKey, startTorboxSignIn, type TorboxSignIn, type TorboxStatus } from "@/app/actions/torbox";
import { resetTorboxStreams } from "@/lib/media/torbox-streams";
import { connectJellyfin, disconnectJellyfin, getJellyfinStatus, type JellyfinStatus } from "@/app/actions/jellyfin";
import { continueWatchingKey } from "@/lib/media/continue-watching-query";
import { invalidateSeriesSeasons } from "@/lib/media/series-season";
import { AppUpdates } from "./app-updates";
import { AccountSettings } from "./account-settings";
import { ProviderLogo } from "@/components/provider-logo";
import type { AccountOverview } from "@/app/actions/accounts";
import { PlaybackSettings } from "@/components/playback-settings";
import { PlaybackLanguageSettings } from "@/components/playback-language-settings";
import { SubtitleSettings } from "@/components/subtitle-settings";
import { TinyFishIcon } from "@/components/icons/tinyfish";
import { getWebSearchSettings, saveWebSearchKey, removeWebSearchKey, setWebSearchEnabled } from "@/app/actions/web-search-settings";
import { useConnectionCredential } from "@/components/settings/use-connection-credential";
import { useChatGPTConnection } from "./use-chatgpt-connection";
import { CHATGPT_USAGE_URL } from "@/lib/chatgpt-provider";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { CONNECTION_CREDENTIALS_EVENT } from "@/lib/browser-connection-credentials";
import { createOptimisticToggle } from "@/lib/optimistic-toggle";
import type { SettingsCategory } from "@/lib/settings-navigation";
import styles from "@/app/(main)/settings/settings.module.css";
import externalLink from "@/components/external-link-reveal.module.css";
import copyIcons from "@/components/addon-preview.module.css";

// Configuration fields are not sign-in credentials. Keep browser history and
// password managers out of these controls, including model search inputs.
const SETTINGS_INPUT_ATTRIBUTES = {
    autoComplete: "off",
    autoCorrect: "off",
    autoCapitalize: "none",
    spellCheck: false,
    "data-1p-ignore": true,
    "data-lpignore": "true",
    "data-bwignore": true,
    "data-form-type": "other",
} as const;

const PROVIDERS: Array<{ value: AIProvider; name: string; icon: ComponentType<{ className?: string }>; modelsUrl: string }> = [
    { value: "openai", name: "OpenAI", icon: OpenAI, modelsUrl: "https://developers.openai.com/api/docs/models" },
    { value: "anthropic", name: "Anthropic", icon: Claude, modelsUrl: "https://platform.claude.com/docs/en/models/overview" },
    { value: "gemini", name: "Gemini", icon: Gemini, modelsUrl: "https://aistudio.google.com/docs/models" },
    { value: "ollama", name: "Ollama", icon: Ollama, modelsUrl: "https://ollama.com/search?c=tools" },
    { value: "groq", name: "Groq", icon: Groq, modelsUrl: "https://console.groq.com/docs/models" },
    { value: "openrouter", name: "OpenRouter", icon: OpenRouter, modelsUrl: "https://openrouter.ai/models" },
    { value: "cerebras", name: "Cerebras", icon: Cerebras, modelsUrl: "https://inference-docs.cerebras.ai/models/overview" },
    { value: "opencode", name: "OpenCode Go", icon: OpenCodeIcon, modelsUrl: "https://opencode.ai/docs/console/go/" },
];

type ModelOption = ModelsDevModel;

type SettingsInputProps = {
    id: string;
    label: string;
    value: string;
    onValueChange: (_value: string) => void;
    placeholder?: string;
    description?: ReactNode;
    type?: "text" | "url";
};

function SettingsInput({ id, label, value, onValueChange, placeholder, description, type = "text" }: SettingsInputProps) {
    return (
        <Field>
            <FieldLabel htmlFor={id}>{label}</FieldLabel>
            <InputGroup className={styles.apiKeyInput}>
                <InputGroupInput
                    {...SETTINGS_INPUT_ATTRIBUTES}
                    id={id}
                    type={type}
                    value={value}
                    onChange={(event) => onValueChange(event.target.value)}
                    placeholder={placeholder}
                    aria-describedby={description ? `${id}-description` : undefined}
                />
                <InputGroupAddon align="inline-start">
                    {type === "url" ? <Link2 aria-hidden="true" /> : <Hexagon aria-hidden="true" />}
                </InputGroupAddon>
            </InputGroup>
            {description && <FieldDescription id={`${id}-description`}>{description}</FieldDescription>}
        </Field>
    );
}

function ApiKeyInput({ id, value, onValueChange, keyUrl, label = "API key", placeholder = "abc123…", description, keyLinkLabel = "Get an API key", error, disabled, icon, action, labelAction }: {
    id: string;
    value: string;
    onValueChange: (_value: string) => void;
    keyUrl?: string;
    label?: string;
    placeholder?: string;
    description?: ReactNode;
    keyLinkLabel?: string;
    error?: string | null;
    disabled?: boolean;
    icon?: ReactNode;
    /** A button inside the field, before the show button. */
    action?: ReactNode;
    /** Replaces the key link beside the label. */
    labelAction?: ReactNode;
}) {
    const [visible, setVisible] = useState(false);

    return (
        <Field data-invalid={!!error || undefined} data-disabled={disabled || undefined}>
            <div className="flex flex-wrap items-center justify-between gap-x-3 gap-y-1">
                <FieldLabel htmlFor={id}>{label}</FieldLabel>
                {labelAction ?? (keyUrl && (
                    <a draggable={false}
                        href={keyUrl}
                        target="_blank"
                        rel="noopener noreferrer"
                        className={`${styles.keyLink} min-w-0`}
                    >
                        {keyLinkLabel}
                    </a>
                ))}
            </div>
            <InputGroup className={styles.apiKeyInput}>
                <InputGroupInput
                    {...SETTINGS_INPUT_ATTRIBUTES}
                    id={id}
                    type={visible ? "text" : "password"}
                    value={value}
                    placeholder={placeholder}
                    onChange={(event) => onValueChange(event.target.value)}
                    aria-describedby={[description && `${id}-description`, error && `${id}-error`].filter(Boolean).join(" ") || undefined}
                    aria-invalid={!!error || undefined}
                    disabled={disabled}
                    autoComplete="new-password"
                />
                <InputGroupAddon align="inline-start">
                    {icon || <KeyRound aria-hidden="true" />}
                </InputGroupAddon>
                <InputGroupAddon align="inline-end">
                    {action}
                    <InputGroupButton
                        size="icon-xs"
                        type="button"
                        disabled={disabled}
                        aria-label={`${visible ? "Hide" : "Show"} ${label.toLowerCase()}`}
                        aria-controls={id}
                        aria-pressed={visible}
                        onClick={() => setVisible((current) => !current)}
                    >
                        {visible ? <EyeOff aria-hidden="true" /> : <Eye aria-hidden="true" />}
                    </InputGroupButton>
                </InputGroupAddon>
            </InputGroup>
            {description && <FieldDescription id={`${id}-description`}>
                {description}
            </FieldDescription>}
            {error && <FieldError id={`${id}-error`}>{error}</FieldError>}
        </Field>
    );
}

function MDBListIcon() {
    // eslint-disable-next-line @next/next/no-img-element
    return <img src="/logo/mdblist.png" alt="" aria-hidden="true" width={16} height={16} className="size-4 shrink-0 rounded-[4px]" />;
}

/** The Rotten Tomatoes name with its mark, for text that names the source. */
function RottenTomatoes() {
    return <span className="whitespace-nowrap">
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img src="/logo/tomatometer-fresh.svg" alt="" aria-hidden="true" width={12} height={12} className="mr-1 inline-block size-3 align-[-0.1em]" />
        Rotten Tomatoes
    </span>;
}

/** Saves the key from inside its field. It shows only when the text changed. */
function SaveKeyButton({ pending, disabled }: { pending: boolean; disabled?: boolean }) {
    return <InputGroupButton type="submit" variant="secondary" size="xs" className="rounded-[8px] font-medium" disabled={disabled || pending} aria-busy={pending || undefined}>
        {pending ? <ActivityTextShimmer>Checking…</ActivityTextShimmer> : "Save"}
    </InputGroupButton>;
}

/** Sits beside the field label in place of the key link once a key is saved. */
function RemoveKeyButton({ pending, disabled, onClick, label = "Remove key" }: { pending: boolean; disabled?: boolean; onClick: () => void; label?: string }) {
    return <button type="button" className={`${styles.keyLink} min-w-0 disabled:opacity-60`} disabled={disabled || pending}
        aria-busy={pending || undefined} onClick={onClick}>
        {pending ? <ActivityTextShimmer>Removing…</ActivityTextShimmer> : label}
    </button>;
}

function WebSearchSettings({ variant }: { variant: "preference" | "connection" }) {
    const [state, setState] = useState<Awaited<ReturnType<typeof getWebSearchSettings>>>({ configured: false, personal: false, enabled: true });
    const { value: key, changed, setValue: setKey, persist: persistKey } = useConnectionCredential("tinyfish");
    const [loading, setLoading] = useState(true);
    const [pending, setPending] = useState<"save" | "remove" | null>(null);
    const [error, setError] = useState<string | null>(null);
    const [status, setStatus] = useState("");
    const stateRef = useRef(state);
    const toggleQueue = useRef<ReturnType<typeof createOptimisticToggle> | null>(null);
    const loadVersion = useRef(0);
    useEffect(() => {
        const queue = createOptimisticToggle({
            read: () => stateRef.current.enabled,
            update: enabled => {
                stateRef.current = { ...stateRef.current, enabled };
                setState(previous => ({ ...previous, enabled }));
            },
            save: async enabled => {
                const result = await setWebSearchEnabled(enabled);
                if (!result.success) throw new Error(result.error);
                return result.enabled;
            },
            failed: error => setError(error instanceof Error ? error.message : "Couldn’t update web search. Try again."),
        });
        toggleQueue.current = queue;
        return () => { queue.dispose(); toggleQueue.current = null; };
    }, []);
    useEffect(() => {
        let active = true;
        const load = () => {
            const version = ++loadVersion.current;
            const wasPending = toggleQueue.current?.isPending();
            return getWebSearchSettings().then(value => {
                if (active && version === loadVersion.current && !wasPending && !toggleQueue.current?.isPending()) {
                    stateRef.current = value;
                    setState(value);
                }
            })
                .catch(() => { if (active && version === loadVersion.current && !wasPending && !toggleQueue.current?.isPending()) setError("Couldn’t load web search settings. Reload to try again."); })
                .finally(() => { if (active) setLoading(false); });
        };
        void load();
        window.addEventListener(CONNECTION_CREDENTIALS_EVENT, load);
        return () => { active = false; window.removeEventListener(CONNECTION_CREDENTIALS_EVENT, load); };
    }, []);
    async function update(operation: "save" | "remove") {
        setPending(operation); setError(null); setStatus("");
        try {
            const result = operation === "save" ? await saveWebSearchKey(key) : await removeWebSearchKey();
            if (!result.success) { setError(result.error); return; }
            stateRef.current = { configured: result.configured, personal: result.personal, enabled: result.enabled };
            setState(stateRef.current);
            if (operation === "save") persistKey(key.trim());
            if (operation === "remove") persistKey("");
            setStatus(operation === "save" ? "Key saved" : operation === "remove" ? "Key removed" : "");
        } catch { setError("Couldn’t update web search. Try again."); }
        finally { setPending(null); }
    }
    return <section aria-label={variant === "connection" ? "TinyFish connection" : "Web search"} className={styles.section}>
        <h2>Web search</h2>
        <div className={`flex min-w-0 flex-col ${variant === "preference" ? "gap-2" : "gap-4"}`}>
            {variant === "preference" && <Field orientation="horizontal">
                <FieldContent><FieldLabel htmlFor="tinyfish-web-search"><TinyFishIcon size={16} className="shrink-0" />Use TinyFish web search</FieldLabel></FieldContent>
                <Switch id="tinyfish-web-search" checked={state.enabled && state.configured} disabled={loading || !!pending || !state.configured}
                    onCheckedChange={enabled => {
                        loadVersion.current++;
                        setError(null);
                        toggleQueue.current?.set(enabled);
                    }} />
            </Field>}
            {variant === "preference" && error && <p role="alert" className="text-sm text-destructive">{error}</p>}
            {variant === "connection" && <form autoComplete="off" data-form-type="other" className="min-w-0" aria-busy={loading || !!pending} onSubmit={event => { event.preventDefault(); if (!pending && changed) void update("save"); }}>
                <ApiKeyInput id="tinyfish-api-key" label="TinyFish API key" value={key} icon={<TinyFishIcon />}
                    onValueChange={value => { setKey(value); setError(null); setStatus(""); }} keyUrl="https://agent.tinyfish.ai/api-keys" keyLinkLabel="Get a TinyFish key"
                    action={changed && <SaveKeyButton pending={pending === "save"} disabled={loading || !!pending} />}
                    labelAction={state.personal && !changed ? <RemoveKeyButton pending={pending === "remove"} disabled={loading} onClick={() => void update("remove")} /> : undefined}
                    disabled={loading || !!pending} error={error} />
            </form>}
            <p role="status" className={styles.feedback}>{status}</p>
        </div>
    </section>;
}

function MDBListSettings() {
    const queries = useStreamQueries();
    const [state, setState] = useState<MDBListSettingsState>({ configured: false, personal: false });
    const { value: key, changed, setValue: setKey, persist: persistKey } = useConnectionCredential("mdblist");
    const [loading, setLoading] = useState(true);
    const [pending, setPending] = useState<"save" | "remove" | null>(null);
    const [error, setError] = useState<string | null>(null);
    const [status, setStatus] = useState("");
    const readVersion = useRef(0);
    useEffect(() => {
        let active = true;
        const load = () => {
            const version = ++readVersion.current;
            void getMDBListSettings().then(value => {
                if (active && readVersion.current === version) setState(value);
            }).catch(() => {
                if (active && readVersion.current === version) setError("Couldn’t load MDBList settings. Reload to try again.");
            }).finally(() => { if (active) setLoading(false); });
        };
        load();
        window.addEventListener(CONNECTION_CREDENTIALS_EVENT, load);
        return () => { active = false; window.removeEventListener(CONNECTION_CREDENTIALS_EVENT, load); };
    }, []);

    async function update(operation: "save" | "remove") {
        readVersion.current++;
        setPending(operation);
        setError(null);
        setStatus("");
        try {
            const result = operation === "save" ? await saveMDBListKey(key) : await removeMDBListKey();
            if (!result.success) { setError(result.error); return; }
            setState(result);
            persistKey(operation === "save" ? key.trim() : "");
            queries?.metadata.invalidate();
            setStatus(operation === "save" ? "Key saved" : "Key removed");
        } catch {
            setError("Couldn’t update MDBList. Check your connection and try again.");
        } finally {
            setPending(null);
        }
    }

    return <section id="mdblist" aria-labelledby="mdblist-settings-title" className={styles.section}>
        <h2 id="mdblist-settings-title">Review scores</h2>
        <form autoComplete="off" data-form-type="other" className="min-w-0" aria-busy={loading || !!pending}
            onSubmit={event => { event.preventDefault(); if (!loading && !pending && changed) void update("save"); }}>
            <FieldGroup className="gap-2">
                <ApiKeyInput id="mdblist-api-key" label="MDBList API key" value={key} icon={<MDBListIcon />}
                    onValueChange={value => { setKey(value); setError(null); setStatus(""); }}
                    keyUrl="https://mdblist.com/preferences/#api" keyLinkLabel="Get an MDBList key"
                    description={state.configured && !state.personal
                        ? <><RottenTomatoes /> scores use the shared MDBList connection</>
                        : <>Show <RottenTomatoes /> critic scores on title details</>}
                    action={changed && <SaveKeyButton pending={pending === "save"} disabled={loading || !!pending} />}
                    labelAction={state.personal && !changed ? <RemoveKeyButton pending={pending === "remove"} disabled={loading} onClick={() => void update("remove")} /> : undefined}
                    disabled={loading || !!pending} error={error} />
                <p role="status" className="sr-only">{status}</p>
            </FieldGroup>
        </form>
    </section>;
}

/** Connects TorBox so torrent results that TorBox has cached can play. The
 * device code flow matches TorBox's own sign-in; a key works as a fallback. */
function TorboxSettings() {
    const queries = useStreamQueries();
    const [state, setState] = useState<TorboxStatus | null>(null);
    const [signIn, setSignIn] = useState<TorboxSignIn | null>(null);
    const [usingKey, setUsingKey] = useState(false);
    const [key, setKey] = useState("");
    const [pending, setPending] = useState<"connect" | "key" | "disconnect" | null>(null);
    const [error, setError] = useState<string | null>(null);
    const [status, setStatus] = useState("");
    const mounted = useRef(true);

    useEffect(() => {
        mounted.current = true;
        void getTorboxStatus().then(value => { if (mounted.current) setState(value); })
            .catch(() => { if (mounted.current) setError("Couldn’t load TorBox settings. Reload to try again."); });
        return () => { mounted.current = false; };
    }, []);

    const connected = useCallback((email: string | null) => {
        setState({ connected: true, email, error: null });
        setSignIn(null); setUsingKey(false); setKey("");
        setStatus("TorBox connected");
        resetTorboxStreams();
        void queries?.client.invalidateQueries();
    }, [queries]);

    // Wait for approval on torbox.app. Stop when the code expires or the section closes.
    useEffect(() => {
        if (!signIn) return;
        let active = true;
        let timer: ReturnType<typeof setTimeout>;
        const poll = async () => {
            if (!active) return;
            if (Date.now() > signIn.expiresAt) { setSignIn(null); setError("This code expired. Start again."); return; }
            const result = await finishTorboxSignIn(signIn.attempt).catch(() => null);
            if (!active) return;
            if (result?.success && result.status === "connected") { connected(result.email); return; }
            if (result && !result.success) { setSignIn(null); setError(result.error); return; }
            timer = setTimeout(() => void poll(), signIn.interval * 1000);
        };
        timer = setTimeout(() => void poll(), signIn.interval * 1000);
        return () => { active = false; clearTimeout(timer); };
    }, [signIn, connected]);

    async function start() {
        setPending("connect"); setError(null); setStatus("");
        try {
            const result = await startTorboxSignIn();
            if (!result.success) { setError(result.error); return; }
            setSignIn(result);
        } catch { setError("Couldn’t reach TorBox. Try again in a moment."); }
        finally { setPending(null); }
    }

    async function save() {
        setPending("key"); setError(null); setStatus("");
        try {
            const result = await saveTorboxKey(key);
            if (!result.success) { setError(result.error); return; }
            connected(result.email);
        } catch { setError("Couldn’t reach TorBox. Try again in a moment."); }
        finally { setPending(null); }
    }

    async function disconnect() {
        setPending("disconnect"); setError(null); setStatus("");
        try {
            const result = await disconnectTorbox();
            if (!result.success) { setError(result.error); return; }
            setState({ connected: false, email: null, error: null });
            setStatus("TorBox disconnected");
            resetTorboxStreams();
            void queries?.client.invalidateQueries();
        } catch { setError("Couldn’t disconnect TorBox. Try again."); }
        finally { setPending(null); }
    }

    const description = signIn ? "Enter this code on TorBox to connect" : "Play cached torrents from your add-ons";
    return <section id="torbox" aria-labelledby="torbox-settings-title" className={styles.section} aria-busy={!state || !!pending}>
        <h2 id="torbox-settings-title">TorBox</h2>
        {!state?.connected && <p className={styles.description}>{description}</p>}
        {state?.connected ? <div className="flex min-w-0 flex-col items-start gap-4">
            <div className="flex min-w-0 max-w-full items-center gap-3">
                <ProviderLogo provider="torbox" className="size-7" />
                <span className="flex min-w-0 flex-col text-sm">
                    <span className="truncate font-medium" title={state.email ?? undefined}>{state.email ?? "TorBox"}</span>
                    <span className="text-[.8125rem] text-muted-foreground">Connected</span>
                </span>
            </div>
            <Button type="button" variant="outline" size="sm" disabled={!!pending} aria-busy={pending === "disconnect" || undefined} onClick={() => void disconnect()}>
                {pending === "disconnect" ? <ActivityTextShimmer>Disconnecting…</ActivityTextShimmer> : "Disconnect"}
            </Button>
        </div> : signIn ? <div className="flex flex-col gap-4">
            <DeviceCode code={signIn.code} />
            <div className="flex flex-wrap items-center gap-1">
                <Button asChild variant="outline" size="sm">
                    <a draggable={false} className={externalLink.link} href={signIn.url} target="_blank" rel="noopener noreferrer">
                        <ProviderLogo provider="torbox" />
                        <span className="inline-flex items-center">
                            Open TorBox
                            <span className={externalLink.arrow} aria-hidden="true"><ArrowUpRight className="size-4" strokeWidth={2} absoluteStrokeWidth /></span>
                        </span>
                    </a>
                </Button>
                <Button type="button" variant="ghost" size="sm" onClick={() => setSignIn(null)}>Cancel</Button>
            </div>
            <p role="status" className="flex items-center gap-2 text-sm text-muted-foreground">
                <Loader2 aria-hidden="true" className="size-4 animate-spin motion-reduce:animate-none" />
                <ActivityTextShimmer>Waiting for approval…</ActivityTextShimmer>
            </p>
        </div> : usingKey ? <form autoComplete="off" data-form-type="other" className="min-w-0"
            onSubmit={event => { event.preventDefault(); if (!pending && key.trim()) void save(); }}>
            <FieldGroup className="gap-2">
                <ApiKeyInput id="torbox-api-key" label="TorBox API key" value={key} icon={<ProviderLogo provider="torbox" />}
                    onValueChange={value => { setKey(value); setError(null); }}
                    keyUrl="https://torbox.app/settings" keyLinkLabel="Get your TorBox key"
                    action={key.trim() && <SaveKeyButton pending={pending === "key"} disabled={!!pending} />}
                    disabled={!!pending} error={error} />
                <button type="button" className={`${styles.keyLink} self-start disabled:opacity-60`} disabled={!!pending}
                    onClick={() => { setUsingKey(false); setKey(""); setError(null); void start(); }}>
                    Use a sign-in code instead
                </button>
            </FieldGroup>
        </form> : <div className="flex flex-wrap items-center gap-1">
            <Button type="button" variant="outline" size="sm" disabled={!state || !!pending} aria-busy={pending === "connect" || undefined} onClick={() => void start()}>
                <ProviderLogo provider="torbox" />
                {pending === "connect" ? <ActivityTextShimmer>Connecting…</ActivityTextShimmer> : "Connect TorBox"}
            </Button>
            <Button type="button" variant="ghost" size="sm" disabled={!state || !!pending} onClick={() => { setUsingKey(true); setError(null); setStatus(""); }}>
                Use an API key
            </Button>
        </div>}
        {!usingKey && error && <p role="alert" className="text-sm text-destructive">{error}</p>}
        {/* The section's own change already shows the result. */}
        <p role="status" className="sr-only">{status}</p>
    </section>;
}

/** Connects a Jellyfin server so its movies and episodes appear as a stream source. */
function JellyfinSettings() {
    const queries = useStreamQueries();
    const [state, setState] = useState<JellyfinStatus | null>(null);
    const [server, setServer] = useState("");
    const [username, setUsername] = useState("");
    const [password, setPassword] = useState("");
    const [showPassword, setShowPassword] = useState(false);
    const [pending, setPending] = useState<"connect" | "disconnect" | null>(null);
    const [error, setError] = useState<string | null>(null);
    const [status, setStatus] = useState("");
    const mounted = useRef(true);

    const load = useCallback(() => getJellyfinStatus()
        .then(value => { if (mounted.current) setState(value); })
        .catch(() => { if (mounted.current) setError("Couldn’t load Jellyfin settings. Reload to try again."); }), []);

    useEffect(() => {
        mounted.current = true;
        void load();
        return () => { mounted.current = false; };
    }, [load]);

    async function connect() {
        setPending("connect"); setError(null); setStatus("");
        try {
            const result = await connectJellyfin({ server, username, password });
            if (!mounted.current) return;
            if (!result.success) { setError(result.error); return; }
            setState(current => ({
                connected: true, serverName: result.serverName, userName: result.userName,
                server: null, localNetwork: current?.localNetwork ?? false, error: null,
            }));
            setPassword(""); setShowPassword(false);
            setStatus("Jellyfin connected");
            void queries?.client.invalidateQueries();
            // The saved address can differ from the typed one, for example after an https redirect.
            void load();
        } catch { if (mounted.current) setError("Couldn’t reach this server. Check the address and that the server is on."); }
        finally { if (mounted.current) setPending(null); }
    }

    async function disconnect() {
        setPending("disconnect"); setError(null); setStatus("");
        try {
            const result = await disconnectJellyfin();
            if (!mounted.current) return;
            if (!result.success) { setError(result.error); return; }
            setState(current => ({ connected: false, serverName: null, userName: null, server: null, localNetwork: current?.localNetwork ?? false, error: null }));
            setStatus("Jellyfin disconnected");
            void queries?.client.invalidateQueries();
        } catch { if (mounted.current) setError("Couldn’t disconnect Jellyfin. Try again."); }
        finally { if (mounted.current) setPending(null); }
    }

    const busy = !state || !!pending;
    const errorId = "jellyfin-error";
    const describedBy = (id?: string) => [id, error && errorId].filter(Boolean).join(" ") || undefined;
    const fieldAttributes = { autoCorrect: "off", autoCapitalize: "none", spellCheck: false, disabled: busy, "aria-invalid": !!error || undefined } as const;
    return <section id="jellyfin" aria-labelledby="jellyfin-settings-title" className={styles.section} aria-busy={busy}>
        <h2 id="jellyfin-settings-title">Jellyfin</h2>
        {!state?.connected && <p className={styles.description}>Play movies and shows from your Jellyfin server</p>}
        {state?.connected ? <div className="flex min-w-0 flex-col items-start gap-4">
            <div className="flex min-w-0 max-w-full items-center gap-3">
                <ProviderLogo provider="jellyfin" className="size-7" />
                <span className="flex min-w-0 flex-col text-sm">
                    <span className="truncate font-medium" title={state.server ?? undefined}>{state.serverName ?? "Jellyfin"}</span>
                    <span className="truncate text-[.8125rem] text-muted-foreground">
                        {state.userName ? `Signed in as ${state.userName}` : "Connected"}
                    </span>
                </span>
            </div>
            {state.error && <p role="alert" className="text-sm text-destructive">{state.error}</p>}
            <Button type="button" variant="outline" size="sm" disabled={!!pending} aria-busy={pending === "disconnect" || undefined} onClick={() => void disconnect()}>
                {pending === "disconnect" ? <ActivityTextShimmer>Disconnecting…</ActivityTextShimmer> : "Disconnect"}
            </Button>
        </div> : <form className="min-w-0" onSubmit={event => { event.preventDefault(); if (!busy) void connect(); }}>
            <FieldGroup className="gap-4">
                <Field data-disabled={busy || undefined}>
                    <FieldLabel htmlFor="jellyfin-server">Server address</FieldLabel>
                    <InputGroup className={styles.apiKeyInput}>
                        <InputGroupInput {...fieldAttributes} id="jellyfin-server" name="server" type="text" inputMode="url" autoComplete="url"
                            placeholder={state?.localNetwork ? "192.168.1.20:8096" : "https://jellyfin.example.com"}
                            value={server} onChange={event => { setServer(event.target.value); setError(null); }}
                            aria-describedby={describedBy(state && !state.localNetwork ? "jellyfin-server-description" : undefined)} />
                        <InputGroupAddon align="inline-start"><Link2 aria-hidden="true" /></InputGroupAddon>
                    </InputGroup>
                    {state && !state.localNetwork && <FieldDescription id="jellyfin-server-description">
                        Home network addresses work in the desktop app
                    </FieldDescription>}
                </Field>
                <Field data-disabled={busy || undefined}>
                    <FieldLabel htmlFor="jellyfin-username">Username</FieldLabel>
                    <InputGroup className={styles.apiKeyInput}>
                        <InputGroupInput {...fieldAttributes} id="jellyfin-username" name="username" type="text" autoComplete="username"
                            value={username} onChange={event => { setUsername(event.target.value); setError(null); }}
                            aria-describedby={describedBy()} />
                        <InputGroupAddon align="inline-start"><UserRound aria-hidden="true" /></InputGroupAddon>
                    </InputGroup>
                </Field>
                <Field data-disabled={busy || undefined}>
                    <FieldLabel htmlFor="jellyfin-password">Password</FieldLabel>
                    <InputGroup className={styles.apiKeyInput}>
                        <InputGroupInput {...fieldAttributes} id="jellyfin-password" name="password" type={showPassword ? "text" : "password"} autoComplete="current-password"
                            value={password} onChange={event => { setPassword(event.target.value); setError(null); }}
                            aria-describedby={describedBy()} />
                        <InputGroupAddon align="inline-start"><KeyRound aria-hidden="true" /></InputGroupAddon>
                        <InputGroupAddon align="inline-end">
                            <InputGroupButton size="icon-xs" type="button" disabled={busy}
                                aria-label="Show password" aria-controls="jellyfin-password" aria-pressed={showPassword}
                                onClick={() => setShowPassword(current => !current)}>
                                {showPassword ? <EyeOff aria-hidden="true" /> : <Eye aria-hidden="true" />}
                            </InputGroupButton>
                        </InputGroupAddon>
                    </InputGroup>
                </Field>
                {error && <p id={errorId} role="alert" className="text-sm text-destructive">{error}</p>}
                <div>
                    <Button type="submit" variant="outline" size="sm" disabled={busy} aria-busy={pending === "connect" || undefined}>
                        <ProviderLogo provider="jellyfin" />
                        {pending === "connect" ? <ActivityTextShimmer>Connecting…</ActivityTextShimmer> : "Connect Jellyfin"}
                    </Button>
                </div>
            </FieldGroup>
        </form>}
        {/* Disconnect errors. The form shows its own errors beside its fields. */}
        {state?.connected && error && <p role="alert" className="text-sm text-destructive">{error}</p>}
        {/* The section's own change already shows the result. */}
        <p role="status" className="sr-only">{status}</p>
    </section>;
}

/** Shows a sign-in code in boxes that match the PIN field, with a copy button. */
function DeviceCode({ code }: { code: string }) {
    const [copied, setCopied] = useState(false);
    useEffect(() => {
        if (!copied) return;
        const timer = setTimeout(() => setCopied(false), 1600);
        return () => clearTimeout(timer);
    }, [copied]);
    return <div className="flex flex-wrap items-center gap-2">
        <span role="img" aria-label={`Code ${Array.from(code).join(" ")}`} className="flex items-center gap-1.5">
            {Array.from(code).map((char, index) => <span key={index} aria-hidden="true"
                className="flex h-12 w-10 items-center justify-center rounded-[12px] border border-[var(--text-input-border)] bg-[var(--text-input-fill)] font-mono text-xl font-medium tabular-nums">
                {char}
            </span>)}
        </span>
        <Button type="button" variant="ghost" size="icon-sm" aria-label={copied ? "Code copied" : "Copy code"}
            onClick={() => { void navigator.clipboard?.writeText(code).then(() => setCopied(true), () => {}); }}>
            <span className={copyIcons.copyIcons} data-copied={copied || undefined} aria-hidden="true">
                <Copy />
                <Check />
            </span>
        </Button>
    </div>;
}

function ArtworkSettings() {
    const queries = useStreamQueries();
    const [state, setState] = useState<ArtworkSettingsState>({ configured: false, personal: false, provider: "auto", preferAddonMetadata: false });
    const { value: token, changed, setValue: setToken, persist: persistToken } = useConnectionCredential("tmdb");
    const [loading, setLoading] = useState(true);
    const [pending, setPending] = useState<"save" | "remove" | "provider" | null>(null);
    const [error, setError] = useState<string | null>(null);
    const [providerError, setProviderError] = useState<string | null>(null);
    const [status, setStatus] = useState("");
    useEffect(() => {
        let active = true;
        const load = () => getArtworkSettings().then((value) => {
            if (active) setState(value);
        }).catch(() => {
            if (active) setError("Couldn’t load artwork settings. Reload the page to try again.");
        }).finally(() => { if (active) setLoading(false); });
        void load();
        window.addEventListener(CONNECTION_CREDENTIALS_EVENT, load);
        return () => { active = false; window.removeEventListener(CONNECTION_CREDENTIALS_EVENT, load); };
    }, []);

    async function update(operation: "save" | "remove" | ArtworkSettingsState["provider"] | boolean) {
        const changingProvider = operation !== "save" && operation !== "remove";
        const showError = changingProvider ? setProviderError : setError;
        setPending(changingProvider ? "provider" : operation);
        setError(null);
        setProviderError(null);
        setStatus("");
        try {
            const result = operation === "save" ? await saveArtworkToken(token)
                : operation === "remove" ? await removeArtworkToken() : typeof operation === "boolean" ? await savePreferAddonMetadata(operation) : await saveMetadataProvider(operation);
            if (!result.success) { showError(result.error); return; }
            queries?.metadata.invalidate();
            invalidateSeriesSeasons();
            if (queries) {
                void queries.client.invalidateQueries({ queryKey: continueWatchingKey(queries.scope) });
                void queries.client.invalidateQueries({ queryKey: ["player-drawer"] });
            }
            setState(result);
            if (operation === "save" || operation === "remove") persistToken(operation === "save" ? token.trim() : "");
            setStatus(operation === "save" ? "Token saved" : operation === "remove" ? "Token removed" : typeof operation === "boolean" ? "Metadata preference saved" : "Metadata provider saved");
        } catch {
            showError("Couldn’t save the setting. Check your connection and try again.");
        } finally { setPending(null); }
    }

    return (
        <section id="tmdb" aria-labelledby="artwork-settings-title" className={styles.section}>
            <h2 id="artwork-settings-title">Metadata and artwork</h2>
            <Select id="metadata-provider" label="Metadata provider" value={state.provider}
                disabled={loading || !!pending}
                aria-describedby={providerError ? "metadata-provider-error" : undefined}
                description={state.configured ? "Used for browsing, search and title details"
                    : "Add a TMDB token below to use TMDB"}
                options={[
                    { value: "auto", label: "Automatic" },
                    { value: "tmdb", label: "TMDB", disabled: !state.configured },
                    { value: "cinemeta", label: "Cinemeta" },
                ]}
                onValueChange={value => {
                    if (value === "auto" || value === "tmdb" || value === "cinemeta") void update(value);
                }} />
            <Field orientation="horizontal">
                <FieldContent>
                    <FieldLabel htmlFor="prefer-addon-metadata">Prefer add-on metadata</FieldLabel>
                    <FieldDescription id="prefer-addon-metadata-description">Use artwork and title details from your add-ons when available</FieldDescription>
                </FieldContent>
                <Switch id="prefer-addon-metadata" checked={state.preferAddonMetadata}
                    aria-describedby={providerError ? "prefer-addon-metadata-description metadata-provider-error" : "prefer-addon-metadata-description"} disabled={loading || !!pending}
                    onCheckedChange={enabled => void update(enabled)} />
            </Field>
            {providerError && <p id="metadata-provider-error" role="alert" className="text-sm text-destructive">{providerError}</p>}
            <form autoComplete="off" data-form-type="other" className="min-w-0" aria-busy={loading || !!pending} onSubmit={(event) => { event.preventDefault(); if (!pending && changed) void update("save"); }}>
                <FieldGroup className="gap-2">
                    <ApiKeyInput
                        id="tmdb-read-access-token"
                        label="TMDB read access token"
                        placeholder="eyJ…"
                        value={token}
                        onValueChange={(value) => { setToken(value); setError(null); setStatus(""); }}
                        keyUrl="https://www.themoviedb.org/settings/api"
                        keyLinkLabel="Get a TMDB token"
                        action={changed && <SaveKeyButton pending={pending === "save"} disabled={loading || !!pending} />}
                        labelAction={state.personal && !changed ? <RemoveKeyButton label="Remove token" pending={pending === "remove"} disabled={loading} onClick={() => void update("remove")} /> : undefined}
                        disabled={loading || !!pending}
                        error={error}
                    />
                    <p role="status" className="sr-only">{status}</p>
                </FieldGroup>
            </form>
        </section>
    );
}

type SettingsSelectProps = {
    id: string;
    label: string;
    value: string;
    onValueChange: (_value: string) => void;
    options: ModelOption[];
    description?: ReactNode;
    loading?: boolean;
    error?: string | null;
    disabled?: boolean;
};

function SettingsSelect({ id, label, value, onValueChange, options, description, loading, error, disabled }: SettingsSelectProps) {
    const unavailable = disabled || (loading && options.length === 0);
    const describedBy = [
        (loading || description) && `${id}-description`,
        error && `${id}-error`,
    ].filter(Boolean).join(" ") || undefined;

    return (
        <Field data-disabled={unavailable || undefined}>
            <Select
                id={id}
                label={label}
                value={value}
                onValueChange={onValueChange}
                disabled={unavailable}
                aria-describedby={describedBy}
                aria-busy={loading || undefined}
                placeholder={loading ? "Loading models…" : `Select ${label.toLowerCase()}`}
                options={options.length ? options.map((option) => ({ value: option.id, label: option.name })) : [{ value: "__no_options__", label: "No options available", disabled: true }]}
            />
            {(loading || description) && (
                <FieldDescription id={`${id}-description`} role="status">
                    {loading ? <ActivityTextShimmer style={{ font: "inherit" }}>Loading available models…</ActivityTextShimmer> : description}
                </FieldDescription>
            )}
            {error && <FieldError id={`${id}-error`}>{error}</FieldError>}
        </Field>
    );
}

function ModelCombobox({ id, value, onValueChange, options, description, loading, error, disabled, providerIcon }: Omit<SettingsSelectProps, "label"> & { providerIcon: ComponentType<{ className?: string }> }) {
    const catalogModel = options.find(option => option.id === value);
    const catalogName = catalogModel?.name !== value ? catalogModel?.name : undefined;
    const cacheKey = `navigator-${id}-display-name`;
    const [cached, setCached] = useState<{ id: string; name: string } | null | undefined>(undefined);

    useLayoutEffect(() => {
        try {
            const saved = JSON.parse(localStorage.getItem(cacheKey) ?? "null");
            setCached(typeof saved?.id === "string" && typeof saved?.name === "string" && saved.name
                ? { id: saved.id, name: saved.name } : null);
        } catch {
            setCached(null);
        }
    }, [cacheKey]);

    useEffect(() => {
        if (!catalogName) return;
        const selection = { id: value, name: catalogName };
        setCached(selection);
        try { localStorage.setItem(cacheKey, JSON.stringify(selection)); } catch { /* Storage can be unavailable. */ }
    }, [cacheKey, catalogName, value]);

    const savedName = cached?.id === value ? cached.name : undefined;
    const waitingForName = !!value && !catalogModel && !savedName && !disabled && (cached === undefined || (loading && !options.length));
    const selected = value && !waitingForName
        ? { ...catalogModel, id: value, name: catalogName ?? savedName ?? value }
        : null;
    const unavailable = disabled || waitingForName;

    if (waitingForName) {
        return <Field aria-busy="true">
            <FieldLabel>Model</FieldLabel>
            <ActivityTextShimmer role="status">Loading model…</ActivityTextShimmer>
        </Field>;
    }

    const describedBy = [
        (loading || description) && `${id}-description`,
        error && `${id}-error`,
    ].filter(Boolean).join(" ") || undefined;

    return (
        <Field data-disabled={unavailable || undefined}>
            <Combobox
                {...SETTINGS_INPUT_ATTRIBUTES}
                className={styles.providerInput}
                id={id}
                label="Model"
                value={value}
                onValueChange={onValueChange}
                options={(selected && !catalogModel ? [selected, ...options] : options).map((model) => ({
                    value: model.id,
                    label: model.id === selected?.id ? selected.name : model.name,
                    keywords: [model.id],
                    icon: <ModelIcon model={model} fallbackIcon={providerIcon} />,
                }))}
                placeholder={loading && !options.length ? "Loading models…" : "Search models…"}
                allowCustomValue
                emptyMessage={loading ? "Loading models…" : "No models found"}
                aria-describedby={describedBy}
                aria-busy={loading || undefined}
                disabled={unavailable}
            />
            {(loading || description) && (
                <FieldDescription id={`${id}-description`} role="status">
                    {loading ? <ActivityTextShimmer style={{ font: "inherit" }}>{description ?? "Loading available models…"}</ActivityTextShimmer> : description}
                </FieldDescription>
            )}
            {error && <FieldError id={`${id}-error`}>{error}</FieldError>}
        </Field>
    );
}

function NavigatorSettings() {
    const {
        navigatorEnabled,
        setNavigatorEnabled,
        aiProvider,
        setAiProvider,
        openaiBaseUrl,
        setOpenaiBaseUrl,
        openaiAuthMethod,
        setOpenaiAuthMethod,
        chatGPTModel,
        setChatGPTModel,
        openaiModel,
        setOpenaiModel,
        anthropicModel,
        setAnthropicModel,
        geminiModel,
        setGeminiModel,
        ollamaApiKey,
        setOllamaApiKey,
        ollamaBaseUrl,
        setOllamaBaseUrl,
        ollamaModel,
        setOllamaModel,
        groqModel,
        setGroqModel,
        openrouterModel,
        setOpenrouterModel,
        openrouterReasoningEffort,
        setOpenrouterReasoningEffort,
        cerebrasModel,
        setCerebrasModel,
        cerebrasReasoningEffort,
        setCerebrasReasoningEffort,
        opencodeModel,
        setOpencodeModel,
        openaiApiKey,
        setOpenaiApiKey,
        anthropicApiKey,
        setAnthropicApiKey,
        googleApiKey,
        setGoogleApiKey,
        groqApiKey,
        setGroqApiKey,
        openrouterApiKey,
        setOpenrouterApiKey,
        cerebrasApiKey,
        setCerebrasApiKey,
        opencodeApiKey,
        setOpencodeApiKey,
    } = useSettings();

    const usingChatGPT = aiProvider === "openai" && openaiAuthMethod === "chatgpt";
    const chatGPT = useChatGPTConnection(navigatorEnabled && aiProvider === "openai", usingChatGPT);
    const showChatGPT = aiProvider === "openai" && (chatGPT.available || usingChatGPT);
    const chatGPTBusy = chatGPT.pending || chatGPT.busy;
    const catalogProvider = navigatorEnabled && !usingChatGPT && aiProvider !== "ollama" ? aiProvider : null;
    const modelKeys = { openai: openaiApiKey, anthropic: anthropicApiKey, gemini: googleApiKey,
        groq: groqApiKey, openrouter: openrouterApiKey, cerebras: cerebrasApiKey, opencode: opencodeApiKey };
    const catalog = useProviderModels({ provider: catalogProvider, apiKey: catalogProvider ? modelKeys[catalogProvider] : "", baseUrl: openaiBaseUrl });

    const selectedProvider = PROVIDERS.find((provider) => provider.value === aiProvider)!;
    const isDefaultOpenAI = openaiBaseUrl.trim().replace(/\/+$/, "") === OPENAI_DEFAULT_BASE_URL;
    const ProviderIcon = selectedProvider.icon;
    const browseModels = (aiProvider !== "openai" || usingChatGPT || isDefaultOpenAI) && <div className="flex">
        <Button asChild variant="outline" size="sm">
            <a draggable={false} className={externalLink.link} href={selectedProvider.modelsUrl} target="_blank" rel="noopener noreferrer">
                <ProviderIcon className="size-4" aria-hidden="true" data-icon="inline-start" />
                <span className="inline-flex items-center">
                    Browse {selectedProvider.name} models
                    <span className={externalLink.arrow} aria-hidden="true">
                        <ArrowUpRight className="size-4" strokeWidth={2} absoluteStrokeWidth />
                    </span>
                </span>
            </a>
        </Button>
    </div>;
    const apiKeySettings = {
        openai: { value: openaiApiKey, onValueChange: setOpenaiApiKey, placeholder: isDefaultOpenAI ? "sk-…" : undefined, keyUrl: isDefaultOpenAI ? "https://platform.openai.com/api-keys" : undefined },
        anthropic: { value: anthropicApiKey, onValueChange: setAnthropicApiKey, placeholder: "sk-ant-api…", keyUrl: "https://platform.claude.com/settings/keys" },
        gemini: { value: googleApiKey, onValueChange: setGoogleApiKey, placeholder: "AQ.…", keyUrl: "https://aistudio.google.com/apikey" },
        groq: { value: groqApiKey, onValueChange: setGroqApiKey, placeholder: "gsk_…", keyUrl: "https://console.groq.com/keys" },
        openrouter: { value: openrouterApiKey, onValueChange: setOpenrouterApiKey, placeholder: "sk-or-v1-…", keyUrl: "https://openrouter.ai/keys" },
        cerebras: { value: cerebrasApiKey, onValueChange: setCerebrasApiKey, placeholder: "csk-…", keyUrl: "https://cloud.cerebras.ai" },
        opencode: { value: opencodeApiKey, onValueChange: setOpencodeApiKey, placeholder: "oc_sk_…", keyUrl: "https://opencode.ai/auth" },
    };
    const modelSettings: Record<AIProvider, { value: string; onValueChange: (_value: string) => void }> = {
        openai: { value: openaiModel, onValueChange: setOpenaiModel },
        anthropic: { value: anthropicModel, onValueChange: setAnthropicModel },
        gemini: { value: geminiModel, onValueChange: setGeminiModel },
        ollama: { value: ollamaModel, onValueChange: setOllamaModel },
        groq: { value: groqModel, onValueChange: setGroqModel },
        openrouter: { value: openrouterModel, onValueChange: setOpenrouterModel },
        cerebras: { value: cerebrasModel, onValueChange: setCerebrasModel },
        opencode: { value: opencodeModel, onValueChange: setOpencodeModel },
    };
    const currentModel = modelSettings[aiProvider];
    const automaticSmallModel = isSmallModelProvider(aiProvider) && !usingChatGPT && (aiProvider !== "openai" || isDefaultOpenAI);
    const latest = automaticSmallModel ? latestSmallModel(aiProvider, catalog.models) : undefined;
    const modelValue = automaticSmallModel && !currentModel.value ? latest?.id ?? "" : currentModel.value;
    const modelDescription = catalog.live && catalog.models.length > 0 && currentModel.value && !catalog.models.some(model => model.id === currentModel.value)
        ? "Your saved model is not in the provider’s list"
        : catalog.description;

    return <>
    <Dialog open={chatGPT.welcomed} onOpenChange={open => { if (!open) chatGPT.dismissWelcome(); }}>
        <DialogContent>
            <DialogHeader>
                <DialogTitle>You’re using your ChatGPT plan</DialogTitle>
                <DialogDescription>Eligible Ask Navigator requests use your ChatGPT plan. You can review usage and manage limits in ChatGPT settings.</DialogDescription>
            </DialogHeader>
            <DialogFooter>
                <Button asChild variant="outline"><a href={CHATGPT_USAGE_URL} target="_blank" rel="noreferrer">Manage usage</a></Button>
                <Button type="button" onClick={chatGPT.dismissWelcome}>Done</Button>
            </DialogFooter>
        </DialogContent>
    </Dialog>
    <section aria-labelledby="settings-assistant-title" className={`${styles.section} ${styles.navigatorSettings}`}>
        <h2 id="settings-assistant-title">Assistant</h2>
        <FieldGroup className={styles.navigatorPreferences}>
            <Field orientation="horizontal">
                <FieldContent>
                    <FieldLabel htmlFor="navigator-enabled">Use Ask Navigator</FieldLabel>
                </FieldContent>
                <Switch
                    id="navigator-enabled"
                    checked={navigatorEnabled}
                    onCheckedChange={setNavigatorEnabled}
                />
            </Field>
        </FieldGroup>
        {navigatorEnabled && (
            <FieldGroup className={styles.navigatorFields} aria-label="AI configuration">
                <Field>
                    <Select
                        id="ai-provider"
                        label="AI provider"
                        value={aiProvider}
                        onValueChange={(value) => setAiProvider(value as AIProvider)}
                        options={PROVIDERS.map((provider) => {
                            const Icon = provider.icon;
                            return { value: provider.value, label: provider.name, icon: <Icon /> };
                        })}
                    />
                </Field>

                {showChatGPT && <>
                    <Field aria-labelledby="chatgpt-account-title" className={styles.chatGPTAccount}>
                        <FieldContent className="gap-1">
                            <FieldTitle id="chatgpt-account-title">ChatGPT account</FieldTitle>
                            <FieldDescription role="status">
                                {chatGPT.pending ? "Complete sign-in in your browser" :
                                    chatGPT.connection?.signedIn ? <>
                                        {chatGPT.connection.email || "Signed in to ChatGPT"}{" · "}
                                        {chatGPT.connection.planEnabled ? (usingChatGPT ? "Using ChatGPT plan" : "ChatGPT plan connected") : "Permission needed to use your ChatGPT plan"}
                                    </> : chatGPT.connection?.email ? `Signed out of ${chatGPT.connection.email}` :
                                        "Use your ChatGPT plan for eligible Ask Navigator requests"}
                            </FieldDescription>
                            {chatGPT.error && <FieldError role="alert">{chatGPT.error}</FieldError>}
                            {chatGPT.warning && <FieldDescription role="status">{chatGPT.warning}{" "}
                                <a href={CHATGPT_USAGE_URL} target="_blank" rel="noreferrer">Open ChatGPT settings</a>
                            </FieldDescription>}
                        </FieldContent>
                        <div className="flex flex-wrap items-center gap-2">
                            {chatGPT.pending ?
                                <Button type="button" variant="outline" size="sm" disabled={chatGPT.busy} onClick={chatGPT.cancel}>Cancel sign-in</Button>
                                : <>
                                    <Button type="button" size="sm" className="bg-black text-white hover:bg-neutral-800 dark:bg-white dark:text-black dark:hover:bg-neutral-200" disabled={!chatGPT.available || chatGPT.busy}
                                        onClick={() => {
                                            setOpenaiAuthMethod("chatgpt");
                                            if (!chatGPT.connection?.planEnabled || usingChatGPT) void chatGPT.start();
                                        }}>
                                        <OpenAI aria-hidden="true" /> {chatGPT.connection?.planEnabled && !usingChatGPT ? "Use ChatGPT" : "Continue with ChatGPT"}
                                    </Button>
                                    {chatGPT.connection?.signedIn ?
                                        <Button type="button" variant="outline" size="sm" disabled={chatGPT.busy} onClick={() => void chatGPT.signOut(false)}>Sign out</Button>
                                        : chatGPT.connection &&
                                            <Button type="button" variant="ghost" size="sm" disabled={chatGPT.busy} onClick={() => {
                                                setChatGPTModel("");
                                                void chatGPT.signOut(true);
                                            }}>Forget account</Button>}
                                    {chatGPT.connection?.planEnabled && <Button asChild variant="link" size="sm">
                                        <a href={CHATGPT_USAGE_URL} target="_blank" rel="noreferrer">Manage usage</a>
                                    </Button>}
                                </>}
                        </div>
                    </Field>
                    {usingChatGPT && chatGPT.connection?.planEnabled && <>
                        <SettingsSelect id="chatgpt-model" label="Model" options={chatGPT.models}
                            value={chatGPTModel ? (chatGPT.models.some(model => model.id === chatGPTModel) ? chatGPTModel : "") : chatGPT.models[0]?.id ?? ""}
                            onValueChange={setChatGPTModel}
                            loading={chatGPT.modelsLoading}
                            error={chatGPT.modelError}
                            disabled={!chatGPT.models.length || chatGPTBusy} />
                        {chatGPT.modelError && <div>
                            <Button type="button" variant="outline" size="sm" onClick={chatGPT.reloadModels}>Reload models</Button>
                        </div>}
                        {browseModels}
                    </>}
                    <div className="flex items-center gap-3">
                        <Separator className="flex-1" />
                        <span className="select-none text-xs text-muted-foreground">or</span>
                        <Separator className="flex-1" />
                    </div>
                </>}

                {aiProvider === "openai" && <>
                    <ApiKeyInput id="openai-api-key" {...apiKeySettings.openai} disabled={chatGPTBusy} />
                    {usingChatGPT && <div>
                        <Button type="button" variant="outline" size="sm" disabled={chatGPTBusy}
                            onClick={() => setOpenaiAuthMethod("api-key")}>Use API key</Button>
                    </div>}
                </>}

                {aiProvider === "openai" && !usingChatGPT && (
                    <SettingsInput
                        id="openai-base-url"
                        label="Base URL"
                        type="url"
                        value={openaiBaseUrl}
                        onValueChange={setOpenaiBaseUrl}
                        placeholder={OPENAI_DEFAULT_BASE_URL}
                    />
                )}

                {aiProvider === "ollama" ? (
                    <>
                        <SettingsInput
                            id="ollama-base-url"
                            label="Base URL"
                            type="url"
                            value={ollamaBaseUrl}
                            onValueChange={setOllamaBaseUrl}
                            placeholder="http://localhost:11434"
                        />
                        <ApiKeyInput id="ollama-api-key" label="API key (optional)" value={ollamaApiKey} onValueChange={setOllamaApiKey} />
                    </>
                ) : aiProvider !== "openai" && (
                    <ApiKeyInput key={`${aiProvider}-api-key`} id={`${aiProvider}-api-key`} {...apiKeySettings[aiProvider]} />
                )}

                {!usingChatGPT && (aiProvider !== "ollama" ? (
                    <ModelCombobox key={`${aiProvider}-model`} id={`${aiProvider}-model`} value={modelValue}
                        onValueChange={currentModel.onValueChange}
                        description={modelDescription} options={catalog.models} loading={catalog.loading} error={catalog.error} providerIcon={selectedProvider.icon} />
                ) : (
                    <SettingsInput
                        id={`${aiProvider}-model`}
                        label="Model"
                        value={currentModel.value}
                        onValueChange={currentModel.onValueChange}
                        placeholder="model:tag"
                    />
                ))}

                {!usingChatGPT && browseModels}

                {aiProvider === "openrouter" && (
                    <SettingsSelect
                        id="openrouter-reasoning-effort"
                        label="Reasoning effort"
                        value={openrouterReasoningEffort}
                        onValueChange={(value) => setOpenrouterReasoningEffort(value as OpenRouterReasoningEffort)}
                        options={[
                            { id: "default", name: "Model default" },
                            { id: "none", name: "None" },
                            { id: "minimal", name: "Minimal" },
                            { id: "low", name: "Low" },
                            { id: "medium", name: "Medium" },
                            { id: "high", name: "High" },
                            { id: "xhigh", name: "Extra high" },
                        ]}
                    />
                )}

                {aiProvider === "cerebras" && (
                    <SettingsSelect
                        id="cerebras-reasoning-effort"
                        label="Reasoning effort"
                        value={cerebrasReasoningEffort}
                        onValueChange={(value) => setCerebrasReasoningEffort(value as CerebrasReasoningEffort)}
                        options={[
                            { id: "default", name: "Model default" },
                            { id: "low", name: "Low" },
                            { id: "medium", name: "Medium" },
                            { id: "high", name: "High" },
                        ]}
                    />
                )}
            </FieldGroup>
        )}
    </section>
    {navigatorEnabled && <WebSearchSettings variant="preference" />}
    </>;
}

const skipTimingProviders = [
    { name: "TheIntroDB", href: "https://theintrodb.org", logo: "/logo/credits/theintrodb.svg" },
    { name: "IntroDB", href: "https://introdb.app", logo: "/logo/credits/introdb.svg" },
    { name: "SkipDB", href: "https://skipdb.tv/license", logo: "/logo/credits/skipdb.png" },
];

export function SettingsView({ category, accounts }: { category: SettingsCategory; accounts?: AccountOverview[] }) {
    switch (category) {
    case "accounts":
        return <AccountSettings initial={accounts} />;
    case "about":
        return <><AppUpdates />
            <section aria-labelledby="settings-credits" className={styles.section}>
            <h2 id="settings-credits">Credits and licenses</h2>
            <Field aria-labelledby="skip-timing-credits" className="gap-2">
                <FieldTitle id="skip-timing-credits">Skip timings</FieldTitle>
                <div className="flex flex-wrap items-center gap-2">
                    {skipTimingProviders.map(provider => <Button key={provider.name} asChild variant="outline" size="sm">
                            <a draggable={false} className={externalLink.link} href={provider.href} target="_blank" rel="noreferrer">
                                <Image src={provider.logo} width={20} height={20} className="size-5 shrink-0 rounded-sm object-contain" alt="" unoptimized data-icon="inline-start" />
                                <span className="inline-flex items-center">
                                    {provider.name}
                                    <span className={externalLink.arrow} aria-hidden="true">
                                        <ArrowUpRight className="size-4" strokeWidth={2} absoluteStrokeWidth />
                                    </span>
                                </span>
                            </a>
                        </Button>)}
                </div>
            </Field>
            </section>
        </>;
    case "playback":
        return <PlaybackSettings />;
    case "subtitles":
        return <><PlaybackLanguageSettings kind="subtitles" /><SubtitleSettings /></>;
    case "navigator":
        return <NavigatorSettings />;
    case "connections":
        return <><ArtworkSettings /><MDBListSettings /><TorboxSettings /><JellyfinSettings /><WebSearchSettings variant="connection" /></>;
    }
}
