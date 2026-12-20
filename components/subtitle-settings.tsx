"use client";

import { useSettings } from "@/contexts/settings-context";
import { RotateCcw } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Select } from "@/components/arc/select/select";
import { Slider } from "@/components/arc/slider/slider";
import { SUBTITLE_POSITION, SECONDARY_SUBTITLE_DEFAULTS, SECONDARY_SUBTITLE_OPACITY, SECONDARY_SUBTITLE_PLACEMENTS, type SecondarySubtitlePlacement } from "@/lib/subtitle-appearance";
import Image from "next/image";
import SegmentedControl from "@/components/arc/segmented-control/segmented-control";
import { Field, FieldGroup, FieldLabel, FieldDescription, FieldSet, FieldLegend } from "@/components/ui/field";
import { SubtitleText } from "@/components/subtitle-text";
import { SUBTITLE_OUTLINES, SUBTITLE_SIZES, SUBTITLE_WEIGHTS, SUBTITLE_COLORS, type SubtitleOutline, type SubtitleSize, type SubtitleWeight, type SubtitleColor } from "@/lib/subtitle-appearance";
import styles from "@/app/(main)/settings/settings.module.css";

export function SubtitleSettings() {
  const { subtitleSize, setSubtitleSize, subtitleOutline, setSubtitleOutline, subtitleWeight, setSubtitleWeight, subtitleColor, setSubtitleColor, subtitlePosition, setSubtitlePosition,
    secondarySubtitlePlacement, setSecondarySubtitlePlacement, secondarySubtitleSize, setSecondarySubtitleSize, secondarySubtitleOpacity, setSecondarySubtitleOpacity,
    resetSubtitleAppearance } = useSettings();
  const secondaryPreview = <SubtitleText size={secondarySubtitleSize} outline={subtitleOutline} weight={subtitleWeight} color={subtitleColor}
    style={{ opacity: secondarySubtitleOpacity / 100 }} data-subtitle-preview-secondary="">
    {"Toute histoire commence quelque part."}
  </SubtitleText>;
  const mainPreview = <SubtitleText size={subtitleSize} outline={subtitleOutline} weight={subtitleWeight} color={subtitleColor}>
    {"Every story\nstarts somewhere."}
  </SubtitleText>;
  const appearanceIsDefault = subtitleSize === "standard" && subtitleOutline === "thin" && subtitleWeight === "medium" && subtitleColor === "white" && subtitlePosition === SUBTITLE_POSITION.default
    && secondarySubtitlePlacement === SECONDARY_SUBTITLE_DEFAULTS.placement && secondarySubtitleSize === SECONDARY_SUBTITLE_DEFAULTS.size
    && secondarySubtitleOpacity === SECONDARY_SUBTITLE_DEFAULTS.opacity;
  return <section aria-labelledby="subtitle-appearance-title" className={`${styles.section} ${styles.subtitleSettings}`}>
    <h2 id="subtitle-appearance-title">Appearance</h2>
    <FieldGroup className="min-w-0">
      <figure className={styles.subtitlePreviewFigure} aria-labelledby="subtitle-preview-title">
        <div className={styles.subtitlePreview}>
          <Image src="/images/subtitle-preview.jpg" alt="" fill unoptimized
            sizes="(max-width: 680px) 100vw, 680px" className={styles.subtitlePreviewImage} />
          {secondarySubtitlePlacement === "top" && <div className={styles.subtitlePreviewText} style={{ top: "8%", bottom: "auto" }}>{secondaryPreview}</div>}
          <div className={styles.subtitlePreviewText} style={{ bottom: `${subtitlePosition}%` }}>
            {secondarySubtitlePlacement === "above" && secondaryPreview}
            {mainPreview}
          </div>
        </div>
        <figcaption id="subtitle-preview-title" className="sr-only">Subtitle preview</figcaption>
      </figure>
      <Field>
        <FieldLabel asChild><span>Text size</span></FieldLabel>
        <div className="flex"><SegmentedControl label="Subtitle text size" value={subtitleSize}
          onValueChange={value => setSubtitleSize(value as SubtitleSize)} options={[...SUBTITLE_SIZES]} /></div>
      </Field>
      <FieldGroup className={styles.pairedFields}>
        <Field><Select id="subtitle-weight" label="Font weight" value={subtitleWeight}
          options={[...SUBTITLE_WEIGHTS]} onValueChange={value => setSubtitleWeight(value as SubtitleWeight)} /></Field>
        <Field><Select id="subtitle-color" label="Text color" value={subtitleColor}
          options={SUBTITLE_COLORS.map(({ value, label, color }) => ({ value, label,
            icon: <span aria-hidden="true" className={styles.subtitleSwatch} style={{ backgroundColor: color }} /> }))}
          onValueChange={value => setSubtitleColor(value as SubtitleColor)} /></Field>
      </FieldGroup>
      <Field>
        <FieldLabel asChild><span>Outline</span></FieldLabel>
        <div className="flex"><SegmentedControl label="Subtitle outline" value={subtitleOutline}
          onValueChange={value => setSubtitleOutline(value as SubtitleOutline)} options={[...SUBTITLE_OUTLINES]} /></div>
      </Field>
      <Field>
        <Slider label="Position from bottom" value={subtitlePosition} onValueChange={setSubtitlePosition}
          min={SUBTITLE_POSITION.min} max={SUBTITLE_POSITION.max} step={1} largeStep={5} format={value => `${value}%`} />
        <FieldDescription>Captions set to appear at the top stay there</FieldDescription>
      </Field>
      <FieldSet className="min-w-0 gap-4">
        <FieldLegend variant="label">Second subtitles</FieldLegend>
        <FieldDescription>Pick a second track from the Subtitles menu while playing. It uses the color, weight and outline above.</FieldDescription>
        <Field>
          <FieldLabel asChild><span>Placement</span></FieldLabel>
          <div className="flex"><SegmentedControl label="Second subtitle placement" value={secondarySubtitlePlacement}
            onValueChange={value => setSecondarySubtitlePlacement(value as SecondarySubtitlePlacement)} options={[...SECONDARY_SUBTITLE_PLACEMENTS]} /></div>
        </Field>
        <Field>
          <FieldLabel asChild><span>Text size</span></FieldLabel>
          <div className="flex"><SegmentedControl label="Second subtitle text size" value={secondarySubtitleSize}
            onValueChange={value => setSecondarySubtitleSize(value as SubtitleSize)} options={[...SUBTITLE_SIZES]} /></div>
        </Field>
        <Field>
          <Slider label="Opacity" value={secondarySubtitleOpacity} onValueChange={setSecondarySubtitleOpacity}
            min={SECONDARY_SUBTITLE_OPACITY.min} max={SECONDARY_SUBTITLE_OPACITY.max} step={SECONDARY_SUBTITLE_OPACITY.step}
            largeStep={SECONDARY_SUBTITLE_OPACITY.step * 2} format={value => `${value}%`} />
        </Field>
      </FieldSet>
      {/* same outline button with an icon as the other settings resets, so it reads as a control and not loose text */}
      <div className="flex"><Button type="button" variant="outline" size="sm"
        className="rounded-(--radius-control) aria-disabled:opacity-50 aria-disabled:hover:bg-(--surface) aria-disabled:hover:shadow-none"
        onClick={appearanceIsDefault ? undefined : resetSubtitleAppearance} aria-disabled={appearanceIsDefault}>
        <RotateCcw aria-hidden="true" />
        <span>Reset to defaults</span>
      </Button></div>
    </FieldGroup>
  </section>;
}
