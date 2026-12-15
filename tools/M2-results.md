# M2 local feed benchmark

## December 15, 2026 · Feed and text-only control

The 13,014,363-byte arm64 benchmark build defers adjacent pages until the opening item displays or 1.5 seconds elapse. It constructs Coil requests only for images and fallback previews. The same 1080 × 2280 Android 11 software emulator indexed 200 videos and 4,800 photos. The test used 144 ms drags and 250 ms pauses. Android reported the first video fully drawn after 6,208 ms. No crash was recorded.

| Measurement | Feed, 200 gestures | Library list, 20 gestures |
|---|---:|---:|
| On-time UI frames | 0/1,586 (0%) | 2/261 (0.77%) |
| Median UI work | 3.75 ms | 5.22 ms |
| Median render queue wait | 33.05 ms | 40.25 ms |
| Median render and presentation | 54.08 ms | 47.28 ms |

Stage medians cover the last 120 frames for each screen. The list scrolled through file names and paths with no active player. Both screens exceeded the 16.67 ms frame budget in the render queue alone. Video playback cannot account for all of the delay. The high host load and software renderer limit comparisons between runs. Physical mid-range phone validation remains open.

The final ready page was 196. The runner recorded 187 unique destinations, including one photo. Of 199 intended video destinations, 121 completed the initial seek before touch-down and 21 displayed within 400 ms. Across 186 video observations, median latency was 666 ms and p95 was 2,350 ms. Peak sampled app PSS was 74,763 KiB. This run did not establish a performance improvement.

To repeat the control, open Library after the feed test and run `python3 tools/benchmark_feed.py SERIAL --library-control --swipes 20`.

## December 15, 2026 · Two-page MP4 preload

Both runs used the same 5,000-file library (200 videos and 4,800 photos), Android 11 ARM64 emulator, 1080 × 2280 display at 60 Hz, SwiftShader renderer, 144 ms drags and 250 ms pauses. The optimized APK measured 13,014,931 bytes. The app pauses playback during scrolling and starts a paused seek up to two MP4 pages ahead. There was no crash in either test.

| Measurement | Run 1 | Run 2 |
|---|---:|---:|
| Gestures and last ready page | 200 / 199 | 200 / 200 |
| Ready destinations | 199/200 | 200/200 |
| Video seeks completed before touch-down, of 199 intended | 192 | 199 |
| Videos below 400 ms, of 199 intended | 107 | 165 |
| Recorded video median / p95 | 394 / 753 ms | 337 / 460 ms |
| Android launch to fully drawn | 2,551 ms | 2,108 ms |
| On-time frames, Android gfxinfo | 1/1,690 | 0/1,763 |
| Peak sampled app PSS | 78,766 KiB | 70,057 KiB |

One destination is a photo. Video percentiles use 198 and 199 observations respectively. A completed seek records player preparation. The separate display marker requires the texture update, player signal and a Compose frame. The final video was playing and looping after run 2.

The latest 120 and 119 frame samples respectively had median UI work of 1.73 and 1.50 ms, render queue waits of 27.23 and 27.90 ms, and render-to-completion intervals of 55.68 and 42.62 ms. The 60 Hz frame budget is 16.67 ms. These medians describe separate stages and cannot be added to derive a total. The software renderer missed the frame target. A text-only control could not run after the temporary emulator disconnected. A physical mid-range device is still needed for the plan's acceptance test.

## December 15, 2026 · Early MP4 preparation

The final build creates the MP4 output texture when the next page is composed. It starts a paused seek before the page comes into view and retains the outgoing paused picture during the transition. The MP4 path no longer launches a separate Coil video preview decoder. If the next frame arrives late, the page can still appear blank. Both final runs reached page 200 without a crash. Neither met the timing targets.

The same Android 11 SwiftShader emulator, 5,000-item fixture, 144 ms drag, 250 ms pause and groups of 50 gestures were used. Each run cold-started the process. The first followed an emulator reboot. The final arm64 benchmark APK measured 13,014,531 bytes. Lint reported zero errors and 16 warnings.

| Measurement | Previous MP4 build | Final run 1 | Final run 2 |
|---|---:|---:|---:|
| Android launch to fully drawn | 1,435 ms | 3,464 ms | 3,007 ms |
| Ready destinations | 30/200 | 168/200 | 169/200 |
| Recorded initial seeks completed before touch-down | Unmeasured | 6/199 | 21/199 |
| Video frames recorded within 400 ms | 20/199 | 25/199 | 24/199 |
| Observed video median / p95 | 310 / 1,074 ms | 534 / 906 ms | 494 / 829 ms |
| Observed video maximum | 1,216 ms | 1,715 ms | 1,582 ms |
| On-time UI frames | 210/3,239 | 0/1,849 | 0/1,750 |
| Highest sampled app PSS | 140,376 KiB | 77,994 KiB | 75,273 KiB |

One of the 200 destinations is a photo. The preloading count requires a completed seek timestamp earlier than touch-down and a subsequent visible marker. The final MP4 marker requires a texture update, a completed seek or rendering-start signal, and an active Compose frame. The latency distribution excludes missing markers (32 and 31 respectively). The previous build used a texture update alone before the Compose callback and recorded only 29 video samples. The medians cover different populations. UI timing is Android gfxinfo across the batches, including the pauses. Hardware phone timing and absence of black frames remain unverified.

An intermediate build recorded 200/200 destinations and 137 pre-swipe seeks with the original texture marker. With stricter instrumentation and delayed Coil previews, a subsequent run crashed after 100 gestures when Android timed out finalizing MediaMetadataRetriever. The emulator media service hung and required a reboot. Both final runs above used the revised MP4 path without that duplicate decoder.

## December 15, 2026 · MP4 playback

The new build uses Android MediaPlayer for MP4, prepares the next clip with a paused seek, and retains libmpv for other formats and decoder failures. The optimized arm64 APK is 13,012,327 bytes. The fixture, Android version, graphics settings and gesture timings match the baseline below.

| Measurement | Rapid run | Paced run | Target |
|---|---:|---:|---:|
| Android launch to fully drawn | 1,435 ms | 1,900 ms | <1,500 ms |
| Process start to first video marker | 1,224 ms | 1,477 ms | Diagnostic |
| Last ready page | 200 | 12 | 200 / 12 |
| Destinations with ready media | 30/200 | 12/12 | All |
| Video markers under 400 ms | 20/29 | 11/11 | All |
| Video median / p95 | 310 / 1,074 ms | 203 / 225 ms | <400 ms |
| On-time UI frames | 210/3,239 (6.48%) | 387/797 (48.56%) | ≥95% on mid-range phone |

Both sequences completed without a crash. The MP4 marker uses the first TextureView update and a Compose frame callback while active. Missing markers exclude 170 rapid destinations from latency statistics. Only 20 of 199 rapid video destinations registered a frame within 400 ms. The paced sequence met the video latency target, but UI timing missed the target in both runs. The two launches straddled the startup threshold. The software emulator cannot establish physical phone performance.

Rapid proportional set size in KiB at 0, 50, 100, 150 and 200 gestures was 79,232, 140,376, 138,097, 138,970 and 116,461. The highest sampled app PSS fell 44% from the baseline. MediaPlayer also uses Android system services, so this comparison covers only the app process.

## December 14, 2026 · libmpv baseline

The optimized arm64 build reached page 200 without a crash. Rapid playback and UI frame timing missed the targets in plan.md. Physical mid-range phone validation remains open.

### Baseline setup

Android 11 ARM64 emulator, 1080 × 2280 at 60 Hz, SwiftShader graphics. The benchmark APK used R8, local debug signing and Android's speed compilation mode. It measured 13,009,959 bytes against the 40 MB limit. The persisted folder contained 200 copies of a 2-second 1920 × 1080 H.264 clip with AAC audio, a PNG at page 1, and 4,799 nested PNGs. Each launch used a cold app process with an existing Room index.

| Measurement | Rapid run | Paced run | Target |
|---|---:|---:|---:|
| Android launch to fully drawn | 1,831 ms | 2,306 ms | <1,500 ms |
| Process start to first video marker | 1,490 ms | 1,905 ms | Diagnostic |
| Gestures | 200 | 12 | 200 rapid |
| Pause between 144 ms drags | 250 ms | 2,200 ms | |
| Last ready page, starting at 0 | 200 | 12 | |
| Unique destinations with ready media | 8/200 | 12/12 | All |
| Video frame markers under 400 ms | 3/7 | 11/11 | All |
| Video median / p95 | 1,498 / 2,105 ms | 224 / 364 ms | <400 ms |
| On-time UI frames | 80/2,769 (2.89%) | 378/719 (52.57%) | ≥95% on mid-range phone |

The frame marker follows a TextureView update, libmpv playback restart and a Compose frame callback on the active page. Photo markers use Coil image readiness. Latency starts at touch-down. Missing markers are excluded from percentiles. In the rapid run 192 destinations lacked a ready marker. Previews may have appeared on those pages. The test does not measure black frames. Android gfxinfo counts UI frames across the gesture batches including pauses. It does not count individual decoded video frames.

Rapid-run proportional set size in KiB at 0, 50, 100, 150 and 200 gestures was 102221, 220010, 250161, 251256 and 245686. Memory levelled off after the first 100 gestures in this run. The emulator had audio output disabled, so audible continuity remains unverified.

## Reproduction

Install the benchmark APK on a dedicated Android test device and select the fixture folder through Library. Wait for indexing to finish. The runner resets the app process and advances its saved feed position. Replace SERIAL with the device serial.

```sh
./gradlew :app:assembleBenchmark
adb -s SERIAL install -r app/build/outputs/apk/benchmark/app-arm64-v8a-benchmark.apk
adb -s SERIAL shell cmd package compile -m speed -f dev.localreels.app
python3 tools/benchmark_feed.py SERIAL
python3 tools/benchmark_feed.py SERIAL --swipes 12 --pause-ms 2200
```
