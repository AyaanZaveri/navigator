"use client";

import { ArrowUpRight } from "lucide-react";
import Image from "next/image";
import { useSyncExternalStore } from "react";
import SegmentedControl from "@/components/arc/segmented-control/segmented-control";
import { Button } from "@/components/ui/button";
import { Field, FieldDescription, FieldGroup, FieldLabel, FieldTitle } from "@/components/ui/field";
import { Input } from "@/components/ui/input";
import { useSettings } from "@/contexts/settings-context";
import { CORS_EXTENSION_ICON, CORS_EXTENSION_NAME, corsExtensionStore, type CorsExtensionStore } from "@/lib/media/cors-extension";
import { mediaFlowBaseUrl } from "@/lib/media/mediaflow-url";
import externalLink from "@/components/external-link-reveal.module.css";
import styles from "@/app/(main)/settings/settings.module.css";

const modes = [
  { value: "off", label: "Off" },
  { value: "in-house", label: "In-house", tooltip: "Use Navigator’s hosted proxy" },
  { value: "custom", label: "Custom" },
];

const noSubscription = () => () => {};
const browserStore = () => corsExtensionStore(navigator.userAgent) ?? null;
// Unknown on the server, so hydration matches before the browser is known.
const serverStore = () => undefined;

export function CorsExtensionField() {
  const store: CorsExtensionStore | null | undefined = useSyncExternalStore(noSubscription, browserStore, serverStore);
  return <Field aria-labelledby="cors-extension-title" aria-describedby="cors-extension-description" className="gap-2">
    <FieldTitle id="cors-extension-title">
      <Image src={CORS_EXTENSION_ICON} width={16} height={16} className="size-4 shrink-0 rounded-[4px]" alt="" unoptimized />
      {CORS_EXTENSION_NAME} extension
    </FieldTitle>
    <FieldDescription id="cors-extension-description">
      {store === null
        ? "Works in Chrome, Edge and Firefox, not in this browser"
        : "Plays streams directly at full speed once you turn it on for this site"}
    </FieldDescription>
    {store && <div className="flex">
      <Button asChild variant="outline" size="sm">
        <a draggable={false} className={externalLink.link} href={store.url} target="_blank" rel="noreferrer">
          <Image src={store.icon} width={16} height={16} className="size-4 shrink-0 object-contain" alt="" unoptimized data-icon="inline-start" />
          <span className="inline-flex items-center">
            Add to {store.browser}
            <span className={externalLink.arrow} aria-hidden="true">
              <ArrowUpRight className="size-4" strokeWidth={2} absoluteStrokeWidth />
            </span>
          </span>
        </a>
      </Button>
    </div>}
  </Field>;
}

export function MediaFlowSettings() {
  const { playbackPreferences: { mediaFlowMode, mediaFlowUrl, mediaFlowPassword }, updatePlaybackPreferences } = useSettings();
  const invalidUrl = Boolean(mediaFlowUrl.trim()) && !mediaFlowBaseUrl(mediaFlowUrl);
  return <section aria-labelledby="playback-access" className={styles.section}>
    <h2 id="playback-access">CORS and MediaFlow Proxy</h2>
    <p className={styles.description}>Try these when browser playback fails or plays without audio</p>
    <FieldGroup className="min-w-0 gap-6">
      <CorsExtensionField />
      <Field aria-labelledby="mediaflow-title" className="gap-2">
        <FieldTitle id="mediaflow-title">MediaFlow Proxy</FieldTitle>
        <FieldDescription>Slower than the extension, but works in every browser</FieldDescription>
        <div className="flex">
          <SegmentedControl label="MediaFlow Proxy" options={modes} value={mediaFlowMode}
            onValueChange={value => {
              if (value === "off" || value === "in-house" || value === "custom") updatePlaybackPreferences({ mediaFlowMode: value });
            }} />
        </div>
      </Field>
      {mediaFlowMode === "custom" && <>
        <Field>
          <FieldLabel htmlFor="mediaflow-url">Proxy URL</FieldLabel>
          <Input id="mediaflow-url" dir="ltr" type="url" placeholder="https://mediaflow.example.com"
            autoComplete="off" spellCheck={false} maxLength={2048} value={mediaFlowUrl}
            aria-invalid={invalidUrl || undefined} aria-describedby={invalidUrl ? "mediaflow-url-description" : undefined}
            onChange={event => updatePlaybackPreferences({ mediaFlowUrl: event.target.value })} />
          {invalidUrl && <FieldDescription id="mediaflow-url-description" className="text-destructive">
            Enter an HTTP or HTTPS address without credentials, a query or a fragment
          </FieldDescription>}
        </Field>
        <Field>
          <FieldLabel htmlFor="mediaflow-password">API password</FieldLabel>
          <Input id="mediaflow-password" type="password" autoComplete="off" maxLength={1024}
            value={mediaFlowPassword} onChange={event => updatePlaybackPreferences({ mediaFlowPassword: event.target.value })} />
        </Field>
      </>}
    </FieldGroup>
  </section>;
}
