"use client";

import { GripVertical } from "lucide-react";
import Image from "next/image";
import { Select } from "@/components/arc/select/select";
import { Switch } from "@/components/arc/switch/switch";
import { Button } from "@/components/ui/button";
import { Field, FieldLabel, FieldContent, FieldDescription } from "@/components/ui/field";
import { Sortable, SortableContent, SortableItem, SortableItemHandle } from "@/components/ui/sortable";
import { useSettings } from "@/contexts/settings-context";
import type { SkipTimingProvider } from "@/lib/media/skip-segments";
import styles from "@/app/(main)/settings/settings.module.css";

const skipTimingProviders: Record<SkipTimingProvider, { name: string; logo: string }> = {
    theintrodb: { name: "TheIntroDB", logo: "/logo/credits/theintrodb.svg" },
    introdb: { name: "IntroDB", logo: "/logo/credits/introdb.svg" },
    skipdb: { name: "SkipDB", logo: "/logo/credits/skipdb.png" },
};

export function SkipTimingSettings() {
    const { playbackPreferences, updatePlaybackPreferences } = useSettings();
    const { onlineSkipTimingsEnabled, disabledSkipTimingProviders, skipTimingOrder } = playbackPreferences;
    const priorities = skipTimingOrder.map((_, index) => ({ value: String(index + 1), label: String(index + 1) }));

    function move(provider: SkipTimingProvider, index: number) {
        const order = skipTimingOrder.filter(item => item !== provider);
        order.splice(index, 0, provider);
        updatePlaybackPreferences({ skipTimingOrder: order });
    }

    function setEnabled(provider: SkipTimingProvider, enabled: boolean) {
        updatePlaybackPreferences({
            disabledSkipTimingProviders: enabled
                ? disabledSkipTimingProviders.filter(item => item !== provider)
                : [...disabledSkipTimingProviders, provider],
        });
    }

    return <section aria-labelledby="playback-skip-timings" className={styles.section}>
        <h2 id="playback-skip-timings">Skip timings</h2>
        <Field orientation="horizontal">
            <FieldContent>
                <FieldLabel htmlFor="online-skip-timings">Online skip timings</FieldLabel>
                <FieldDescription id="online-skip-description">
                    Navigator uses Jellyfin timings first. Turn this on to look up missing intros, recaps and credits online.
                </FieldDescription>
            </FieldContent>
            <Switch id="online-skip-timings" aria-describedby="online-skip-description" checked={onlineSkipTimingsEnabled}
                onCheckedChange={onlineSkipTimingsEnabled => updatePlaybackPreferences({ onlineSkipTimingsEnabled })} />
        </Field>
        {onlineSkipTimingsEnabled && <>
            <p id="playback-skip-timings-description" className={styles.description}>
                Drag a source or choose a number. Priority 1 comes first.
                Enabled sources may receive the title ID, season, episode and runtime.
            </p>
            <Sortable value={skipTimingOrder} onValueChange={skipTimingOrder => updatePlaybackPreferences({ skipTimingOrder })}>
                <SortableContent asChild>
                    <ol aria-describedby="playback-skip-timings-description" className="flex max-w-sm flex-col gap-2">
                        {skipTimingOrder.map((provider, index) => {
                            const { name, logo } = skipTimingProviders[provider];
                            return <SortableItem key={provider} value={provider} asChild>
                                <li className="flex items-center gap-2 rounded-(--radius-control) border bg-(--surface) ps-1 pe-3 py-1.5 data-dragging:opacity-50 motion-reduce:transition-none!">
                                    <SortableItemHandle asChild>
                                        <Button type="button" variant="ghost" size="icon-sm" aria-label={`Reorder ${name}, priority ${index + 1} of ${skipTimingOrder.length}`}>
                                            <GripVertical aria-hidden="true" />
                                        </Button>
                                    </SortableItemHandle>
                                    <label htmlFor={`skip-${provider}`} className="flex min-w-0 flex-1 cursor-pointer items-center gap-2 text-sm font-medium">
                                        <Image src={logo} width={20} height={20} className={`${styles.skipSourceLogo} size-5 shrink-0 rounded-sm object-contain`} alt="" unoptimized />
                                        <span className="min-w-0 wrap-anywhere">{name}</span>
                                    </label>
                                    <div className="w-18 shrink-0">
                                        <Select label={`${name} priority`} hideLabel className="tabular-nums" options={priorities}
                                            value={String(index + 1)} onValueChange={value => move(provider, Number(value) - 1)} />
                                    </div>
                                    <Switch id={`skip-${provider}`} checked={!disabledSkipTimingProviders.includes(provider)}
                                        onCheckedChange={enabled => setEnabled(provider, enabled)} />
                                </li>
                            </SortableItem>;
                        })}
                    </ol>
                </SortableContent>
            </Sortable>
        </>}
    </section>;
}
