---
version: alpha
name: Navigator
description: An artwork-led streaming client with compact controls, neutral surfaces, and targeted translucency.
colors:
  light:
    background: "oklch(1 0 0)"
    foreground: "oklch(0.145 0 0)"
    card: "{colors.light.background}"
    card-foreground: "{colors.light.foreground}"
    popover: "{colors.light.card}"
    popover-foreground: "{colors.light.foreground}"
    primary: "oklch(0.60 0.10 185)"
    primary-foreground: "oklch(0.98 0.01 181)"
    secondary: "oklch(0.967 0.001 286.375)"
    secondary-foreground: "oklch(0.21 0.006 285.885)"
    muted: "oklch(0.97 0 0)"
    muted-foreground: "oklch(0.50 0 0)"
    accent: "{colors.light.muted}"
    accent-foreground: "oklch(0.205 0 0)"
    destructive: "oklch(0.58 0.22 27)"
    destructive-foreground: "oklch(0.985 0 0)"
    border: "oklch(0.922 0 0)"
    input: "{colors.light.border}"
    ring: "{colors.light.primary}"
    image-outline: "oklch(0 0 0 / 0.1)"
    control-on: "oklch(23% 0 0)"
    control-track: "oklch(89.5% 0 0)"
    control-thumb: "oklch(100% 0 0)"
    control-thumb-on: "{colors.light.control-thumb}"
    control-fill: "{colors.light.control-on}"
  dark:
    background: "oklch(0.145 0 0)"
    foreground: "oklch(0.985 0 0)"
    card: "oklch(0.205 0 0)"
    card-foreground: "{colors.dark.foreground}"
    popover: "{colors.dark.card}"
    popover-foreground: "{colors.dark.foreground}"
    primary: "oklch(0.70 0.12 183)"
    primary-foreground: "oklch(0.28 0.04 193)"
    secondary: "oklch(0.274 0.006 286.033)"
    secondary-foreground: "{colors.dark.foreground}"
    muted: "oklch(0.269 0 0)"
    muted-foreground: "oklch(0.708 0 0)"
    accent: "{colors.dark.muted}"
    accent-foreground: "{colors.dark.foreground}"
    destructive: "oklch(0.704 0.191 22.216)"
    destructive-foreground: "oklch(0.637 0.237 25.331)"
    border: "oklch(1 0 0 / 10%)"
    input: "oklch(1 0 0 / 15%)"
    ring: "{colors.dark.primary}"
    image-outline: "oklch(1 0 0 / 0.1)"
    control-on: "oklch(93% 0 0)"
    control-track: "oklch(33% 0 0)"
    control-thumb: "oklch(97% 0 0)"
    control-thumb-on: "oklch(19% 0 0)"
    control-fill: "oklch(62% 0 0)"
typography:
  catalog-heading:
    fontFamily: Sunghyun Sans
    fontSize: 1.5rem
    fontWeight: 600
    lineHeight: 2rem
  settings-title:
    fontFamily: Sunghyun Sans
    fontSize: 1.5rem
    fontWeight: 600
    lineHeight: 1.22
    letterSpacing: -0.02em
  button:
    fontFamily: Sunghyun Sans
    fontSize: 0.875rem
    fontWeight: 500
    lineHeight: 1.4
    letterSpacing: -0.01em
  settings-description:
    fontFamily: Sunghyun Sans
    fontSize: 0.8125rem
    fontWeight: 400
    lineHeight: 1.5
  navigator-message:
    fontFamily: Sunghyun Sans
    fontSize: 15px
    lineHeight: 1.5rem
rounded:
  sm: 0.375rem
  md: 0.5rem
  lg: 0.625rem
  xl: 0.875rem
  pill: 9999px
spacing:
  space-1: 0.25rem
  space-2: 0.5rem
  space-3: 0.75rem
  space-4: 1rem
  space-5: 1.25rem
  space-6: 1.5rem
  space-8: 2rem
  base:
    page-gutter: "{spacing.space-4}"
  sm:
    page-gutter: "{spacing.space-6}"
  lg:
    page-gutter: "{spacing.space-8}"
motion:
  artwork-hover:
    duration: 120ms
    timingFunction: cubic-bezier(.23,1,.32,1)
  dialog-enter:
    duration: 240ms
    timingFunction: cubic-bezier(.23,1,.32,1)
  dialog-exit:
    duration: 160ms
    timingFunction: cubic-bezier(.23,1,.32,1)
  header-blur-fade:
    duration: 180ms
    timingFunction: linear
components:
  button-primary-light:
    backgroundColor: "{colors.light.foreground}"
    textColor: "{colors.light.background}"
    typography: "{typography.button}"
    rounded: 12px
    height: 2.25rem
    padding: "{spacing.space-3}"
  button-primary-dark:
    backgroundColor: "{colors.dark.foreground}"
    textColor: "{colors.dark.background}"
    typography: "{typography.button}"
    rounded: 12px
    height: 2.25rem
    padding: "{spacing.space-3}"
  text-input:
    rounded: 12px
    height: 2.75rem
    padding: "{spacing.space-3}"
  catalog-poster:
    width: 9rem
    rounded: "{rounded.md}"
  media-secondary-light:
    backgroundColor: "{colors.light.secondary}"
    textColor: "{colors.light.secondary-foreground}"
  media-secondary-dark:
    backgroundColor: "{colors.dark.secondary}"
    textColor: "{colors.dark.secondary-foreground}"
  card-metadata-light:
    textColor: "{colors.light.muted-foreground}"
  card-metadata-dark:
    textColor: "{colors.dark.muted-foreground}"
  addon-dialog:
    width: 560px
    rounded: 16px
    padding: "{spacing.space-6}"
---

## Overview

Navigator is a streaming client for finding a title, choosing a stream, and watching it. Posters, stills, and title wordmarks carry the color and personality. The Spindle mark, quiet Sunghyun Sans typography, and subtle artwork-driven Aurora give Home its identity. The Home feature blends into the same Aurora used by title detail pages. Catalog rails follow the feature, with compact labels and little card chrome. Detail routes give the artwork room to breathe, then use a readable title, a few facts, and a clear play action. Settings use smaller, tightly grouped controls. The dot field remains on Search, people, Settings, and Add-ons. Ask Navigator stays close to the current task as a compact composer with actionable results.

The YAML records selected values from the implementation. Use the referenced components and CSS variables in code. When a value drifts, check the source and update this reference with the relevant UI change.

## Navigator identity

The approved logo pairs **Spindle S11 (Type Match)** with Sunghyun Sans SemiBold and a 0.16em gap. Use the [identity assets and spacing guide](assets/identity/README.md) for new artwork. The app header, Ask Navigator controls and platform icons use the same Spindle path. The header keeps its adaptive teal palette and switches to white when teal loses contrast over artwork.

The design studies preserve the [original concepts](docs/identity/navigator-marks.html), [Spindle shapes and spacing](docs/identity/spindle.html), and [typeface comparison](docs/identity/wordmarks.html).

## Colors

The keys in `colors.light` and `colors.dark` map to CSS custom properties of the same name, with a `--` prefix. `@app/globals.css` sets app colors, with dark mode under `.dark`. `@app/layout.tsx` sets both the class and `data-theme`, defaults to dark, and supports the system preference. Colors from the layered Arc foundation yield to Navigator’s unlayered declarations where the names overlap. `--surface`, `--surface-raised`, and `--surface-muted` resolve to `--card`, `--popover`, and `--muted`. Both `--text-secondary` and `--text-muted` resolve to `--muted-foreground`.

- **Surfaces and actions.** Use `--foreground` on `--background` for reading and invert that pair for the primary Button. `--primary` is teal and supplies `--ring`, links, and selected app treatments such as the Navigator message tint. `--accent` is a neutral emphasis surface. Arc switches and sliders use the neutral `--control-*` values from `@components/arc/foundation.css`. Arc’s bundled accent presets and lavender-to-peach gradients are upstream options. Keep them out of app-wide styling.
- **Edges and inputs.** Use a 1px `--border` for structural edges and `--image-outline` for the inset edge over artwork. Dropdown group dividers span the full interior width of the menu; keep the inset on the option rows instead. Text fields use `--text-input-fill` (90% light or 70% dark `--background` mixed with transparency) and `--text-input-border` (`--border` or dark `rgb(255 255 255 / .12)`). Use the Button’s tinted destructive variant for destructive actions. Check contrast against the actual composited fill before choosing any new foreground and background pair.
- **Artwork color.** Use the persistent `@components/aurora-provider.tsx` on Home and title details. On Home, `@components/home-aurora-controller.tsx` follows the displayed hero, then the leftmost visible artwork in the top visible rail. Pointer hover and keyboard focus temporarily override that base palette; scrolling or leaving the artwork restores the current base. Reuse the latest-only palette worker and existing Aurora interpolation. Detail routes retain `@components/vibrant-aurora-background.tsx`. Other supported surfaces retain the dot field from `@components/home-gradient-background.tsx`. Keep the adaptive header logo and controls legible as artwork changes.
- **Artwork reveals.** Reveal decoded hero artwork, wordmarks, and portraits with a 300ms opacity fade using the shared artwork image. Crossfade a higher-resolution episode still over its decoded preview in 150ms. Keep cached search results, repeated account-menu images, seek thumbnails, and utility icons responsive without replaying the fade. Honor reduced motion. While a seek thumbnail loads into an empty frame, sweep a soft highlight across the whole frame after the shared 180ms placeholder delay, not a corner spinner. While a previous frame is still shown, keep it visible and slide a short rounded white segment back and forth, 3px tall and flush with its bottom edge, so the frame reads as out of date. Give it no track or ring, which would look like a playback scrubber, and only a soft shadow for contrast on bright frames. With reduced motion, use a static tint and a slow opacity pulse instead. By default, show artwork and title metadata from the selected metadata provider for add-on titles. Let users opt in to add-on metadata in Connections.

## Typography

Sunghyun Sans ships locally in weights 100–900. `--font-sans`, `--font-body`, and the historical `font-poppins` utility all use it. `--font-mono` maps to Geist Mono for monospace content. Prefer the effective app family over the upstream Arc font defaults. See `@app/layout.tsx` and `@app/globals.css`.

- Catalog section headings use semibold Tailwind `text-xl sm:text-2xl` (20px → 24px at a 16px root). Card titles use 14px medium and supporting metadata uses 12px muted. Keep the full title available to assistive technology when the visual label truncates. See `@components/media-section.tsx` and `@components/media-card.tsx`.
- Give media titles room to balance and wrap. The movie title scales from Tailwind `text-3xl` to `text-4xl` and `text-5xl` at container breakpoints. The synopsis uses 16px with relaxed leading and `max-w-prose`. See `@app/(main)/movie/[id]/page.tsx`.
- Settings use 24px semibold page titles, 16px semibold section headings, 14px medium labels, and 13px muted descriptions. Navigator message text uses 15px with 24px leading. Use tabular numerals for clocks, counts, and changing values. See `@app/(main)/settings/settings.module.css`, `@components/navigator/focus.tsx`, and `@components/player-mobile.css`.

## Layout

Start with `--page-gutter` (1rem, 1.5rem from 40rem, 2.5rem in the app shell from 64rem) and the existing `--space-*` rhythm. The shell keeps the header outside the `[data-page-scroll]` viewport. All app pages scroll behind the header. Non-hero pages start below the measured header height. On phones, Search and account controls use the same circular treatment across routes; title pages retain their Back button. Preserve native scrolling, the skip link, and safe-area and window-control insets. Keep page scrolling on the engine's scrolling thread: do not add non-passive wheel handlers to the page scroller, because main-thread work then stalls every scroll frame. The macOS app enables WebKit's aggressive tile retention, as Safari does, so retained Home surfaces do not appear blank when they scroll back into view (`desktop/src/platform/macos/webview.rs`). Leave keyboard, touch, zoom, and nested scroll controls native. Animate programmatic scrolls (carousel arrows, episode centering, transcripts) with `@lib/smooth-scroll.ts`: it keeps each engine's smooth scrolling but animates per frame in the macOS app, where WebKit's own animation runs at about 10 fps. The header aligns the Spindle mark and search at the leading edge, with the account action at the trailing edge. See `@components/layout-content.tsx`, `@components/layout-content.module.css`, and `@components/app-header.tsx`.

| Surface | Pattern to reuse |
| --- | --- |
| Home | Use full-bleed featured artwork. Below 48rem, base the hero height on the phone width and viewport height, and center the wordmark, facts, genres, actions, and slide controls. Share the artwork opacity, progressive blur, wordmark treatment, and theme-specific fade across layouts. Use a vertical lighting gradient behind the centered mobile content. Match the mobile title header with separate circular Search and account controls and a shared gap. Let Search expand toward the Home mark. Show the synopsis on desktop, where the hero keeps its left-aligned copy and `clamp(31rem, 70svh, 44rem)` minimum height. Use a 600ms artwork dissolve, fade-only title transitions, and a soft fade below the actions. Match the loading hero to the layouts with a wordmark silhouette and a subtle 3.2s opacity pulse (static with reduced motion). Full-width rails use 9rem-wide 2:3 posters, 1rem gaps, and 4px track padding for focus. A poster card that can show a textless poster shows only its final art: it keeps its plain surface until the lookup answers and the textless poster has decoded with its logo measured, then shows the poster, blur, logo, and genre together. It shows the ordinary poster only for a title with no textless poster, or after a 6s lookup timeout. Never show the ordinary poster first and then swap it. Landscape library cards with a logo follow the same rule: the backdrop, blur planes, shade and logo wait together, then fade in as one 300ms reveal. A card that mounts again reuses the decoded image, logo measurement, and painted blur, and never replays the reveal. Continue Watching matches the Expo iPad card layout: 12px radius and rail gap, 216–264px compact width and a roomy width of about 2.4 visible cards capped at 360px. Prefer a textless backdrop, with the ordinary backdrop as a fallback. Do not use a poster with embedded title text. Center a separate contained wordmark vertically and horizontally in the full artwork card, independent of the bottom metadata. Cap it at 78% of card width and 36% of the artwork height. Show the title in text if the wordmark is unavailable. Keep the upper image undimmed. Use the Expo lower blur planes and neutral charcoal tint over the actual image. Load the backdrop and both blur planes eagerly for each mounted Continue Watching card, including off-screen cards. Place the decorative 12px Play indicator, 36 × 4px progress track and episode caption in the lower leading row; put remaining minutes at the trailing edge when duration is known. See `@components/home-hero.module.css`, `@components/app-header.module.css`, and `@components/media-section.module.css`. |
| Search and people | Search and filmography grids use auto-fill columns with an 8.5rem minimum (capped at the container width) and a 9rem desktop minimum from 64rem. Keep 1rem column gaps and 1.5rem row gaps. Present search matches as each source completes. Keep the selected metadata provider’s relevance order. Add-on-only matches follow the first provider page; matching add-ons must not move or displace ranked provider results. Keep loaded matches visible while other sources are pending. Filters and facts wrap. Person profiles shift from a single column to a portrait and text from 40rem. See `@components/search-page.module.css` and `@components/person-page.module.css`. |
| Add-ons | Keep the search and filter toolbar at the page gutter and fit the catalog below it. The toolbar reuses Arc SearchField and ChipGroup with scoped 36px control heights and a 12px blur. Narrow layouts allocate 44px to search and its adjacent action. See `@components/addons-list.module.css`. |
| Libraries | Every library page shares one layout with the library chip row, so the row stays in place between libraries. The chosen chip names the library, so the page title is then only for screen readers. Show the title only when there is one library and no chip row. Put the item count at the start of the toolbar's control group, on its own line below 640px. Keep 32px between the header's search field and the chip row (the header's 20px padding and 12px of page padding; Add-ons uses the same), 24px under the chip row (or the title) and 16px between the toolbar and the grid. A pressed chip shows as current at once. The page below switches at once to a skeleton that matches the saved Posters or Landscape view: title, count, toolbar and grid. Do not wait for the server before the chip or the page changes. See `@components/library-chips.tsx` and `@components/library-loading.tsx`. |
| Title detail | Title details have one breakpoint at 54rem, where the side-by-side layout fits. Do not add a stacked tablet layout between phone and desktop. Below 54rem, use the phone layout: the hero height follows the viewport width (25rem cap on phones, up to 16:9 on wider windows) and the wordmark grows from 20rem by 4.5rem to 28rem by 6rem. From 54rem, the hero is `min(62vh, 40rem)`. Center a contained wordmark in its reserved area, then fade into the theme background before the body copy. Content overlaps the hero by 6rem or 13.5rem respectively. Movie and series details switch to a 14rem poster column at 54rem. Keep episode stills and movie collection artwork at 16:9. Hide the separate episode detail still below 54rem in both loaded and skeleton layouts; keep the series hero and episode rail. Keep Expo episode widths of 216–264px in compact rails and 216–272px in tablet rails. At 900px of available rail width, use adaptive 300–336px cards on wider web and desktop layouts. Reserve the same widths for loading placeholders and move the carousel one measured card plus its gap. Keep a sharp full-width 16:9 still and start the copy at 46% of the card width. Use the series backdrop if the still fails. Extend the real last pixel row of the fitted still into the copy area and apply the six calibrated Gaussian passes and neutral charcoal veil of the Expo glass renderer in a web worker. Cache the resulting pixels by artwork and card geometry. Eagerly request the derivative and sharp still for each mounted episode card, even off-screen, prioritizing the active episode and its nearest neighbors first; fetch small samples concurrently, reuse one warm worker, and cancel stale requests. Keep a stable dark feather beneath the material. Hold a newly decoded still briefly (up to 220ms) while its glass is actively rendering so the sharp still and calibrated glass reveal together over the gentle Expo 500ms curve without a flat gray stage. If the derivative is still pending after that window or arrives later, reveal the still over the dark feather and dissolve the late glass raster over 180ms with the same curve. Permit already displayed cached layers to attach together without a second fade. Keep the copy crisp with a light title shadow only. Align the episode title and still at the top on wide layouts, with a modest 16px inset. Reserve a three-line synopsis baseline on wide episode layouts and in the loading sample, without reserving a blank disclosure row. Maintain 20px between the detail content and the season toolbar, and 16px below the toolbar. Cap the movie and series title loading silhouette at 20rem. Use a 12px uppercase episode label, 16px title, 14px three-line synopsis and 13px facts. Keep the 1px white inset edge, no persistent selection ring, and accessible current/focus state and compact progress independent of the material. Disable the material for reduced transparency. Collection cards use a 20rem maximum width and shrink to show the next card on narrow rails. Production company logos use static 7rem by 3.5rem tiles with 12px captions that wrap. See `@components/media-page/backdrop-transition.module.css` and `@components/season-episodes.tsx`. |
| Stream selection | Display only quality filter options present in the selected add-on’s returned streams, or all returned streams when All add-ons is selected. Omit empty groups. Derive options before search and quality filtering so available choices remain stable while editing. Retain supported selections when switching add-ons and remove unavailable selections. Keep IMAX independent of dynamic range. When more streams exist than the preview shows, the “Streams” heading (with a trailing chevron) and the “View all N streams” button below the preview both open the same drawer through one Base UI drawer handle. The heading stays plain text when every stream fits in the preview. In the stream toolbar, the search field, add-on select, and Filters share the stream card fill without a backdrop blur, and the select and Filters use one slightly lighter hover and open fill. Draw format logos (Dolby Vision, Atmos, TrueHD, IMAX, HDR10+, DTS:X) in stream badges and filter chips as images tinted with `filter: brightness(0)`, plus `invert(1)` in dark mode or on a selected chip. See `@components/stream-summary.tsx`, `@components/stream-filter-popover.tsx`, and `@components/media-actions.module.css`. |
| Settings | Center a 56rem workspace with a sticky 10rem category rail, 2rem column gap, and one content panel. A single divider in the rail sets Accounts apart from the app preferences. At 760px and below, use the existing category Select above the panel. Group related fields under section headings. Use container width for paired fields (32rem in Settings). Accounts is the one place that frames each item: every service is a card in the category rail's translucent material that opens with a channel tile. The tile uses the service's own colors from its mark, an oversized tilted mark, and, at the lower left like a show title over its key art, the official mark beside the service name set in Sunghyun Sans (not the service's wordmark) with the email below. Its lower edge blurs progressively under them, as on a Continue Watching card, and a frosted Sign out sits at the trailing edge. The tile stays dark in both themes, so its text is white. Its profiles appear as 56px avatar tiles with the name below, and one foreground ring glides to the chosen profile. Run that glide as a 350ms Web Animations transform (`cubic-bezier(0.2, 0, 0, 1)`) so it stays on the compositor while the profile switch refreshes the page; Motion layout animations run on the main thread and drop frames then. Names wrap to two lines before they truncate. A small lock badge marks a PIN, and a short arc circles the avatar while the profile opens. A service that is not signed in uses the same card, with its description and a solid white Sign in action in place of the email and Sign out. Keep explanations off the cards: one muted 13px note after the cards says how the services combine and what a profile holds. See `@components/settings/settings-shell.tsx`, `@components/settings/account-settings.module.css`, and `@app/(main)/settings/settings.module.css`. |
| Mobile floating sheets | Anchor the bottom edge 8px from the viewport, matching the side gutters. Respect safe areas at the top and sides. Keep the bottom content gutter at 8px for action menus and 16px for forms. Do not reserve the bottom system inset a second time inside or outside the floating sheet. Bound the sheet to the dynamic viewport and scroll longer content. See `@components/account-ui/drawer.module.css` and `@components/arc/user-menu/user-menu.module.css`. |
| Player and Ask Navigator | Player chrome overlays the video with Back at the leading top edge and a bottom title, timeline, and toolbar. Narrow or coarse-pointer layouts wrap titles and tool groups and give toolbar buttons a 2.75rem minimum hit area. Native window insets and the Android volume exception come from the existing shell styles. Ask Navigator centers a bottom-aligned panel up to `max-w-xl` (36rem) with bounded transcript scrolling. See `@components/player-control-bar.tsx`, `@components/player-mobile.css`, and `@components/navigator/focus.tsx`. |

## Elevation & Depth

Use tonal separation and hairlines on content. Artwork sits close to the page. `--shadow-artwork` gives light-theme thumbnails a small edge lift (`0 1px 2px rgb(0 0 0 / .03), 0 6px 16px -8px rgb(0 0 0 / .08)`). Dark artwork relies on the inset edge. `--shadow-resting` supports small raised selections. Reserve `--shadow-floating` for menus and dialogs (`0 20px 48px oklch(0% 0 0 / .105), 0 3px 10px oklch(0% 0 0 / .045)` light, `0 22px 55px oklch(0% 0 0 / .34)` dark). See `@components/arc/foundation.css` and `@components/media-page/detail-artwork.module.css`.

Reuse the shared floating material for menus: 12px blur and a `--popover` tint at 98% in light mode or 90% in dark mode. Scoped player styles can use sampled-video glass. Keep the clipping and positioning boundary on the surface itself, and use the solid fallback for reduced transparency. Use the existing progressive header blur and hero fade to maintain context while protecting legibility. Use the named `--layer-*` variables for stacking, including `--layer-overlay` (50), `--layer-tooltip` (60), and `--layer-toast` (70). See `@components/arc/floating-surface.module.css`, `@components/app-header.module.css`, and `@components/player-mobile.css`.

## Shapes

The base `--radius` is 0.625rem. Tailwind radius utilities use that base: sm is −4px, md is −2px, lg is the base, and xl is +4px. YAML records their equivalents at a 16px root. Keep the related but distinct shapes already in use: 8.5px poster frames, 12px standard buttons and text fields, 14px Arc dropdowns with 8px rows, and 16px account and Add-ons dialogs. Pills mark playback actions, compact badges, tracks, and switches. Stream format badges use 6px rounded rectangles so they read as labels, not actions. Arc’s default `--radius-control` is 1.125rem and can be scoped by a component. Use the radius of the component you are extending and preserve the clipping edge around moving artwork.

## Motion & Micro-interaction

CSS timings from `@components/arc/foundation.css` run at 120ms (`--duration-instant`), 160ms (fast), 240ms (standard), and 480ms (considered). The shared Motion presets in `@components/arc/motion-tokens.ts` give indicators and thumbs a no-bounce 0.26s visual spring and panel or width changes a no-bounce 0.40–0.42s spring. Keep quick feedback on the control and reserve larger moves for changes in structure. Prefer opacity and transforms for local feedback. The dialog, artwork, and header values in YAML are concrete examples.

- **Hover and press.** Keep the media hit plane stable. The poster image scales to 1.02 on fine-pointer hover, the thumbnail surface presses to 0.98, and the circular Play action and shared Button press to 0.97. Reveal the shared circular Play button on hover and keyboard focus, and keep it visible on touch. Keep the series hero wordmark as the link to the overview without a duplicate show-name row above the episode title. Its artwork grows to 1.01 on hover and presses to 0.98 over 150ms; the link hit target remains fixed. On Continue Watching and episode cards, fade in a 25% black scrim above the complete artwork and glass but below the metadata instead of zooming the sharp image separately. On press, scale the card artwork, copy, and Play button together to 0.985 while keeping the primary hit target fixed. Keep the filled circular watched badge on glass cards, with a #dedede fill matching progress and a translucent charcoal cutout check (84% opacity) that lets a little artwork color show through. Use a solid charcoal check for reduced transparency or increased contrast. Place the episode badge in a reserved 20px trailing footer cell, clear of the progress and facts; keep the Continue Watching badge at the top trailing corner. Keep open, pressed, selected, checked, and disabled states distinct. See `@components/media-card.module.css` and `@components/ui/button.tsx`.
- **Chevrons and small nudges.** Size and weight a trailing chevron to its text. The 18px semibold “Streams” heading uses a 20px Lucide `ChevronRight` with a 2.5 stroke, centered on the cap height, and about half an em of space after the text. A 14px medium button label keeps Lucide’s 16px icon and default 2 stroke. On fine-pointer hover, the heading chevron turns to the foreground color and moves 2px forward. The heading presses to 0.97 from its center, like other buttons, and dims to 70% with reduced motion. For moves of a few pixels, use ease-out cubic (`cubic-bezier(0.215, 0.61, 0.355, 1)`), 200ms in and 150ms out. The shared `--ease-out` and `--ease-standard` curves finish most of a small move in two or three frames, so it reads as a jump. See `@components/media-actions.module.css`.
- **Chevron to arrow.** “View all N streams” rests as Lucide’s `ChevronRight` and becomes an arrow on hover and keyboard focus. Keep the chevron rigid and slide it 4 viewBox units forward. Grow the shaft (Lucide `ArrowRight`’s `M5 12h14`) backward out of the chevron’s tip on the same transform clock, so the two parts never separate or fade through grey. Do not reshape the chevron or animate path data. Use transforms only, so WebKit and the desktop app animate it the same way. The resting chevron matches the app’s other chevrons, so the hovered arrowhead is about 0.7px smaller than `ArrowRight`’s. Reduced motion shows the finished arrow without animating.
- **Focus and navigation.** The global keyboard treatment uses a 1px `--ring` outline and a 3px halo at 22% ring color. Bordered controls put the ring on the border, compound fields put it on the visible shell, and forced colors use a 2px `Highlight` outline. `@components/input-modality.tsx` and `@app/globals.css` suppress decorative pointer rings while retaining editable-control focus. Preserve native keyboard behavior, focus return, accessible names, and announcements. Use the shared skip link. Keep route headings focusable programmatically and outside the Tab order. Selecting an episode from the series overview retains the current series route ID and the episode rail's vertical position while the episode header streams in. Every episode selection preserves the episode rail’s vertical position through the loading and final detail layout. Stop restoration on user input.
- **Keyboard shortcuts and selection.** The header search supports `/` and uses a combobox with arrow navigation and active-descendant announcements. Ask Navigator uses Cmd/Ctrl+K when enabled. Segments expose `aria-pressed` and use roving Tab focus with arrow keys. Preserve Radix dismissal and focus behavior in menus and dialogs. Keep player shortcuts scoped so editing and open controls get their own keystrokes. See `@components/arc/expanding-search/expanding-search.tsx`, `@components/arc/segmented-control/segmented-control.tsx`, and `@components/keyboard-shortcuts.tsx`.
- **Copy and waiting feedback.** Copy buttons swap the Copy icon for a Check with the shared `copyIcons` treatment in `@components/addon-preview.module.css` (300ms scale and blur crossfade), then return after about 1.6s. Pair an open-ended wait, such as waiting for approval in another app, with a 16px spinning `Loader2` and `ActivityTextShimmer` text that ends in an ellipsis, as in “Loading add-on link…”. Keep the spinner static with reduced motion.
- **Preferences.** Honor `prefers-reduced-motion` in CSS and `useReducedMotion` in Motion. Shared controls use immediate state changes or short fades where appropriate. Remove scale, sliding indicators, and smooth scrolling when they convey no essential information. Where surfaces use blur, preserve existing reduced-transparency and higher-contrast fallbacks. Keep progress, focus, and status readable with effects disabled.

## Voice & Content Strategy

Write short, calm labels that name the action: “Sign in to play”, “Skip intro”, and “Reset to defaults”. Use sentence case for controls and messages, existing category names for navigation, and original capitalization for titles. Use “Continue Watching”, “Ask Navigator”, “Add-ons”, “Audio”, “Subtitles”, and “Streams” where the product uses them. Keep title metadata compact, such as `2026` and `2h 39m`. Use plain units in settings and tabular time during playback. Describe the current state and offer a specific next action when an empty result or error can be resolved. Use the existing delayed `LoadingPlaceholder` for brief waits and preserve accessible status text. See `@components/ui/loading-placeholder.tsx` and `@components/navigator/request-error.tsx`.

Omit terminal periods from headings, button labels, short toasts, standalone instructions, and status messages (“Key saved”, “Complete sign-in in your browser”). Use sentence punctuation for longer explanations and messages with multiple sentences, including error recovery instructions. Use a single ellipsis character for activity in progress (“Loading models…”). Give each setting at most one description: a single clause without a terminal period, such as “Play cached torrents from your add-ons”. Do not prefix it with “Optional” or repeat what the heading or label already says. When a flow changes the next step, replace the description instead of stacking a second line under it. Put a third-party mark inline before the name it identifies, sized just below the surrounding text (12px beside 13px descriptions). Keep errors specific and actionable. Use “sign in” and “sign out” for account actions, and “add-on” and “add-ons” for installed Stremio extensions. Preserve external product names, URLs, and supplied content.

Navigator can be quietly playful in low-stakes moments. A light, dry joke is welcome in an empty filter result, such as “Your filters were a little too powerful”, when the supporting text gives a clear next step. Keep settings, playback failures, account errors, and destructive actions direct and reassuring. Do not remove existing personality just to make the copy uniform.

## Components

Use a left chevron for Back navigation. Keep arrow icons for keyboard key labels. On narrow web pages, give Back a 40px circle and retain a 44px hit area. Use compact 32px player Back circles on desktop and 36px on touch layouts. Keep their glass fill slightly lighter than the shared player material. On the native Android player, add a 1px outline at 10% white. On native iOS, retain the system material and 44-point hit area.

| Use | Implementation |
| --- | --- |
| Buttons and links | Use `Button` from `@components/ui/button.tsx`: `primary` for the main action, `secondary` for a framed alternative, `ghost` for low-emphasis icon actions, and `danger` for destructive actions. Use `asChild` for navigation links and give icon-only buttons an accessible name. Use the existing media Play action for title routes. |
| Form fields | Compose `Field`, `Input`, and `InputGroup` from `@components/ui/field.tsx`, `@components/ui/input.tsx`, and `@components/ui/input-group.tsx`. Use Arc `Select` for a known list, `Combobox` for searchable choices, and `Switch`, `Slider`, or `NumberField` for the matching value type. Arc `Select` options have 8px block padding and a 20px line height. A one-line option stays 36px tall, and a long label, such as an add-on name, wraps with even space above and below. To match a select to nearby fields, scope `--select-trigger-surface` and `--select-trigger-hover-surface` on its trigger instead of overriding its background. See `@components/playback-settings.tsx` and `@components/playback-language-settings.tsx`. |
| Prompt toasts | For a toast that asks for an action, render `ActionToast` from `@components/ui/action-toast.tsx` with `toast.custom`: title, one description, then the actions under the text. Use one solid primary action and at most one ghost secondary action for the fallback. Keep its compact 32px buttons with 13px labels. Show a third-party mark on an action only when it names where the click goes, such as the browser logo on “Add to Chrome”. Keep plain status messages on the standard `toast()`. See `TmdbSetupToast` and `SilentAudioToast`. |
| Menus, popovers, and dialogs | Use the Arc dropdown and popover for menus and anchored editing. Use the shared `@components/account-ui/dialog.tsx` and `@components/account-ui/surface.module.css` for dialogs that follow the Add-ons and sign-in flows. Match the width to the content and leave a 2rem total viewport-width allowance. Use checkmarked radio rows for one choice and a titled dialog for tasks that need modal focus. Pass the player’s portal container in fullscreen. Keep existing `components/ui/` wrappers where feature flows depend on them. |
| Connections and credentials | Show the service’s own mark in the leading slot of its key field, as MDBList, TorBox, and TinyFish do. Keep the key link (“Get an MDBList key”) at the trailing edge of the label row. Put Save inside the field as a compact secondary button that appears only when the value differs from the saved key. Once a personal key is saved, replace the key link with a “Remove key” text button. Do not add a row of buttons under each field. A connected account shows the mark, the account name, and a muted “Connected” line, with its action below that group at the leading edge. Show a one-time sign-in code in boxes that match the PIN slots, with an icon-only copy button beside it. Style secondary text actions with the settings `keyLink` class so they align with the field edge and use the pointer cursor. Do not use a ghost Button for these, because its padding makes the text float. Keep result announcements in a visually hidden status region when the section’s own change already shows the result. Credit each third-party mark in `THIRD-PARTY.md`. See `TorboxSettings` and `ApiKeyInput` in `@components/settings/settings-view.tsx`. |
| Segments and settings | Use Arc `SegmentedControl` for a short set of mutually exclusive options and `ChipGroup` for filter chips. Keep the selected item visible in a scrollable strip. For a concrete pairing of labeled settings, segments, slider, and preview, see `@components/subtitle-settings.tsx`. |
| Navigation and media | Use `AppHeader`, its Arc `UserMenu`, and `SearchBar` for the top shell, and `SettingsShell` for settings categories. Reuse `MediaSection`, `MediaCard`, and `ArtworkImage` for browse rails and grids. Keep a details link and a separate Play button, with stable image ratios and explicit loading and missing-artwork states. See `@components/search-component.tsx` and `@components/artwork-image.tsx`. |
| Playback | Compose the shared player from `@components/ui/media-player.tsx`, `@components/player-control-bar.tsx`, and the selection and settings controls in `@components/player-selection-controls.tsx` and `@components/player-settings-menu.tsx`. Reuse scrollable menus and the responsive selection drawer. Keep subtitle text centered and outlined via `@components/subtitle-text.module.css` and keep timing editing in `@components/subtitle-timing-popover.tsx`. Preserve the shared browser and native player paths. |
| Ask Navigator | Extend the launcher, focus panel, and composer in `@components/navigator/launcher.tsx`, `@components/navigator/focus.tsx`, and `@components/navigator/composer-input.tsx`. Use `ResultCard` from `@components/navigator/result-card.tsx` for tools that return destinations or actions. Pair compact leading artwork or an icon with a title, muted metadata, and a semantic link or button. Use the existing activity and retry UI. |

On native iOS and Android, use the same width for the Chapters, Channels, Versions, and Audio & subtitles drawers. Target 46% of the safe window width in landscape and 86% in portrait. Use a 260-point minimum and cap the width at 400 points on phones or 480 on tablets. Allow narrower drawers when the safe area and edge margins require it. Use dp on Android.

Native text subtitles default to white Sunghyun Sans Medium with a thin black outline and no background box. The viewer can add a translucent or solid black box in Settings. Use the same renderer for Navigator’s playback style and the Settings preview. Apply saved size, color, outline, and background choices to text subtitles and to TV captions. Keep picture subtitles in their authored style and position. Do not read the Android system caption style or scale. Navigator's own settings decide the look, so both apps match.

On native iOS and Android, every title card uses one press-and-hold component: Swift `.titleCardMenu` and Kotlin `Modifier.titleCardMenu` (`TitleCardMenu`). This covers poster cards on Home, Search and title pages, and every Library cell in poster, landscape and list views. A tap opens the title. A hold lifts the card onto the plate with Go to Movie or Go to Series and Play. A collection has only Go to Collection, because it has nothing of its own to play. Do not give a title card its own context menu, and do not ship a title card that does not hold. Continue Watching and episode cards keep their own menus, because they offer Resume and Remove.

On native Android, press and hold a card or menu trigger to open its menu. Keep the finger down, drag onto an enabled row, and lift to select it. Keep the highlight visible across dividers and move it to the next row when the finger reaches it. Lifting on a divider leaves the menu open. Keep tap selection available and use instant highlight position changes with Reduce Motion. The lifted card starts exactly over the held one and is opaque from the first frame, its plate stays around it as it grows, and it returns with no overshoot. When the lifted card adds artwork, such as a channel's logo, show the artwork whole or not at all. Never crop it on the way.

## Native sheets and drawers

These rules apply to the Swift app (`apple/`) and the Kotlin app (`android/`). Both apps keep the same content, order, and wording. Each app keeps its own platform's container and buttons, so the two sheets do not look identical.

| Part | iOS and iPadOS | Android |
| --- | --- | --- |
| Container | The system sheet with its own glass and detents | `FloatingSheet`, or `FloatingDrawer` from the trailing edge on wide windows |
| Close | `SheetCloseButton` in the toolbar | A drag handle, a tap outside, or Back. Do not add a close button to a bottom sheet |
| Title | Inline and centered in the toolbar | Leading, in the `sheetHeading` role |
| Quiet action | A toolbar button such as Edit. `SheetConfirmButton` ends the mode | `PillButton` with `compact = true` and `PillKind.secondary` beside the title |

### Order and emphasis

- **Put the content first.** The first and largest item must be the thing people came to use. A shortcut or bulk action must not look like the first row of a list.
- **Give each sheet one strong action at most.** Use the filled, inverted pill only for the answer to the sheet, such as Watch channel. Edit, Done, Clear, and Hide all stay quiet.
- **Explain a mode once.** Put one short note under the search field and above the rows. Put a bulk action at the end of that note as a semibold text button with a 48dp (44-point) target or larger. Align its label with the trailing marks of the rows below.
- **Start at the top.** When a sheet enters an editing mode, show the note. Do not keep the old scroll position.

The Edit groups sheet is the reference: `LiveGroupSheet` in `LiveGroupSheet.kt` and `LiveTVScreen.swift`.

### Words

- Say what people get, not what they lose. Write “Choose the groups to show in the guide and Search”, not “Hidden groups do not show”.
- Name the sheet for the task, such as “Edit groups”.
- Keep the visible label short and make the spoken label complete. “Hide all” reads as “Hide all groups”.
- During a search, change the note to a count, such as “3 groups found”. The bulk action then acts only on those results, and its spoken label gives the count.

### Information sheets

- Put small artwork, such as a 72 by 48 channel logo, beside a short group of two lines. Do not leave empty space under it.
- In Live TV, the channel's name has the line over the program's title, in the guide and over video. It is there first and keeps its place while a program loads or changes. Never let the name and the title change places. Search is the exception: people type the name of a game or a show, so that name leads its row, with the time and the channel under it.
- A game leads its information sheet with the art of both teams, because the sheet is about the game and not about a channel. The art is the top of the sheet itself: it goes to the edges, under the bar or the handle, and fades into the sheet. Do not put it in a card. Center the text under it. Over video the art takes the place of the channel's logo, at the same height.
- A small tile with artwork is a picture of its own, like a poster, so it is the same in light and dark mode. Artwork that is the ground of a sheet is a part of the page, so give it a calmer version in light mode: lighter and with less color, not only a white layer on top.
- Over video, take the logo's size from the text beside it: one line of the title and the line over it. Put the channel's name and facts such as the picture quality on that line as plain text, not in a pill. Do not draw the tile's edge line there. That line is for tiles on a page.
- When controls stay on screen while a stream loads, let the progress bar be the loader. Do not add a spinner or a second loader in the center. Keep every button in its place and disable the ones that cannot work yet.
- Give the two lines different weight. The name uses `bodyMedium` in the foreground color. The time uses `caption` in the glass gray. Keep them close, with no extra spacing.
- Give the main title the full width below that group. Then put the action, then the description.

### Glass

- Let artwork color the glass, but keep its shapes and brightness out of the text. On Android, the shared material shows 20% of the page's brightness and 50% of its color, under a 36dp blur. On iOS, use the system glass.
- Change the shared material (`GlassSurface.kt`), not one sheet. Sheets, drawers, frosted menus, and Ask Navigator use it together.
- Text that sits directly on glass uses `foreground`, `glassMutedForeground`, or `glassDestructive`. The ordinary muted gray and red are for solid surfaces. On Android, `ListHeader` and `ListFooter` choose the correct color in a sheet.
- Keep that text at 4.5:1 or better over any page color. `LayeredMaterialTest` checks this on Android. Run it when you change the tint, the color share, or a glass text color.

### Motion and shadow

Both apps use these values. On Android they are in `Motion.kt` and `GlassShadow` in `GlassSurface.kt`. Use them, and do not write new numbers for one surface.

- **Side drawers** open with a 0.45 s spring and close with a 0.3 s spring, both with no bounce. A drawer that is let go keeps the speed of the finger.
- **The dim** behind a player drawer is 30% black. It fades in over 0.3 s and out over 0.2 s. The Library filters panel has no dim, so the page stays readable.
- **Dark glass over video** has one soft shadow: black at 18.5%, 17 points of blur sigma, 8 points down. It is about 9% at the edge of the panel. Give it 40 points of clear room, because a popup or a fading layer cuts what is drawn outside it.
- **The player** fades out over the page in 0.2 s when it closes. An Android phone turns back to portrait instead, and the system dissolves the picture into the page.

### Before you finish

Look at the sheet over colorful posters and over a plain page. Check dark mode, light mode, Liquid Glass off, and 200% text.

## Do's and Don'ts

- **Do** start with the closest live route and reuse its components, CSS variables, and interaction states. Treat local exceptions and older duplicate primitives as implementation context. Read production components before copying examples from `app/states/`.
- **Do** let artwork and the main action establish hierarchy. Give labels, status, and focus a predictable position across loading, selection, and narrow layouts.
- **Do** preserve scrolling and native insets. For new UI, check long titles, missing artwork, both themes, keyboard access, touch targets, and preference fallbacks using the project’s existing validation workflow.
- **Don’t** surround every poster, row, or settings section with a framed card. Avoid heavy shadows, a fixed movie-style hero on browsing pages, and saturated fills on routine controls.
- **Don’t** add a new font, global token, fixed-width wrapper, or parallel component kit to solve a local variation. Avoid hover-only actions, layout-shifting press feedback, and decorative motion on controls used repeatedly.
- **Don’t** use CSS `mask` to tint artwork inside an element that scales on press. Chromium-based browsers draw masked content again at a different size when the pressed element gets a transform layer, so the artwork shrinks separately from its container. Use an image with a CSS filter or an inline SVG.
- **Don’t** stack monotonous rows of labels, fields, and buttons in Settings. Prefer an icon, an inline action, or a state change over another line of text, and keep actions next to what they affect instead of floating at the far edge.
