# Nekö

Nekö is an Android 8+ media player for local folders. It indexes photos and videos in the folder you choose, including nested folders. Optional adult websites are disabled by default and restricted to adults. Their availability varies by network.

[Download signed APKs](https://github.com/joy-arz/neko/releases/latest)

## Controls

- Shuffle is the default. A new launch starts a fresh shuffle. Returning from the background keeps your place. Choose **Shuffle again** in the device library for a new order. Switch between Feed and Browse with the top pill. The grid icon opens the library. Switching screens preserves your place.
- In the library, choose **Shuffle**, **Newest** (last modified, unknown dates last), or **Name A–Z**. Nekö remembers the order for each root folder.
- Use **Find a file** to search filenames. Combine **Videos** or **Photos** with **Favorites** and a folder. A subfolder includes its descendants. **Root only** excludes subfolders. The grid and feed share the same selection until you change folders or restart the app.
- Tap the heart in either view to toggle a local favorite. Pull down at the top of the grid to rescan. Favorites survive rescans as long as the file URI stays the same.
- Swipe vertically to change items. Tap the center of a video to pause or resume.
- Double-tap the left or right third to skip five seconds. Hold the right third for temporary fast playback. Choose 2×, 2.5× or 3× in Settings.
- Drag the bottom line to seek. Pinch photos to zoom. Open Library for the grid and folder controls.
- In Browse, choose Sources to enable a website. Tap the source name to switch sites, the magnifier to search, or Categories to narrow the grid. KingBokep supports Newest during search. KantotPlus now goes to PinayHunter and supports Newest and Random. RedGIFs offers trending tags, Newest and Top rated. EroMe shows video albums with additional clips under **More in this album**. Saved, Liked, Watch Later, history and custom collections stay on the device.
- Long-press a video in Browse or an enabled collection to select it. Tap more videos, or choose **Select all** for the loaded results. Use **Download** or **Add to list**. Back or **Clear** exits selection mode. Large downloads are split into batches of 50.
- Select videos to download from an EroMe or Duavn album or use **Select downloads** for loaded results on supported native catalogs. New Browse downloads go into a source-named subfolder of the selected local library folder, such as `EroMe/Video.mp4`. Existing downloads stay where they are.
- Browse playback uses a compact play button and thin seek bar. In RedGIFs, swipe up or down to move through clips; tap **Details** for download and library actions.
- Kelas Malam, BokepSMP, Nusareborn, Sebokep, Pemersatu, Duavn and Ngentub support native catalog search and categories. Sebokep also exposes its native sort options. Duavn.net currently redirects to duavn.cyou. Duavn opens supported photos and videos together in post order. The album picker lists videos only. Some sources use embedded players that require the original site. **Open in browser** uses the public site without transferring verification cookies to Nekö.
- FapCat and MissAV try native Browse first. If the native request is challenged or no catalog can be parsed, select **Verify source** and complete any site prompts. Recognized video lists return automatically to Browse. This imports visible listing metadata for the current page only. **Retry public catalog** independently checks the network response. Cookies stay in WebView. Neither action guarantees playback or search.
- Nekö reuses persistent WebView cookies on the device until the site expires or revokes them. Closing the view or clearing the thumbnail cache keeps them. **Site options → Reset session** removes known root cookies and origin storage. Cookies scoped to a specific path may remain. An external browser uses its own session.
- **Block ads in site views** is on by default in Browse → Sources. It filters known third-party ad hosts only in Nekö’s in-app WebViews. It does not filter external browsers or ads built into a stream.

## Downloads and recovery

Open **Browse → Downloads** for all sources. Filter by site or play an indexed local copy even when the source is disabled. Up to two videos can export at once. New requests join the same queue. Cancel stops the active queue. Nekö verifies and publishes one file at a time with SHA-256 to avoid filename collisions. Use **Verify file** to check a new download again. Removing an entry leaves the video on disk.

Nekö remembers pending items per folder. If Android stops the app, reopen the same folder. A scan can recover a completed copy from its name and digest. Check ambiguous copies before dismissing a pending entry. Retry restarts interrupted exports with fresh stream links. Completed files are skipped. Retry needs the source enabled. The queue does not run after process death.

## Privacy and backup

In **On device → Settings**, turn off Browse history and playback resume, or use **Private session** until the app process exits. Existing history remains until you clear it. Cache, site sessions, downloads and manually saved entries are separate. Reset site sessions clears cookies and web storage across in-app sites.

**Library backup** exports a plain JSON file containing favorites in the current folder, saved collection links and titles, and hold speed. Store the file privately. Restore previews the merge. Match favorites by relative path after choosing the correct root folder. Missing or ambiguous matches are skipped. Restore does not enable websites, copy media or restore cookies, history, progress or downloads.

## Nearby sharing

Choose a writable library folder on each phone. Open **Library → Nearby**, enter a display name and turn on **Visible on Wi-Fi**. Keep both phones on the same private Wi-Fi network and open Nearby to pair and review an offer. Nearby works without internet or a mobile data plan. Stay connected if Android warns that Wi-Fi has no internet. If discovery is blocked, connect by IP. Guest networks that isolate devices prevent transfers. Android 17 asks for local network access. Visibility starts off and stops when you leave Nearby unless a protected transfer session is still running.

1. Tap the feed’s share icon, long-press a library tile, or choose **Select files** in Nearby. Edit the selection to send up to 32 items.
2. Select **Pair and send** on the receiving device’s card. If discovery is unavailable, enter the private IPv4 address and port shown on the receiving phone in **Connect by IP**.
3. Compare the six digits on both screens in person. Cancel if they differ. Both users must confirm before file details are sent. Pairing repeats for each offer.
4. On the receiving phone, tap a file to preview it. Back returns to the offer. Previews stream over the encrypted connection into memory. A paired receiver can read all offered bytes, so only offer files you intend to share.
5. **Decline** closes the offer. **Accept all** saves each file under **Received** after SHA-256 verification. The library refreshes automatically. Transfers can continue in the background, with progress and a pause action when notifications are enabled. To resume, pair again and accept the same ordered selection. Update both devices to v0.1.6 or later to reuse partial data; older senders restart from the beginning. Pending offers expire after five minutes.

## Installation and updates

Most phones use arm64-v8a. Use armeabi-v7a for 32-bit ARM. Debug builds and signed releases use different certificates. Preserve any local app data you need before switching from a debug installation.

The release app checks GitHub on launch at most once per day after a successful check. Turn it off in Settings. A newer APK downloads to private cache. The app checks the SHA-256 digest, version, package name and signing certificate before opening Android's installer. Installation requires user approval. The app contains no GitHub credentials.

## Build and test

Use JDK 21, Android SDK 36 and build tools 35.0.0.

```sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :protocol:test :share:lintDebug :source:testDebugUnitTest :app:lintDebug
```

Run the Android tests on a disposable emulator. Live tests are opt-in and may write local history. The gesture test uses a synthetic color-bar clip.

## Release

Increment versionName and versionCode in app/build.gradle.kts. Push a matching v-prefixed tag. The workflow checks the tag, runs fixture tests and lint, signs the two ARM APKs and verifies their certificate and size. Signing requires NEKO_KEYSTORE (base64 PKCS12) and NEKO_PASSWORD in GitHub Actions secrets. Local release builds read release.p12 and password from NEKO_SIGNING_DIR or ~/.config/neko.

The workflow publishes the signed APKs and SHA256SUMS.txt to this repository. Add version-specific notes under `.github/release-notes/<tag>.md`. Installed copies use the latest stable GitHub release.

## Current limitations

Nearby requires private IPv4 Wi-Fi and seekable source files. Resume requires a new pairing and uses temporary app-private storage. Live Pornhub connectivity and physical-device swipe performance remain unverified. See plan.md and the reports under tools for test scope.
