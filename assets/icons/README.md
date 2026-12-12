# Navigator platform icons

All platforms use the approved Spindle S11 from `assets/identity/navigator-mark.svg`. The generator preserves the original path and its even-odd fill rule so the play cutout stays transparent. The desktop tile in `source/macos-tile.svg` comes from the [original Figma design](https://www.figma.com/design/syUS8RJRTFt6hOFDr0EtdI/Navigator?node-id=602-2).

[Download the platform icons](Navigator-platform-icons.zip) or inspect the [flat exports on light and dark backgrounds](platform-preview.png). The ZIP includes the original mark at `source/navigator-mark.svg` and the layered iOS icon.

## iOS and iPadOS

Open [Navigator.icon](ios/Navigator.icon) in Icon Composer to edit the colors and material. The default icon has a white Spindle on a teal gradient. Dark appearance puts the color on the Spindle against a near-black background. Clear and tinted appearances use the same shape with less translucency to keep the cutout visible.

The foreground spans 636 pixels on the 1024 × 1024 canvas. Keep the SVG unmasked and let the system apply the corners, highlights and shadow. Edit the shape in `assets/identity/navigator-mark.svg`. The generator replaces `Assets/Spindle.svg` and preserves the settings in `icon.json`.

Xcode reads the package directly for iPhone and iPad. Expo uses a copy at `mobile/assets/images/Navigator.icon`. Run `python3 scripts/generate-app-icons.py --mobile-ios-only` after editing the package. Check the default, dark, clear and tinted previews in Icon Composer at Home Screen and notification sizes.

## Platform files

| Platform | Files | Use |
| --- | --- | --- |
| iOS and iPadOS | `ios/Navigator.icon` | Both apps use the same Icon Composer artwork. Xcode generates the icons for older systems. |
| Flat Apple exports | `ios/navigator-1024.png`, `ios/AppIcon.appiconset`, `ios/layers/`, `macos/layers/` | The general Expo fallback uses the opaque PNG. The flat exports keep the 612-pixel mark. The web touch icon is a separate 180 × 180 render. |
| macOS | `macos/Navigator.icns`, `macos/Navigator.iconset`, `macos/navigator.png` | The compatibility tile keeps its 100-pixel inset, rounded mask and shadow. Desktop packaging reads `public/logo/desktop/navigator.png`. |
| Android | `android/res/`, `android/foreground.svg`, `android/background.svg`, `android/monochrome.svg` | Android and Expo use a teal gradient background and the same white mask for the foreground and themed icon. |
| Windows | `windows/Navigator.ico`, `windows/navigator.svg`, `windows/navigator-small.svg`, `windows/png/` | The desktop app, installer and shortcuts use the ICO. Each of its 15 sizes has a separate render. |

The [Android previews](android/optical-review.png) show the round, rounded square and Play Store assets. The centered mark spans 47.5 dp on a 108 dp adaptive canvas. This keeps both diagonal tips inside the 66 dp safe circle. The adaptive layers have no baked corner mask or shadow. The Play Store export is a 512 × 512 PNG. The `android/splash/` folder retains the 1152-pixel splash mark and two previews for the retired WebView app.

The [Windows preview](windows/preview.png) shows each ICO entry at its native size. The 824-pixel tile has a 40-pixel inset and no exterior shadow. At 32 pixels and smaller, the generator enlarges the mark and omits the grain texture.

## Regenerate

Use Python with Pillow and either `rsvg-convert` or the repository's Node installation with Sharp. Run the full export on macOS with `iconutil` to refresh the ICNS file. The generator uses `source/sRGB.icc` for every PNG.

Run the following commands from the repository root. Copy the three native Apple files after generation to keep the app icon, credit tile and vector in sync.

```sh
python3 scripts/generate-app-icons.py
node scripts/generate-web-marks.cjs
node scripts/test-logo-palette.cjs
apple_assets=apple/Navigator/Assets.xcassets
cp assets/icons/ios/navigator-1024.png "$apple_assets/AppIcon.appiconset/Navigator-1024.png"
cp app/apple-icon.png "$apple_assets/credit-navigator.imageset/credit-navigator.png"
cp assets/identity/navigator-mark.svg "$apple_assets/navigator-mark.imageset/navigator-mark.svg"
python3 scripts/test-app-icons.py
```

The web script refreshes the adaptive header marks and the inline Ask Navigator symbol. The platform export refreshes the tab icons, maskable web icons, public logo, Expo assets, desktop PNG, web touch icon, previews and ZIP. Expo uses the full-bleed iOS icon as its fallback. Its launch screens use the transparent ink and white PNGs from `assets/identity/png/`.

For local changes, use `--windows-only`, `--android-only` or `--mobile-ios-only`. Run the full export before committing to keep the previews and ZIP in sync.

The test checks the original path, the play cutout, the Android safe circle, the native Apple copies, the ICO and ICNS images, and every file in the ZIP. Installed apps need a new native build to show the updated launcher icons.

## Platform references

- [Apple app icons](https://developer.apple.com/design/human-interface-guidelines/app-icons) and [Icon Composer](https://developer.apple.com/icon-composer/)
- [Android adaptive icons](https://developer.android.com/develop/ui/compose/system/icon_design_adaptive) and [Google Play icon specifications](https://developer.android.com/distribute/google-play/resources/icon-design-specifications)
- [Windows app icon design](https://learn.microsoft.com/en-us/windows/apps/design/iconography/app-icon-design) and [icon construction](https://learn.microsoft.com/en-us/windows/apps/design/iconography/app-icon-construction)
