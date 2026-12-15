# Nekö

Nekö is an Android 8+ media player for local folders. It indexes photos and videos in the folder you choose, including nested folders. Optional adult websites are disabled by default and restricted to adults. Their availability varies by network.

[Download signed APKs](https://github.com/joy-arz/neko/releases/latest)

## Controls

- The feed shuffles at launch and when you bring the feed back from the background. Switch between Feed and Browse with the top pill. The grid icon opens the library. Switching screens preserves your place.
- Swipe vertically to change items. Tap the center of a video to pause or resume.
- Double-tap the left or right third to skip five seconds. Hold the right third for temporary fast playback. Choose 2×, 2.5× or 3× in Settings.
- Drag the bottom line to seek. Pinch photos to zoom. Open Library for the grid and folder controls.
- In Browse, choose Sources to enable a website. Watch Later and history stay on the device. Saved videos go into the selected folder under Saved.

## Installation and updates

Most phones use arm64-v8a. Use armeabi-v7a for 32-bit ARM. Debug builds and signed releases use different certificates. Preserve any local app data you need before switching from a debug installation.

The release app checks GitHub on launch at most once per day after a successful check. Turn it off in Settings. A newer APK downloads to private cache. The app checks the SHA-256 digest, version, package name and signing certificate before opening Android's installer. Installation requires user approval. The app contains no GitHub credentials.

## Build and test

Use JDK 21, Android SDK 36 and build tools 35.0.0.

```sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :source:testDebugUnitTest :app:lintDebug
```

Run the Android tests on a disposable emulator. Live tests are opt-in and may write local history. The gesture test uses a synthetic color-bar clip.

## Release

Increment versionName and versionCode in app/build.gradle.kts. Push a matching v-prefixed tag. The workflow checks the tag, runs fixture tests and lint, signs the two ARM APKs and verifies their certificate and size. Signing requires NEKO_KEYSTORE (base64 PKCS12) and NEKO_PASSWORD in GitHub Actions secrets. Local release builds read release.p12 and password from NEKO_SIGNING_DIR or ~/.config/neko.

The workflow publishes the signed APKs and SHA256SUMS.txt to this repository. Installed copies use the latest stable GitHub release.

## Current limitations

Nearby sharing is planned. Live Pornhub connectivity and physical-device swipe performance remain unverified. See plan.md and the reports under tools for test scope.
