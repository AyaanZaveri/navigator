# Navigator design system (Apple)

The native app keeps the look and feel of the Expo app, which is archived at
the `archive/expo-app` tag. This guide
lists the shared tokens, components and shell APIs, and the rules every
screen follows. The code lives in `Navigator/DesignSystem`, `Navigator/Shell`
and `Packages/NavigatorKit`.

## Rules

- Lay out from the window size, never the device. Read `LayoutMetrics` from
  a `GeometryReader` and branch on its width. Do not check
  `UIDevice.userInterfaceIdiom`. iPad split view, Stage Manager and rotation
  then work with no extra code.
- Use Sunghyun Sans for every piece of text. Apply a type role with
  `.navigatorFont(_:)`. Do not use `.font(.system(...))` or `Font.system`.
- Use Lucide icons for in-app icons, through `LucideIcon`. SF Symbols appear
  only where mobile uses them too: the tab bar and native context menus.
- Gate iOS 26 and tvOS 26 APIs with `#available(iOS 26, tvOS 26, *)` and give
  them a fallback. The components below already do this for Liquid Glass.
- Keep accessibility identifiers stable. Maestro flows and other agents rely
  on them. Each component lists the identifiers it sets.
- On tvOS, let the focus engine drive. Buttons use the system focus styles
  there, and nothing depends on touch gestures alone.
- Clip filled artwork with `.clipped()` and also give it
  `.contentShape(Rectangle())`. `clipped()` only clips drawing. Without the
  content shape, an overflowing image takes taps meant for its neighbors.
  `ArtworkImage` does this for you.

## Tokens

All tokens live in `Navigator/DesignSystem/Tokens`.

### Palette

`Palette` mirrors the CSS variables in `mobile/global.css`, with a light and
a dark value for each color.

| Token | Use |
| --- | --- |
| `background`, `foreground` | Page fill and text |
| `brand` | Navigator mark in ink on light surfaces and white on dark surfaces |
| `card`, `popover` | Raised surfaces |
| `primary`, `primaryForeground` | Accent fills (teal) |
| `secondary`, `secondaryForeground` | Quiet fills such as chips |
| `muted`, `mutedForeground` | Placeholders and helper text |
| `accent`, `destructive`, `border`, `input`, `ring` | As on mobile |

Nested groups hold colors for specific places:

- `Palette.OnArtwork`: text drawn on artwork (`title`, `metadata`,
  `separator`, `description`, `dotActive`, `dotInactive`).
- `Palette.Action.colors(for:)`: the View and Play pills. The pill inverts
  the theme: light glass with dark text in dark mode, and the reverse.
- `Palette.Resume`: Continue Watching cards, which stay dark in both themes.
- `Palette.scrim` for artwork scrims.

### Spacing, radii and control sizes

| `Spacing` | Points | | `Radius` | Points |
| --- | --- | --- | --- | --- |
| `xxs` | 2 | | `small` | 6 |
| `xs` | 4 | | `medium` | 8 |
| `s` | 8 | | `large` | 10 |
| `m` | 12 | | `card` | 12 |
| `l` | 16 | | `largeButton` | 14 |
| `xl` | 20 | | `surface` | 16 |
| `xxl` | 24 | | `plate` | 22 |
| `xxxl` | 32 | | | |
| `huge` | 48 | | | |

`ControlMetrics` holds control sizes: `minHeight` 48 (every touch target),
`compactHeight` 40, `railHeight` 44, `pillMinWidth` 128, `pillPadding` 24,
`iconSize` 20, `filterHeight` 36 and `chipHeight` 24.

### Motion

`Motion` holds the shared curves: `reveal` (300 ms ease-out for artwork),
`revealTile` (300 ms with a soft start, for channel logos: a flat tile of
color looks like a blink on the ease-out curve), `revealGentle`, `layerDissolve`, `select`, `pressIn` and `pressOut` (card
press springs), `buttonPressIn` and `buttonPressOut`, `segment` and `expand`.
`cardPressScale` is 0.97. Check `accessibilityReduceMotion` before you
animate; the components here already do.

### LayoutMetrics

`LayoutMetrics(size:)` or `LayoutMetrics(container: proxy)` turns a window
size into layout values. `init(container:)` adds the vertical safe areas back,
so a full-bleed hero measures the whole window.

| Property | Meaning |
| --- | --- |
| `isRoomy` | Width of 720 points or more. Bigger section titles. |
| `isWide` | Width of 768 or more, or landscape at 720 or more. Leading hero copy. |
| `gutter` | Side margin for the current width |
| `heroHeight`, `heroCopyWidth`, `logoSize` | Hero geometry |
| `heroPadding`, `heroBottomGap`, `heroIdentityGap` | Hero spacing |
| `posterWidth`, `continueWidth`, `railSpacing` | Rail card sizes |
| `sectionTitleRole` | `.title` when roomy, `.sectionTitle` otherwise |
| `LayoutMetrics.isTV` | True on tvOS |

## Typography

Navigator uses Sunghyun Sans everywhere, the same four faces as mobile:
`NavigatorFace.regular`, `.medium`, `.semibold` and `.bold` match
`font-nav`, `font-nav-medium`, `font-nav-semibold` and `font-nav-bold`. The
font files and their license ship in `DesignSystem/Fonts` and
`DesignSystem/Licenses`.

### Applying a role

```swift
Text(item.name)
    .navigatorFont(.cardTitle)
```

`.navigatorFont(_:)` is the one way to style text. It sets the face and size,
the letter spacing and the line height, and scales all three with Dynamic
Type along the role's text style. The line height works as it does in React
Native and CSS: lines sit `lineHeight` apart, and half the extra leading sits
above the first line and below the last. A one-line label is as tall as it is
on mobile. Apply it to a `Text` or a one-line label. A container gets the
outer leading once, not once per child.

For a run inside an interpolated `Text`, use the role's `font`:

```swift
Text("\(verb) \(Text(detail).font(TypeRole.actionDetail.font))")
```

`RootView` sets `TypeRole.body.font` as the default, so text without a role
still uses Sunghyun Sans.

### Roles

Sizes and line heights come from `mobile/tailwind.config.js` (Tailwind 3.4
defaults through NativeWind) or from the inline mobile style.

| Role | Face | Size / line height | Tracking (em) | Mobile source |
| --- | --- | --- | --- | --- |
| `largeTitle` | SemiBold | 30 / 36 | -0.025 | Tab root titles, `text-3xl` |
| `pageHeading` | SemiBold | 28 / 34 | | "Sign in to Jellyfin" |
| `code` | SemiBold | 44 / 52 | 0.12 | Quick Connect code (native only) |
| `title` | SemiBold | 24 / 32 | -0.025 | Section titles on roomy windows, `text-2xl` |
| `sectionTitle` | SemiBold | 20 / 28 | -0.025 | Section titles on compact windows, `text-xl` |
| `headline` | Medium | 18 / 28 | | Settings group titles, `text-lg` |
| `body` | Regular | 16 / 24 | | The `Text` default, `text-base` |
| `bodyMedium` | Medium | 16 / 24 | | List labels |
| `heroDescription` | Regular | 16 / 22 | | Hero overview on wide windows |
| `synopsis` | Regular | 15 / 23 | | Title page overview |
| `notice` | Regular | 15 / 20 | | Inline errors |
| `action` | SemiBold | 17 / natural | | View and Play pills, `text-[17px]` |
| `actionDetail` | Medium | 17 / natural | | "S1 E3" after the verb |
| `control` | Medium | 14 / 20 | | Ordinary buttons, `text-sm` |
| `cardTitle` | Medium | 14 / 20 | | Poster titles |
| `cardSubtitle` | Regular | 12 / 16 | | Poster year and type, `text-xs` |
| `metadata` | Medium | 14 / 20 | | Hero facts, compact |
| `metadataWide` | Medium | 15 / 20 | | Hero facts, wide |
| `footnote` | Regular | 13 / 18 | | Continue Watching captions |
| `caption` | Regular | 14 / 20 | | `variant="muted"` helper text |
| `chip` | Medium | 12 / 16 | | Badges and chips |
| `wordmarkFallback` | Bold | 30 / 36 | -0.025 | Hero title without a logo |
| `detailWordmarkFallback` | SemiBold | 32 / 37 | -0.025 | Title page title without a logo |
| `resumeWordmarkFallback` | SemiBold | 20 / 24 | | Continue card title without a logo |
| `navigationTitle` | SemiBold | 17 / natural | | Navigation bar titles |
| `tabLabel` | SemiBold | 10 / natural | | Tab bar labels |

"Natural" means the face's own line height, 1.2 times the size. Mobile gets
the same from an arbitrary size such as `text-[17px]`.

Derive a variant with `role.face(.bold)` or `role.size(18)`. `size(_:)` keeps
the line height ratio. On tvOS every role scales by 1.7 for the viewing
distance, so do not pass TV sizes yourself.

### Playback subtitles

Keep text subtitles in Sunghyun Sans Medium with a black outline. There is no
background box by default; the viewer can choose a translucent or solid one.
Use the outline as the main contrast edge. Combine the outline and text fill into one compositing group before applying a single
centered black shadow at 30% opacity with a 1-point radius. Do not apply a
shadow to each outline copy. Keep the Thin, Strong and None outline choices.
None disables both the outline and shadow. Use the same renderer in playback
and the subtitle appearance preview. Picture subtitles keep their authored
appearance.

### Bars

`BarAppearance.apply()` runs once at launch on iOS. It sets Sunghyun Sans on
navigation bar titles, large titles, bar button text and tab bar labels. The
Liquid Glass tab bar ignores the `UITabBarItem` proxy, so the fonts go on a
`UITabBarAppearance`. tvOS keeps the system tab bar font for now.

## Icons

Use `NavigatorMark(size:)` for the Spindle S11 mark in Ask Navigator. Its
template image is a copy of [the approved SVG](../../assets/identity/navigator-mark.svg).
Keep the full square canvas and the transparent play cutout. The mark uses
`Palette.brand` in Ask's own messages and `Palette.foreground` on controls
(the account pill and the title page's Ask button), so it reads as an icon
beside the other bar icons.

Standard icons come from `lucide-react-native` 1.82.0, the version the
Expo app pinned. Each icon is drawn as a SwiftUI shape, so the
stroke width stays live:

```swift
LucideIcon(.play, size: 20, filled: true)
LucideIcon(.arrowRight, size: 20, strokeWidth: 2.25)
```

- `size` is the frame in points. The 24 point Lucide grid scales to fit.
- `strokeWidth` is in grid units, as in Lucide, so it thickens with the size.
  The default is the icon's own (2, or 1.75 for the seek glyphs).
- `filled` also fills the outline, like mobile's `fill={color}`.
- The color comes from `foregroundStyle`.
- Icons hide from VoiceOver. Label the control that holds them.

`Lucide` (in NavigatorKit) has one case per icon that mobile imports,
including the player's icons and the custom `seek10Backward` and
`seek10Forward` glyphs from `mobile/components/playback/player-icons.tsx`.

### Adding icons

`scripts/generate-lucide-icons.mjs` regenerates
`Packages/NavigatorKit/Sources/NavigatorKit/LucideIcons.swift`. It scans
the pinned package for `EXPO_ICONS`, `EXTRA_ICONS` and `SPORT_HEADINGS`.
The script also includes paths from Lucide 1.98.0 for five sports and from
Lucide Lab 0.25.0 for cricket, tennis and handball. It copies Lucide's ISC
license to `DesignSystem/Licenses/Lucide-LICENSE.txt`.

For a new sport, check Lucide and Lucide Lab first. If neither has a suitable
icon, compare a few designs at heading size. Use Lucide's 24 by 24 grid,
2-unit stroke, round caps and round joins. Use the same paths in both apps.

Run it from the repository root:

```sh
npm pack lucide-react-native@1.82.0 && tar -xzf lucide-react-native-1.82.0.tgz
node apple/scripts/generate-lucide-icons.mjs package
```

You can also set `LUCIDE_DIR` to the package path.

To add an icon, add its name to
`EXTRA_ICONS` in the script. `SVGPath` in NavigatorKit parses the path data
(every SVG command, including arcs) into a `CGPath`.

## Components

### Glass

- `.glassSurface(in:tint:interactive:appearance:fallback:)` draws native
  Liquid Glass on iOS 26 and tvOS 26. It falls back to a solid fill on older
  systems, with Reduce Transparency, or when the Liquid Glass setting is off.
  Use `interactive: true` only on controls.
- `GlassGroup { ... }` wraps nearby glass shapes in a `GlassEffectContainer`
  so they blend.
- The `usesLiquidGlass` environment value tells you which look is active.
  `RootView` sets it from `LiquidGlassPolicy`.

### Buttons

| API | Use |
| --- | --- |
| `.pillButton(.action, minWidth:)` | The one prominent pill per view, usually Play: 48 points high, inverted glass |
| `.pillButton(.secondary, minWidth:)` | The quieter glass pill next to it, such as View on the Home hero |
| `ViewActionLabel()` | "View" with a trailing arrow |
| `PlayActionLabel(verb:detail:isLoading:)` | Play icon, verb, optional detail, spinner |
| `.navigatorButton(_ variant:, size:)` | Ordinary buttons from `mobile/components/ui/button.tsx` |
| `.glassIconButton(compact:)` | Round glass icon buttons such as Back |
| `.cardButton(pressScale:scale:)` | Media cards: the 97% press scale |

`navigatorButton` variants are `primary`, `secondary`, `outline`, `ghost`,
`destructive` and `link`. Sizes are `regular`, `small`, `large`, `icon`,
`compact` and `compactIcon`. On tvOS all of these use the system focus
styles.

### Sheets

Follow [Native sheets and drawers](../../DESIGN.md#native-sheets-and-drawers)
for order, emphasis, words and glass. The Android app follows the same rules.
On iOS:

- Use the system sheet and its toolbar. `SheetCloseButton` closes it and
  `SheetConfirmButton` confirms or ends an editing mode.
- Put a mode's note in the section header, with its bulk action at the end.
  Set `.textCase(nil)` on the header.
- Give the list `.id(editing)` when a mode adds a note. A kept list holds its
  scroll place and hides the note under the search field.
- Use `Palette.foreground` or `Palette.glassMutedForeground` for text on the
  sheet's glass.

### Artwork

- `ArtworkImage(url:)` or `ArtworkImage(sources:)` loads server artwork into
  its frame. Cold images fade in over 300 ms. A failed load retries twice and
  then shows a film icon (`symbol: false` turns the icon off).
- `ProgressiveArtwork(url:quality:identity:)` draws a backdrop that sharpens
  toward the top, with precomputed blur planes and the theme scrim. Use
  `.full` for title headers, `.carousel` for hero slides and `.resume` for
  Continue Watching.
- `TitleWordmark(url:title:plainTitle:slot:alignment:canvasWidth:fallbackRole:fallbackColor:)`
  fits a title logo in its slot the way mobile does, and falls back to text
  in `fallbackRole` when there is no logo. In light mode the logo sits on a
  white wash, so `Wordmark.treatment(_:light:)` decides how it draws: a pale
  colorless logo (white, gray or cream, under 5% colored ink by chroma)
  draws with its lightness inverted, in near-black ink.
- A colored or mid-gray logo (`Wordmark.wantsPlainVariant`) is replaced in
  light mode by the title's plain logo, so
  every logo reads as the same ink. Pass `plainTitle` (a `PlainLogoTitle`
  with the IMDb ID) to allow this. `PlainLogos` makes one TMDB request for
  the title's logos, measures up to 6 `w92` thumbnails at once, and uses the
  best voted (English first) all white (inked) or all black one
  (`Wordmark.isPlain`). The answer is kept per title on the device. The hero
  looks up every slide ahead of time, 3 titles at once. The lookup starts
  with the primary logo, and a colored logo stays hidden until it answers
  (at most 4 s), so neither the colored logo nor the text title shows
  first. It needs a TMDB token or a connected Seerr.
- Title headers use `ArtworkURL.textlessHeader` for [TMDB images with no language](https://developer.themoviedb.org/docs/image-languages).
  Keep ordinary posters and backdrops out of the same list. An image in
  memory can appear before the preferred image loads. For an untagged
  backdrop or an offline copy, `CheckedBackdrop` checks for lettering
  on the device before display. It keeps only the colors if no image passes.
- The hero and cards hand their title's IMDb ID to the title page in
  `TitleArtwork`, so the page finds the saved plain logo on its first
  frame. A page opened without it passes `waitsForPlainTitle` while its
  details load, and a colored logo stays hidden until the ID arrives.
- When a catalog page turns into the library page (the title is in the
  library), it hands over the logo it shows, so the logo does not blink or
  change size.
- `.prefetchesTitle(_:item:artwork:)` on a card gets its title page ready
  while the card is on screen, for every metadata source (TMDB, Cinemeta,
  Jellyfin). `TitlePrefetch` loads, once per title:
  - a catalog title's provider details (unless saved on the device) and
    whether the library has it. A title the library has then opens straight
    as the library page, with no catalog page first;
  - a library title's first page load (`TitleModel.warm`), which the page
    draws on its first frame;
  - the page's logo, decoded, and a lighter copy of its backdrop
    (`ArtworkURL.preview`, 1280 pixels wide), downloaded to disk only. The
    backdrop is decoded, with its blur planes, when the card is pressed
    (`cardPressBegan`), so the press and the zoom hide the work and a screen
    of backdrops never fills memory;
  - in light mode, the plain logo.
- Cards that appear together ask the server for their details in one request
  (`TitleItemLoader`). `/Items/{id}` looks up a title's streams first on some
  servers, which takes seconds, so a page asks for its item by ID in a list.
- It loads the details of 8 titles at a time, top to bottom, with the art
  behind them, drops cards that left the screen and keeps 120 requests at
  most. It starts nothing new while an open page loads. Logos have their own
  small cache in `ImagePipeline`, so large backdrops never push them out.
  `MediaCard`, `ContinueCard` and the Library grid use it. The grid waits
  until a scroll rests, and skips the Rotten Tomatoes score.
- The art of an open page loads on its own connection (`urgent` in
  `ImagePipeline`), so it does not wait behind the posters of the screen it
  came from. Its backdrop draws the lighter copy first and the full size over
  it.
- A page shows no text title while a logo may still come (`waitsForLogo`).
  The place stays empty and the logo fades in. The text is only for a title
  with no logo in any source. An address that answered "not found" is skipped
  for an hour (`ImagePipeline.isMissing`).
- A TMDB logo wider than 1280 pixels loads as the 1280 pixel copy. Some
  originals are 14,000 pixels wide and 12 MB.
- TMDB logos are PNG only: an SVG (Severance's best voted logo) cannot be
  decoded.
- With no plain logo or no token, a colored logo draws as it is, with its
  own colors. Nothing darkens or outlines it. Dark logos, opaque tiles and
  dark mode also draw as they are.
- `ImagePipeline.shared` owns decoding, the memory cache and the blur and
  wordmark analysis. Views rarely need it directly.

### Labels

| API | Use |
| --- | --- |
| `MetadataLine(parts:)` or `MetadataLine(facts:)` | Facts joined by bold dots. A `MetadataFact` can carry a Lucide icon. |
| `Badge(text:variant:icon:)` | Small rounded labels |
| `DetailChip(text:icon:filledIcon:)` | Glass fact chips on title pages |
| `ShimmerText(text:role:)` | Loading text with a moving highlight |
| `SectionHeader(title:metrics:)` | Rail headings in the right role for the width |
| `PageDots(count:index:select:)` | The hero dot rail on glass. Supports scrubbing. Sets `hero-dots`. |

### Media

- `MediaCard(item:width:showType:titleLines:)` is a poster card. It opens the
  title page with a zoom transition. Sets `poster-<id>`.
- `.titleCardMenu(_:cornerRadius:onOpen:open:preview:)` is the press and hold
  for every title card. The card lifts onto the plate with Go to Movie or Go
  to Series and Play. A collection (`TitleCardTarget.collection`) has only Go
  to Collection. `MediaCard` and `LibraryCell` use it, so do not add a second
  context menu to a title card. Sets `poster-menu-details` and `poster-menu-play`.
- `ContinueCard(item:width:)` is a dark 16:9 resume card with a progress row
  and time left. Tapping it plays. Sets `continue-<id>`.
- `HorizontalRail(items:metrics:card:)` lays out a horizontal rail.
- `MediaSection(title:id:metrics:items:card:)` adds the heading. Sets
  `rail-<id>`.

### Inputs and layout

- `.navigatorField(focused:)` styles a `TextField` or `SecureField` like
  `mobile/components/ui/input.tsx`.
- `FlowLayout(spacing:lineSpacing:alignment:)` wraps views onto new lines.

## Haptics

Read `HapticsService` from the environment and play a `HapticFeedback`:

```swift
@Environment(HapticsService.self) private var haptics
haptics.play(.impact)
```

The kinds are the cases of `HapticFeedback` in NavigatorKit. A swipe that passes
evenly spaced marks, such as the half hours of the live TV guide, uses
`HapticDetent` and ticks until the fling stops, as a picker wheel does.
`HapticThrottle` keeps the ticks at least 70 ms apart, so a hard fling does not
buzz. A move the app makes, such as the Now button, stays quiet.
`.haptic(_:trigger:)` plays one when a value changes. Nothing plays while
the Haptic feedback setting is off, and tvOS has no haptics.

## Settings

`AppSettings` (NavigatorKit) is in the environment. It holds `appearance`
(system, light or dark), `hapticsEnabled` and `liquidGlassEnabled`, all
saved in `UserDefaults`. `NavigatorApp` applies the appearance to the whole
window.

The Settings tab, the licenses pages and the metadata key editor are iOS
grouped lists, as in the Settings app. Build them as a `Form` of `Section`s
with `.groupedList()` on the form and `.groupedRows()` on each section
(`DesignSystem/Components/GroupedList.swift`). Use `ListHeader` and
`ListFooter` for section text in sentence case, `Toggle` for on and off
values, a menu `Picker` for a short set of choices, and
`NavigationLink(value: RoutePush(...))` for a row that opens a page, so it
gets the system chevron. Put explanations in the section footer, not in the
row. The list sits on the iOS grouped background (`Palette.groupedBackground`,
pale gray in light mode), and each section is an inset card with rounded
corners in `Palette.groupedRow`. Keep the gray: iOS uses it to mark
settings and forms, apart from white content pages. Rows keep the system side margins and do not touch
the screen edges. On windows wider than 680 points the rows stay in a
680-point column.
Settings uses the system large title, not `ScreenHeader`. Sign out sits
alone at the end in red. A metadata key opens `MetadataCredentialView`
(`Route.metadataCredential(id:)`), which saves from the navigation bar.
The Playback sections (`PlaybackSettingsSection`) sit between General and
Metadata. Autoplay next episode is saved on the Jellyfin server and shows
only when signed in; a failed save puts the old value back. The skip and
still watching menus and online skip timings use `PlaybackPreferences`.
Each online provider row reuses its logo and name from `BundledLicense`.

## Shell and navigation

### Tabs

`MainTabView` uses the system `TabView` with Home, Library, Downloads and
Search on iOS (Home, Search and Settings on Apple TV). On iOS, mobile uses
native tabs (`NativeTabs`), which are the floating Liquid Glass tab bar on
iOS 26; the custom floating pill is Android only. The system `TabView` is
that same bar. It becomes the top tab bar on iPad and Apple TV.
`.tabViewStyle(.tabBarOnly)` keeps iPad from turning it into a sidebar.

Library, Live TV, Downloads and Search share `tabRootTitle`. No page in a
tab shows the system navigation bar: when a title page is dragged away, iOS
brings the bar of the page under it back at once, over the page in hand.
Give a page its buttons with `tabBarRowControls`. A phone has them on a
44-point row beside the title and leaves 12 points above the first controls.
On regular-width iPad windows, the selected tab identifies the page.
Keep the heading for VoiceOver. Center the buttons on the tab row.
Anchor the account pill to the trailing edge of the grid. Leave 12 points
between it and View options or Channel groups. If the pair would leave
less than 12 points beside the tabs, move the page menu to the leading
edge of the grid. A collection keeps Back and its name at the
leading edge and View options at the trailing edge.

Leave 24 points from the tabs to the first controls or posters. The system
reserves 20 points, and `TabRootBar.contentGap` adds four. Leave 32 points
from the chips or search field to the Library grid or Search results.
On wide iPads, the search field spans half the poster columns, rounded
down, up to four. Reserve room for the filters before the user types.

A long row of choices that comes from the server (libraries, channel groups)
is `FilterChip`. At the top of a tab it is `compact`: 36 points tall
(`filterHeight`) in a 48-point touch target, in a row with `filterChipRow()`,
so the page starts higher. A chip in a pane or a sheet keeps 48.

A short set of fixed choices is `SegmentedControl`. Search uses it for All,
Movies, TV shows and Live TV. On a phone it is as wide as the search field. On
a wide screen it stands beside the field: at least 360 points, and on iPad it
ends on a poster edge. The track is 44 points of glass, or 52 beside the field,
so the two capsules have one height. The thumb has 4 points around it on every
side and the fill of a selected chip.
Every part has the same width, so labels never move and nothing changes size
when the choice changes. When a finger holds the thumb, it grows into the lens
of the tab bar and follows the finger. With Liquid Glass off or before iOS 26
the thumb slides and stays solid. The control stays on screen while a search
loads and keeps its choice while the viewer types. Clearing the field returns
to All for title filters. Live TV and Sports keep their selection.

With Live TV available, the fourth segment has a Lucide chevron. Select Live TV
and tap it again to choose Live TV or Sports. Keep the query when the mode
changes. With an empty field, Live TV lists all visible channels under
Channels. Keep hidden groups out and preserve the guide selection. Place Browse
sports beside the heading. Sports shows chips for the sports in the guide. With a query, Sports shows All, Live now,
Today and Tomorrow. Use the existing compact chips and game rows.

A chip whose label has a mark of its own needs no check (`checks: false`). Live
TV's groups have the flag or the icon that the group list gives them
(`LiveGroupMark`). The fill shows the selected one, and the row never moves.

Search has a Live TV filter and a few Live TV rows over the titles, only on a
server with live TV. A phone has three rows, so the titles stay on the first
screen. A wide screen has two lines of two or three columns. From the first
letter they are there as a skeleton with "Titles" under it. Nothing opens over
titles that are already on screen: an answer that comes late waits in the Live
TV filter. When nothing is on now and a title has the name that was typed, the
titles come first and the rows are under them.

Search for any sport to see games grouped by competition. For example, cricket
can show IPL, Big Bash League and Women’s Big Bash League. Tennis can show
Wimbledon or the United Cup, even for sessions without player names. A search
for MMA can show UFC bouts. When the guide gives no evidence of a specific
competition, keep the game under its sport. Sections with a live game come
first. A direct competition search shows only that competition in the games
section.

In All, one section shows six rows on a phone or three lines on a wide screen. When
there are several sections, each shows three rows on a phone or two lines on a
wide screen. "Show all" opens Live TV with that section first. In Sports,
one section shows every game. With several sections, "Show all" expands the
selected section in place.

`LeagueHeader` shows a Lucide or Lucide Lab outline beside a sport's
name. The icon uses the heading color and measures 1.15 times the text size.
Leave 8 points between the icon and the name.

Use the urn for The Ashes, the glove for boxing and the fist for MMA.
For a league, use its real logo. If its lettering would disappear, use the
heading color for that theme (the mono flag in the logo registry).
Use the sport icon when the logo is missing,
fails to load or does not suit the current theme. The box is as wide as the logo
itself, so the logo starts where the rows do and the name is 8 points after it.
A narrow logo is 1.2 times as high as the name's text size. A wide one is lower,
so that all look equally large (`SportsLeague.Logo.size`).

A `LiveSearchRow` is a 112 by 63 logo tile with the name that fits the search.
That is the program's name, or the channel's when the viewer typed a channel.
The second line is as large as the name, in gray and regular weight. It starts
with the time: "19m left · VORN 1" for what is on, and "9:00 PM · VORN 1" for
what comes later. An end time alone leaves the math to the viewer. The rows are the
channels of that name, what is on now, the next program, then other channels. A
channel with "No Game Today" comes last. "Show all 25" in the header opens the
Live TV filter, which has the same rows. Channels with the same name and logo
add their country to the name, never a badge.

What is on has a progress bar on its picture (`LiveTileBar`): 4 points high,
6 from the bottom and 8 from the sides. The logo or the crests are in the middle
of the room over it and at most 70% as high (`LiveTileBar.tallest`), so a tall
one is as far from the bar as from the top edge. On a channel's tile the bar has the logo's own color when it reads there
(`LogoTile.barColor`), such as red on a white tile. Else it is light, or dark on
a light tile. The tile stays clean, because a blur or a shade smears small
letters and turns white gray. Game art gets the Continue Watching blur and the
poster shade under the bar, which stays light: a game has two sides. A logo that
is a picture from edge to edge gets the shade and stays in its place. The
minutes and the bar change with the clock, and rows for later have no bar.

A game is one row, with its two teams as art in the place of the logo
(`LiveRowPicture`, `LiveGameArt`). The second line says how many channels have
it, and the live player has the art beside the title at 16:9.
For individual matches and games without two known teams, Search shows the
sport icon. Use a TV icon for a channel without a logo. Center the icon in
the space above the progress bar. The guide keeps the channel name.

The art is the two teams' colors, which flow into each other like water, with
each team's second color at its edge, a fine grain, and the two crests on top.
`MatchupGround` in NavigatorKit is the formula of the colors, so they are there
at once and a crest that loads later only adds itself. A crest that would be
lost on its color gets a thin line, white or black. A tile is a picture of its
own, as a poster is, so it is the same in light and dark mode and over video.
In the program sheet the art is the top of the sheet itself (`shape: .sheet`):
it runs under the bar to all three edges and fades into the sheet, and the text
under it is centered. It is not a card. Only there light mode has a palette of
its own: the same hues, lighter and with less color, because the full colors
are too strong on a white sheet.
`LiveGameDrawing` draws each pair once for each size and mode, off the main
thread. Android has the same numbers and draws the same picture, so change both.

A held search row lifts on a card plate, as the Library's list rows do. The row
has no ground of its own, and the shadow of a bare row shows through its text.

The bar holds Home, Library and Downloads. Search has the search role, so
on iOS 26 it sits in its own circle at the trailing end of the bar, as in
Apple's apps, and at the trailing end of the iPad top bar. Apple TV keeps it
as a plain tab. The tab bar has no badges.

Live TV is a fourth tab after Library, shown only when the server has a live TV
library (`LiveTVModel.isAvailable`). It is not a chip in Library: a viewer
finds a title by name and a channel by the clock. A server without live TV
keeps the three tabs. The answer is saved per account, so the bar does not
change shape at launch. Home has no channels: the hero never features a
program, and favorites are one tap away in this tab.

In the guide a logo and its programs are one strip: 3:2 tiles as in the
player, no gap between a tile and its programs, and 4 points between programs
and between rows. Programs slide under the tile. The strip has the channel's
color from end to end (`LogoTile.guideTint`): the program that is on takes all
of it, later programs about half, and the part that has aired a richer shade,
so now is the first thing to see. A black, white or rainbow logo gives grays
in the same three steps. Emerald means selected, so the rows do not use it:
one emerald mark in the time header points at now.

A logo keeps its own colors on a dark shade of its main hue, and all of it has
to read there. A small word in that hue gets lighter, with the same hue and
chroma, until it has 4.5:1 (DRAMA under HBO). A shape, large lettering or a
word in another hue stops at 3:1. The tile gets darker only while a word is
still lost, and its row gets darker with it, so the logo and the part that has
aired stay one piece.

The channel's name has the first line of its row, semibold at 72%, with the
start time beside it. The program's title has the second. The name keeps its
place at the logo while programs load, scroll and change. Each program clips
the name to its own bounds. This keeps the gap between programs clear and
lets a press or hold scale the visible letters with the program. When the guide
bounces at the start, the time moves with the name and keeps the same gap.

The loading state is the guide itself with empty tiles and bars for words,
never a separate skeleton page, because the times are known before the
channels are. What arrives on screen fades in over the cell that stood for it
(`Motion.revealTile`). The pinned logo and the row tint appear together.
If the guide reuses a row, a late logo cannot replace the new channel's logo.
The guide loads schedules up to 160 rows ahead. With Automatic on an
unmetered connection, it also prepares up to 800 nearby logos on disk,
for channels that IPTV-EPG has no logo for. A white logo takes the channel's own
color, which is saved by channel and not by file.

A group never opens empty. The rows of the last group stay for up to 1.2
seconds, stepped back to 40%, and the new ones dissolve in over them with their
logos and colors. The last four groups are kept, so the way back is at once.

The title, the groups and the times stay, and the rows run under them
(`PinnedOnTop`). They dissolve there, as results do under Search's field, so
the guide has no line under the times.

A search in this tab filters the guide itself. The field takes the place of the
group chips, 44 points tall with a round close button beside it, so the times
and the rows do not move. Each letter swaps the rows at once, with no dissolve:
a fade on every key would never end. The rows keep everything they have in the
guide. A later program that fits has the full color of its row and the semibold
title, as the one that is on has. If nothing before it fits, the guide opens at
its time, and the header has its Now button. A row whose program is hours to the
right looks like a mistake, so it is left out, and "Show later programs" under
the rows opens them in Search, where each card has its time.

The live player opens from the selected row. The background uses the team or
athlete colors from the matchup tile. When the player shows a channel logo,
it uses the channel color. The guide fades to these colors at 40% over black
while the phone turns. Once the phone settles, the controls fade in and the
colors brighten toward the bottom of the screen. The channel name stays above
the title, followed by the picture size
and frame rate. On a channel change, the same glow sits over the dimmed last
picture. The three blur layers from a title page soften the picture from the
middle down. After 5 seconds the old picture fades into the dim background
and the glow stays in place. The progress bar shows that the channel is
loading. Closing the player fades through black.

The live player has the film player's drawers. Channels takes the place of
Chapters: the same button icon, a picture row (`DrawerRow` with
`.channel`) and a list that opens at the current row and closes on a choice.
Unlike Audio & subtitles, it opens while a channel loads or after one breaks,
since that is when a viewer wants another channel. A row stays at two lines:
the channel, then `ProgressCapsule` and the program in one gray. No channel
numbers, favorite marks or next program, so more channels fit on screen.

A control on a drawer's title line is a `PlayerDrawerButton`: the same
interactive glass as the buttons over the video. The timing buttons stay flat,
since they are part of a row. `PlayerDrawerSizes.titleButtonInset` places it,
because an iPhone's drawer has the display's large corner and a bare icon at
the rows' edge looks pushed into the curve.

Ask Navigator is an action, so it opens from the account pill (`AccountPill`:
the mark and the inset avatar in one glass capsule of two 44-point slots, at
the top trailing edge of every tab) and from the round
button across from Back on title pages (`AskTitleControl`). Both call the
`openAskNavigator` environment action, which is nil when Ask is off or not
supported, so the buttons hide.

The tab items set `tab-home`, `tab-live-tv`, `tab-library`, `tab-downloads`, `tab-search`
and, on Apple TV, `tab-settings`.

### Routes and the router

Every destination is a `Route` (NavigatorKit): `.movie`, `.series`,
`.episode`, `.licenses`, `.license(id:)` and `.player`. Screens never build
`NavigationLink`s to concrete views. They ask the router:

```swift
@Environment(AppRouter.self) private var router
router.open(.title(for: item), zoomSourceID: "poster-\(item.id)")
```

- `open(_:zoomSourceID:)` pushes on the selected tab. `.player` presents the
  full-screen player through `PlaybackController` instead.
- `popToRoot(_:)` pops a tab. `reset()` clears every stack on sign out.
- `tab` is the selected tab.

Each tab owns a `NavigationStack`. `RouteDestination` maps a `RoutePush` to
its screen, hides the tab bar on iOS and draws `Palette.background` behind
the page with `.navigationBackground()`.

### Zoom transitions

Mark the tapped view with `.zoomSource(id, cornerRadius:)` and pass the same
ID to `router.open`. The destination zooms out of it on iOS. tvOS and Reduce
Motion skip the zoom. Use it for cards only. The Home hero uses the standard
push: it spans the full width from the top edge, so a zoom back to it only
crops the title page to the hero's height.

### Licenses

`LicensesView` lists `BundledLicense.all` as a grouped list, one section
per group (Navigator, Playback, Images, Fonts and components, Swift packages
in place of JavaScript packages, then Data and services). Each row starts
with the entry's logo in a 24-point square (`CreditLogoView`), so the names
line up. `LicenseView` shows the logo larger, then the version, license and
a View source code row, then each license file in its own section.
`BundledLicense.reflow(_:)` joins the hard-wrapped lines of each paragraph
so the text wraps to the screen. List only what the app links, bundles or
calls.

- To add software, put its license text files in `DesignSystem/Licenses`
  and add a `.software(...)` entry with its group, version, source URL and
  logo.
- To add a service, add a `.service(...)` entry with what Navigator uses it
  for, its website, its logo and a note. Put any attribution the service
  requires in the note. When the service licenses its data, also give
  `dataLicense` and `licenseURL`: the page shows a Data license row and a
  View data license link. The list row still shows what Navigator uses
  the service for.
- When a service's terms prohibit use of its logo, use a `.monogram` tile
  instead. Use service logos only to identify the service. The skip timing
  rows use the web credit artwork at 20 points in a 24-point column.
- A logo is a `credit-<id>` image set in `Assets.xcassets`: an SVG with
  `preserves-vector-representation` when the owner publishes one, else a
  180-pixel PNG. Use `.color` for a logo in its own colors (give a black or
  white mark a dark appearance variant), `.appIcon` for a square app icon,
  and `.symbol` or `.monogram` when no logo exists. Add the logo's source and
  license to `CreditLogos-NOTICE.txt`.

## Testing

Maestro flows live in `apple/maestro`:

- `sign-in-demo.yaml` signs in to the public demo server.
- `sign-in-server.yaml` signs in to any server. Pass the address, user and
  password with `-e NAV_SERVER=...`, `-e NAV_USER=...` and
  `-e NAV_PASSWORD="$(cat <file>)"`. Never write a password into a flow.
- `rotate-home.yaml`, `title-rotate.yaml` and `rotate-hero-page.yaml` check
  rotation.
- `play-title.yaml` opens the first hero title and plays it. Playing records
  progress on the server, so run it only against the demo server.
