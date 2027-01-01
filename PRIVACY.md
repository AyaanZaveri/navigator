# Privacy policy

**Last updated: December 24, 2026**

This policy is for the Navigator apps for iPhone, iPad and Android. "We" means Ayaan Zaveri, who makes Navigator.

## The short version

- Navigator plays media from your own Jellyfin server. It has no Navigator account.
- We do not collect your personal data, your library or what you watch.
- The apps have no ads and no tracking. We added no analytics or crash reporting.
- Your sign-in and settings stay on your device.
- To show title details, artwork and skip buttons, the app asks a few other services directly. You can turn off most of them.
- On Android, Google's on-device AI software sends Google technical data about how it runs. It does not send your questions.

## What stays on your device

| Data | Where it is kept |
| --- | --- |
| Your server address, user name and access token | The Keychain on iPhone and iPad, encrypted storage on Android |
| Keys and sign-ins you add for Seerr, TMDB and MDBList | The same place |
| Settings, and guide choices such as hidden groups | App storage |
| Artwork, title details, skip timings and generated chapter names | App storage, as a cache |
| Videos you download | App storage |

Navigator uses your password to sign in. It does not save your Jellyfin password.

Your phone may include app settings in its own backup, such as iCloud Backup or Google backup. That backup is between you and Apple or Google. We cannot see it.

## Who the app talks to

The app sends these requests straight from your device. They do not pass through us. As with any web request, each service can see your IP address.

### Servers you connect

- **Jellyfin.** The app sends your sign-in, what you play, your progress, your favorites and your device's name. Your server needs these to work and to list your devices. The person who runs the server can see them.
- **Seerr**, if you connect it. The app sends your sign-in, your searches and your requests.

If your server's address starts with `http://`, the connection is not encrypted. Use `https://` when you connect from outside your home.

### Services for details, artwork and timings

| Service | What the app sends | When | How to turn it off |
| --- | --- | --- | --- |
| [Cinemeta](https://www.stremio.com) | Title IDs, and some searches | When you open a title or browse outside your library. It fills gaps for the other sources too | You cannot turn it off |
| [TMDB](https://www.themoviedb.org/privacy-policy) | Title IDs and searches, with your own TMDB token | When you add a token. Without one, the app can still load artwork from TMDB, such as posters from Seerr | Remove the token |
| [MDBList](https://mdblist.com) | Title IDs, with your own key | When you add a key for ratings | Remove the key |
| [SkipDB](https://skipdb.tv), [TheIntroDB](https://theintrodb.org), [IntroDB](https://introdb.app) | Title IDs, season and episode numbers and, for some, the runtime | When you play a title. On by default | Settings, online skip timings |
| Public channel logos (jsDelivr, Imgur, Wikimedia) | The address of the logo file | When you use live TV and your server's logo is small or missing | Choose your server as the source for channel logos |
| [IPTV-EPG](https://iptv-epg.org) | The country of the guide | When you use live TV | Choose your server as the source for channel names, logos and guide |
| [GitHub](https://docs.github.com/en/site-policy/privacy-policies/github-general-privacy-statement) | Public checksums, the athlete rosters and the photo index if they change, and the file address for each player photo shown. The app matches player names on your device. It sends no guide text, searches or viewing history to GitHub. | The app checks for updates at most once a day on an unmetered connection when live TV is available. Photos load when a match appears. | You cannot turn it off |
| Team and league logos and country flags (mostly ESPN) | The address of the logo file | When a live TV search shows a game or a league | You cannot turn it off |

We do not send these services your name, your server's address or your Jellyfin account. Each service handles requests under its own policy.

## Checks for text in artwork

If a provider does not identify text-free artwork, Navigator checks the backdrop on your device before it shows the title logo. Apple devices use Vision. Android uses Google’s ML Kit, which also reports usage and diagnostic data as described below. Navigator does not save the words it finds.

## Ask Navigator and chapter names

Ask Navigator and generated chapter names use the AI model on your device: Apple Intelligence on iPhone and iPad, or Gemini Nano on Android. Your questions and your subtitles are not sent to us, to Apple or to Google for this. When an answer needs title details, Navigator looks them up with the services above.

On Android, these features use Google's ML Kit. Google says that ML Kit processes your input on the device. It also says that ML Kit sends Google data for diagnostics and usage: device and app details, identifiers, performance, input and output sizes, settings and error codes. We do not receive this data. See [Google's ML Kit terms](https://developers.google.com/ml-kit/terms) and [Google's privacy policy](https://policies.google.com/privacy).

## What we can receive

- **From Apple or Google.** If you get the app from them, they can give us install counts and crash reports. This depends on your device's settings for sharing data with developers.
- **From TestFlight.** If you test a beta, Apple sends us your crash reports, basic device details and any feedback or screenshots you submit. Apple can also show us your name and email address if we invited you by email. See [Apple's TestFlight privacy notice](https://www.apple.com/legal/privacy/data/en/test-flight/).
- **From you.** If you open an issue on GitHub or write in our Discord server, we see what you post.

We use this only to fix and improve Navigator and to answer you. We do not sell it or share it with advertisers.

## Keep or delete your data

- **Sign out** to remove your Jellyfin sign-in from the device and end the session on your server. Your downloads stay until you delete them.
- **Remove a key or disconnect Seerr** in Settings.
- **Delete the app** to delete its settings, caches and downloads. On iPhone and iPad, sign out and remove your keys first, because iOS can keep Keychain items after you delete an app.
- **Watch history** is on your Jellyfin server. Delete it there, or ask the person who runs the server.
- **Feedback you sent us.** Ask us to delete it and we will. We keep it only as long as we need it to fix the problem.

We have no Navigator account or database, so there is no other data for us to delete.

## Children

Navigator does not knowingly collect data from anyone, including children. What a person can watch depends on the server they connect to.

## The website and desktop app

The Navigator website is a separate product. It uses Vercel Web Analytics and Speed Insights to count visits and measure speed. This policy does not cover the website, the desktop app or copies of Navigator that other people host.

## Changes

If this policy changes, we update this page and the date at the top. The [history of this file](https://github.com/AyaanZaveri/navigator/commits/main/PRIVACY.md) shows every change.

## Contact

[Open an issue on GitHub](https://github.com/AyaanZaveri/navigator/issues/new). Issues are public, so leave out private details such as tokens and server addresses. For a private request, use **Send Beta Feedback** in TestFlight.
