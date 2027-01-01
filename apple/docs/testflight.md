# TestFlight

The TestFlight and App Store build has the bundle ID `app.navigator.apple`. Sideloaded builds (AltStore, the GitHub IPA) keep `app.navigator.apple.prototype`, so both can be installed on one device. They do not share sign-ins, settings or downloads.

The store name is "Navigator: Video Player", because another app has the name "Navigator". The name under the icon is "Navigator".

## Before the first upload

1. Accept the App Store Connect terms at <https://appstoreconnect.apple.com>.
2. In Xcode, open Settings, then Apple Accounts, and sign in to the developer account. Xcode makes the certificate and the profile during the upload.
3. In [Identifiers](https://developer.apple.com/account/resources/identifiers/list), register the App ID `app.navigator.apple`.
4. In App Store Connect, open Apps and make a new iOS app with that bundle ID.

The app and its Live Activity share the App Group `group.app.navigator.apple`. It was registered in [Identifiers](https://developer.apple.com/account/resources/identifiers/list/applicationGroup) on 2026-12-29 and assigned to `app.navigator.apple` and `app.navigator.apple.downloadactivity`. The script cannot do this: Xcode turns on App Groups for both IDs, but it does not make or assign the group. If signing fails with an App Groups error, check that both IDs still show one enabled group.

## Upload a build

```sh
apple/scripts/testflight.sh <version> <build>
```

The script builds the last commit. It leaves out changes that are not committed, and tells you so.

Use a higher build number for each upload. Apple refuses a number that it already has for that version. Add `--no-upload` to get a signed IPA only. The script needs about 4 GB of free space and deletes its files at the end.

An upload takes about two minutes. If the log stops at "Starting upload" for much longer and App Store Connect shows no build, stop the script and run it again with the same number.

## Encryption question

App Store Connect asks about encryption for each build. The account holder answers it. These are the facts:

- The app uses HTTPS, SHA and AES from Apple's system.
- FFmpeg has its own AES code (`av_aes`) for encrypted streams. AES is an industry standard algorithm that is not from Apple's system in this case.
- Nothing in the app uses a private or secret algorithm.

[Apple's table](https://developer.apple.com/help/app-store-connect/reference/app-information/export-compliance-documentation-for-encryption) asks for a French declaration for this case, only when the app is on the App Store in France. `ITSAppUsesNonExemptEncryption` is not in `Info.plist` until the account holder decides.

## Testers

- **Internal:** up to 100 people with a role in App Store Connect. No review.
- **External:** up to 10,000 people, by email or public link. Apple reviews the first build. It needs a description, a feedback email, and a server and sign-in that the reviewer can use. The group is "Public beta". The reviewer uses the public Jellyfin demo server, `https://demo.jellyfin.org/stable`, with the user name `demo` and no password. That account cannot download, and the review notes say so. Check that the server is online before you submit a build.

A build works for 90 days.

## Privacy manifest

`Navigator/PrivacyInfo.xcprivacy` gives Apple's reason for each restricted API that the app, NavigatorKit and NavigatorPlayer use. Update it when code starts to use another one. The FFmpeg and AetherEngine libraries have their own.

The [privacy policy](../../PRIVACY.md) must match the app. Update it when the app sends data to a new service.
