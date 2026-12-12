#!/bin/sh
# Compile icon resources only. The app bundle and signing are handled by desktop.mjs.
set -eu

root="$(cd "$(dirname "$0")/.." && pwd)"
source_icon="$root/assets/icons/apple/Navigator.icon"
destination="${1:-$root/build}"
temp="$(mktemp -d "${TMPDIR:-/tmp}/navigator-icon.XXXXXX")"
trap 'rm -rf "$temp"' EXIT

# Ask Xcode for the same layered catalog and backwards-compatible ICNS it
# would put in an app target. Never apply the Dock mask to the input SVG.
xcrun --sdk macosx actool "$source_icon" \
    --platform macosx --minimum-deployment-target 13.5 \
    --app-icon Navigator --standalone-icon-behavior all \
    --output-partial-info-plist "$temp/icon.plist" \
    --output-format human-readable-text --errors --warnings --notices \
    --compile "$temp"

for key in CFBundleIconFile CFBundleIconName; do
    if [ "$(plutil -extract "$key" raw "$temp/icon.plist")" != Navigator ]; then
        echo "Unexpected $key from the macOS icon compiler" >&2
        exit 1
    fi
done
test -s "$temp/Assets.car" && test -s "$temp/Navigator.icns" || {
    echo "Missing macOS icon resources. Use Xcode with Icon Composer support." >&2
    exit 1
}
mkdir -p "$destination"
cp "$temp/Assets.car" "$temp/Navigator.icns" "$destination/"
