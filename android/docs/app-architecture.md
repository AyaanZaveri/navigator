# App architecture: the `:app` module

`:app` is the Compose shell for the Android port. It uses the finished `:core` module (package `app.navigator.core`) for all data, settings and sessions. The Swift app in `apple/Navigator/` is the behavior spec. `DESIGN.md` and `mobile/DESIGN.md` are the design rules.

## Container

`NavigatorApplication` creates one `AppContainer` at startup. The container owns:

| Property | What it is |
| --- | --- |
| `appModel` | Session, phase (`launching`, `signedOut`, `signedIn`) and the Jellyfin service. |
| `appSettings` | `AppSettings` from `:core`, on a SharedPreferences `SettingsStore`. |
| `metadataSettings` | `MetadataSettings` from `:core`. |
| `playbackPreferences` | The signed-in user's `PlaybackPreferences`. |
| `http` | The shared OkHttp client (`NavigatorHttp.default`). |
| `imageLoader` | The Coil image loader: 64 MB memory, 512 MB disk cache. |

There is no Hilt. Get the container in one of three ways:

- In a composable: `LocalAppContainer.current`.
- From a `Context`: `context.appContainer`.
- In a ViewModel factory: `viewModel { MyModel(appContainer) }`, which reads `CreationExtras.appContainer`.

`AppContainer.create` also sets the platform seams from `:core`: `SecureStore.default` (Android Keystore AES-GCM), `StartupCache` and `SkipTimingCache` folders under the cache directory, and `SkipTimingProviders.appVersion`.

Haptics go through `LocalHaptics.current.play(HapticFeedback.selection)`. It respects the haptics setting.

## Theme

Wrap content in `NavigatorTheme(...)`. `MainActivity` does this at the root and applies the appearance setting (system, light or dark).

- Colors: `NavigatorTheme.palette` (`Palette`, Swift token names such as `background`, `mutedForeground`, `groupedRow`, `onArtwork.title`). `FixedPalette` holds colors that do not change with the theme. Surfaces are neutral. Teal (`brand`, `primary`) appears only where the Swift app uses it.
- Type: `TypeRole.<role>.style`, for example `TypeRole.largeTitle.style` or `TypeRole.metadata.style`. All roles use Sunghyun Sans. Use `TypeRole.body.size(17f)` to change one value.
- Spacing and shape: `Spacing`, `Radius`, `ControlMetrics`.
- Layout: `rememberLayoutMetrics()` gives the gutter, hero sizes, poster widths and `isRoomy` for the current window.
- Motion: `Motion.reveal()`, `Motion.segment()`, `Motion.pressIn()` and the other specs. Check `NavigatorTheme.reduceMotion` and drop scale or movement when it is true. Press scale is `Motion.cardPressScale` (0.97).

Text is sentence case. Put every string in `res/values/strings.xml` and read it with `stringResource`.

## Components

All live in `app.navigator.ui.components` and keep the Swift names.

| Component | Use |
| --- | --- |
| `PillButton`, `PlayActionLabel` | The 48dp capsule action buttons on heroes and title pages. |
| `NavigatorButton` | Primary, secondary, outline, ghost, destructive and link buttons. |
| `GlassIconButton` | A round icon button. `contentDescription` is required. |
| `Modifier.cardButton` | Media card press: 0.97 scale, no ripple. |
| `Modifier.cardMenuButton` | A card with press-and-hold actions: it shrinks over the 350ms hold, then lifts onto a frosted plate over the blurred page with its menu (mobile `card-menu.tsx`). |
| `AnchoredMenu`, `MenuChoice`, `MenuItem`, `MenuNote`, `MenuDivider` | The menu that opens at its trigger (mobile `anchored-menu.tsx`) and the shared menu rows. Use them instead of a Material `DropdownMenu`. |
| `MenuOverlayHost` | The layer above every page where both menus draw. `RootView` installs it once; the player stays outside. |
| `BackControl` | The left chevron on pushed pages: a 40dp circle in a 48dp target. |
| `TabRootHeader`, `Modifier.tabRootTitleLine`, `TabRootTitle` | The header row of Home, Library and Downloads (pinned on Library and Downloads, where the large title keeps its size as the page scrolls): one 48dp line 6dp under the status bar (the title pages' gap), with the account pill's end on the grid's gutter. Home has no title but puts its pill on the same line, so the pill stays still between tabs. |
| `LucideIcon` | Any Lucide icon from `core`'s `Lucide` enum. |
| `ArtworkImage` | Coil image with fade-in, retries, a placeholder and the inset outline. |
| `Modifier.liquidGlass`, `rememberGlassBackdrop`, `LocalGlassBackdrop` | iOS 26 liquid glass (lens, blur, rim and shadow) on Android 13 and later, from the vendored Kyant0/backdrop in `ui/components/backdrop`. Record the page with `Modifier.layerBackdrop` and draw glass only outside the recorded content, or the glass samples itself. The tab bar and the Search circle use it. Header controls (Back, the account pill, Library's view options, the stream controls) use `Modifier.controlGlass`: liquid glass over the page a screen records and provides as `LocalControlGlass` (Home's hero, title, downloaded title and stream pages, after the enter slide), else their fill with `Modifier.liquidGlassRim`. Pills, round buttons and other glass surfaces inside page content (`PillButton`, `GlassIconButton`, the Download pill, `DetailChip`, stream cards (at half strength, through the `alpha` parameter; their badges take no rim), `FilterChip`, the hero dots, a resting capsule `NavigatorTextField`) scroll inside the recording, so they never take the lens: they add `Modifier.glassRim`, the rim only while the setting is on. Menus float above the page, so they take the full lens: `MenuOverlayHost` records the page in a wrapper of its own while an anchored menu is open (`MenuOverlayState.glass`), and a held card menu records its own blurred, dimmed backdrop, so its glass matches what shows around it. Menus pass `shadow = false` (they draw `menuShadow`) and `MenuGlassBlur`, so the shapes behind the rows read only as color. Key a control that passes a blur target on `rememberUsesLiquidGlass()`; and the bar's selection indicator lifts into a lens with `GlassPillMotion` and `GlassSelectionPill` (`ui/components`), which `SegmentedControl` shares; check `liquidGlassAvailable` and the "Liquid glass" setting (`rememberUsesLiquidGlass`), and keep the Haze material as the fallback. Rebuild a surface (`key`) when it switches between glass and Haze: swapping Haze into a live modifier chain hangs in Haze's position walk. |
| `Modifier.glassSurface`, `HeaderSurface` | Frosted surfaces, glass page controls (Back, the stream controls) and the header scroll edge blur (Haze blur on API 31+, solid fill below). |
| `MetadataLine`, `Badge`, `DetailChip`, `SectionHeader` | Labels. |
| `NavigatorTextField` | Text field on a `TextFieldState`. |
| `GroupedList`, `groupedSection` | Settings-style grouped lists. |
| `NavigatorMark` | The Navigator logo mark. |
| `Modifier.focusRing` | Focus ring for clickables that pass `indication = null`. |
| `MediaCard`, `PosterCardSkeleton`, `ContinueCard` | Poster and Continue Watching cards: press scale, held card menu, TalkBack custom actions. |
| `Modifier.titleCardMenu`, `rememberTitleCardMenu`, `TitleCardMenuHost` | The press and hold for every title card: Go to and Play, or Go to collection for a box set (`TitleCardTarget.collection`). `MediaCard` and `LibraryCell` use it, so do not build a second held menu for a title card. |
| `HorizontalRail`, `MediaSection` | Keyed `LazyRow` rails that start at the gutter and snap to cards. |

Press feedback follows Material: buttons, menu items and the player's drawer
and speed menu rows show a bounded ripple. A selected row also keeps its fill
and check, because the ripple only confirms the touch. Media cards keep the
0.97 press scale with no ripple. Never combine a ripple with a press scale.
| `ProgressiveArtwork`, `ArtworkScrim` | Backdrops with masked blur planes toward the bottom and the readability scrim. |
| `TitleWordmark` | A title logo fitted to its slot by visible ink, with the light-mode plain logo and the text fallback. |
| `FlowLayout` | A wrapping row on `FlowRow`. |
| `rememberTitlePrefetch` | Warms a card's title page while the card is composed. Returns the `onPressBegan` callback for `cardButton`. |

`ImagePipeline.shared` (blur derivatives, logo measurements), `PlainLogos.shared` and `TitlePrefetch.shared` mirror the Swift singletons. `AppContainer.create` installs the first two; they are null in previews. Poster crops (`PosterCrop.url`) are image URLs that a Coil fetcher on the shared loader makes. The title screen sets `TitlePrefetch.shared.page` to its own backdrop, logo and first-load rules.

Every component has a `@Preview`. Each interactive one has a 48dp touch target.

For a frosted surface over scrolling content, mark the content with `Modifier.blurTarget(target)` and provide the target through `LocalBlurTarget`. The tab shell already does this for tab screens.

Use `HeaderSurface` for a header that stays on screen. Give the list top padding equal to the full height of the surface. Content starts below the header and scrolls under it. On Android 12 and later the surface uses one blur with an 8dp radius in light mode and 24dp in dark mode.

- Title, stream, Library, Downloads and Settings pages use `HeaderEdge.hard`. Include 16dp (`Spacing.l`) under the controls and pass `fade = Spacing.l`. The surface fades in over 200ms when the content reaches the controls. A hairline (`palette.border`) marks the edge.
- Live TV and Search use `HeaderEdge.pinned`. In light mode the surface follows the scroll offset and brightens behind the bottom controls. The blur fades only in the gap below them, 4dp below the guide times and 16dp below the search controls. Keep the first row clear. Dark mode uses the hard edge.

Measure the bar with `onSizeChanged` before `statusBarsPadding`, so its height takes in the status bar. Tab roots show their title with `TabRootTitle`, which keeps its large size as the page scrolls. Settings and its pages use `SettingsBar`: The edge comes in after 16dp of scroll, so content never slides under Back unblurred. Settings keeps a large title in the list that fades as it slides under the bar, and the bar shows the title at its middle as the edge comes in, so one title always shows; the pages under it keep an inline title after Back.

Haze cannot sample the player's video, because the video draws through a `SurfaceView`. For glass over the video, use `Modifier.videoGlass(tint, fallback)` from `ui.player.components`. `PlayerScreen` provides a `PlayerBackdrop` through `LocalPlayerBackdrop`. While a control or menu shows, the backdrop copies the video with `PixelCopy` into a bitmap at 1/8 size. It copies once per frame during playback and a few times after a seek while paused. Each glass surface blurs its slice of that copy (20dp, API 31+) under a dark veil. Without a copy, or below API 31, the surface draws its solid fallback fill.

## Router

`AppRouter` owns the selected tab, one back stack per tab and playback. Get it with `LocalAppRouter.current`.

| Call | Result |
| --- | --- |
| `open(route, zoomSourceID, artwork)` | Pushes a `Route` on the selected tab. `Route.Player` starts playback instead. |
| `pop()` | Pops the top page. Returns false at the root. |
| `goBack()` | System Back: pop, else go to Home, else false. |
| `select(tab)` | Selects a tab. On the current tab it pops to the root, or emits on `reselections` at the root. |
| `popToRoot(tab)` | Clears one tab's stack. |
| `tab`, `stacks` | `StateFlow`s to read with `collectAsStateWithLifecycle()`. |
| `playback.request` | The current `PlaybackRequest`. The player screen will read it. |

Pushed pages open above the tabs and cover the tab bar. They use Material Shared Axis Z (280ms) and shrink with predictive back on Android 14 and later.

Every predictive back uses the same motion as a title page. The surface shrinks and moves with the finger over the still surface behind it. When back completes, it is thrown off the edge from its last frame. To give a new surface this motion, wrap it in `PredictiveBackContent` (or `PredictiveBackPose`), call `LeavingPages.attach` on its preview, and draw `LeavingPages.Overlay` above it. The stream page and the phone filter pane do this.

Sheets and drawers use `PanelBack` and `PanelBackHandler` instead. The panel and its content shrink together as one object, then the panel closes by its own edge: a sheet down, a drawer to the side. `FloatingSheet`, `FloatingDrawer` and `PlayerDrawer` already do this.

Tab screens must keep their last row clear of the floating tab bar:

```kotlin
LazyColumn(contentPadding = PaddingValues(bottom = LocalTabBarClearance.current)) { ... }
```

`LocalTabBarClearance` is zero on pushed pages. There, use `rememberLayoutMetrics().endClearance(bottomInset)`.

## Screens

Each screen is one file with a KDoc that says what to build.

| Screen | File |
| --- | --- |
| Home | `ui/home/HomeScreen.kt` |
| Search | `ui/search/SearchScreen.kt` |
| Downloads | `ui/downloads/DownloadsScreen.kt` |
| Settings | `ui/settings/SettingsScreen.kt` |
| Title page | `ui/title/TitleScreen.kt` |
| Sign in | `ui/signin/SignInScreen.kt` (a sheet, shown from Home and Settings) |

`RootView` restores the session and shows the tabs. Signed out, the tabs still show, and Home and Settings offer sign in.

### Add a screen

1. Create the composable in its feature folder, with a `@Preview`.
2. If it is a new `Route` case, add it in `core` (report this, because it changes a `:core` API).
3. Map the route in `ui/navigation/RouteDestinations.kt`, in `RouteDestination`.
4. Open it with `router.open(Route.X(...))`.

## Tests

Run these from `android/`:

```sh
./gradlew :app:assembleDebug :core:test --console=plain
./gradlew :app:testDebugUnitTest --console=plain
```

App unit tests use JUnit 5 and run on the JVM. They cover the secure store, the settings store, haptics, the router and the tab bar metrics. Put new tests in `app/src/test/kotlin/`.
