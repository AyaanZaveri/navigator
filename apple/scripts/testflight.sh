#!/bin/bash
# Archives Navigator for iPhone and iPad and uploads it to App Store Connect.
# usage: apple/scripts/testflight.sh <version> <build> [--no-upload]
# Needs an Apple account in Xcode > Settings > Apple Accounts. See apple/docs/testflight.md.
set -euo pipefail

[ $# -ge 2 ] || { sed -n '3p' "$0" >&2; exit 64; }
version=$1 build=$2 destination=upload
[ "${3:-}" = "--no-upload" ] && destination=export
[[ $version =~ ^[0-9]+(\.[0-9]+){1,2}$ && $build =~ ^[0-9]+$ ]] || { echo "version is like 0.5.0, build is a whole number" >&2; exit 64; }

team=TB8627T3JT
repo=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
work=$(mktemp -d "${TMPDIR:-/tmp}/navigator-testflight.XXXXXX")
trap 'rm -rf "${work:?}"' EXIT

# builds the last commit, not the working files. another session can edit those during a build,
# and an uploaded build cannot be taken back.
sources=(apple assets/icons/apple) # the app icon is shared with the desktop app
git -C "$repo" diff --quiet HEAD -- "${sources[@]}" || echo "Note: uncommitted changes in ${sources[*]} are not in this build." >&2
mkdir "$work/src"
git -C "$repo" archive HEAD "${sources[@]}" | tar -x -C "$work/src"
apple="$work/src/apple"
echo "Building $version ($build) from $(git -C "$repo" log -1 --format='%h %s')"

# the app store build has its own bundle id. sideloaded builds keep the prototype id,
# so altstore testers still get their updates.
xcodebuild archive \
  -project "$apple/Navigator.xcodeproj" -scheme Navigator -configuration Release \
  -destination 'generic/platform=iOS' \
  -derivedDataPath "$work/dd" -archivePath "$work/Navigator.xcarchive" \
  -skipPackagePluginValidation -skipMacroValidation -allowProvisioningUpdates -quiet \
  COMPILER_INDEX_STORE_ENABLE=NO \
  DEVELOPMENT_TEAM="$team" NAVIGATOR_BUNDLE_ID=app.navigator.apple \
  MARKETING_VERSION="$version" CURRENT_PROJECT_VERSION="$build"

cat > "$work/export.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
	<key>method</key><string>app-store-connect</string>
	<key>destination</key><string>$destination</string>
	<key>teamID</key><string>$team</string>
	<key>signingStyle</key><string>automatic</string>
	<key>manageAppVersionAndBuildNumber</key><false/>
	<key>uploadSymbols</key><true/>
</dict>
</plist>
PLIST

xcodebuild -exportArchive -archivePath "$work/Navigator.xcarchive" \
  -exportOptionsPlist "$work/export.plist" -exportPath "$work/export" -allowProvisioningUpdates

if [ "$destination" = export ]; then
  out="$PWD/Navigator-$version-$build.ipa"
  cp "$work/export/"*.ipa "$out"
  echo "Signed IPA: $out"
else
  echo "Uploaded $version ($build). Apple sends an email when it finishes processing."
fi
