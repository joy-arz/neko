# Recovery validation · 0.1.15

Use JDK 21, Android SDK 36 and a disposable ARM64 Android emulator. The suite writes generated files and clears test sessions. Keep live source tests off. No site credentials or downloads from real sites are required.

1. Build the debug app and test package with `./gradlew --max-workers=2 :app:assembleDebug :app:assembleDebugAndroidTest`.
2. Export ANDROID_SERIAL for the disposable emulator. Install app/build/outputs/apk/debug/app-arm64-v8a-debug.apk and app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk with adb install.
3. Launch the app, choose a new folder named M4SaveTest and wait for indexing. For the scale check, add 5,000 copies of the small synthetic sample.avif fixture in a subfolder before running the suite.
4. Run `bash tools/recovery-check.sh`. The script stops the app between publication and database reconciliation. A new instrumentation process must recover the URI and verify its SHA-256. It also checks session persistence across processes.
5. Inspect the test output for failures. The default Android runner includes assumption skips in its total. Live continuity and six live playback tests require a separate opt-in. The special recovery test runs separately with write and read arguments.

## Acceptance checks

- Interrupt the second export of 50 entries with identical titles. The first file must remain saved. A repeat of the original selection must resolve only 49 streams, with 50 distinct file URIs at completion.
- Publish MP4 and HLS fixtures with intercepted responses. Repeating a save must return the same indexed URI. Immediate cancellation must not grow the library.
- Upgrade populated v1 media and collection databases. Verify existing records, favorites, resume positions and history clearing.
- Reject malformed backups and out-of-source links. Confirm relative-path matching with a changed URI and report missing favorites.
- In the device library, filter by a filename, then play a download outside that filter. The first displayed file must be the selected download.
- Check first launch and source switches at 320 dp and 150% text. Confirm all sites remain off until enabled.

A single emulator can exercise two Nearby endpoints. It cannot establish physical Wi-Fi reliability, headset routing or swipe latency on a real phone.
