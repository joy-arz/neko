# M4 website compatibility

2026-12-15 · Android debug build

Open Browse from the library, then Settings. Both providers default to off. Enabling a source permits requests when selected. Switching sources discards results and cancels the previous listing request. The app saves the two switches. The embedded browser can retain cookies and site storage independently.

| Provider | Native request | Site view import |
| --- | --- | --- |
| Rule34Video | HTML home and search pages, next links | Same-site numeric video paths |
| Pornhub | Webmaster search JSON with page number | Same-site watch links with a viewkey |

Use Site view to complete any prompts manually and navigate to a listing. Import links reads up to 250 titled links from the rendered page. It does not transfer cookies into the native HTTP client. Imported results cover the current page only. Selecting a result opens the native Media3 player. The original page is available through Open in browser.

## Verification

Run `./gradlew --max-workers=2 :source:testDebugUnitTest :source:lintDebug :app:assembleDebug :app:lintDebug`.

Eleven tests passed using synthetic HTML, JSON and MockWebServer. Coverage includes duplicate removal, pagination, invalid pages, disabled sources, host validation, HTTP errors, redirects and a stalled server. These fixtures do not establish current site compatibility.

During the original system DNS run on the disposable Android emulator both switches started off. Both enabled and selection changed between providers. Native requests failed TLS. Neither WebView yielded links. Chromium logged network errors including -200. Host TLS checks for both domains returned a certificate for internetbaik.telkomsel.com that expired on 2023-09-15. This network therefore could not validate either live catalog. Certificate checks remain enabled. The final build adds explicit certificate error handling and disables import until the page loads.

## DNS over HTTPS retest

Browse → Settings → DNS over HTTPS enables Google Public DNS for native listings. This option defaults to off. It affects neither Site view nor external browsers. It does not change device DNS settings. Both providers remain separately opt-in.

System DNS returned 202.3.218.137 for both hosts. Google and Cloudflare independently returned 190.115.31.243 for Rule34Video and 66.254.114.41 for Pornhub. The app resolves names at runtime without hardcoding these addresses.

The first live JVM adapter check returned 23 Rule34Video home entries and 24 search entries. Pornhub returned 67 home entries and 30 search entries. The next run failed all four requests with connection resets or a timeout. Separate HTTPS probes returned HTTP 403 from Rule34Video and intermittent HTTP 200 responses from Pornhub. DNS resolution alone does not guarantee access.

The updated client retries a socket failure once after 500 ms. For a first-page Pornhub socket failure after that retry, it tries the public HTML listing. It does not ignore certificate failures or retry HTTP 403.

Run the opt-in live check with `LOCAL_REELS_LIVE=1 ./gradlew :source:testDebugUnitTest --tests '*LiveCompatibilityTest'`. This contacts both providers directly, requests home and search listings and checks the next page when advertised. Normal unit tests skip live requests.

### Retest with bounded retries

The APK build and lint tasks succeeded. Eleven offline tests passed. The live suite failed overall in both runs after adding retries.

| Native endpoint | Run 1 | Run 2 |
| --- | --- | --- |
| Rule34Video home | Socket error | Socket error |
| Rule34Video search | Socket error | 24 results and 24 new on page two |
| Pornhub home | 30 results and 30 new on page two | 30 results and 30 new on page two |
| Pornhub search | 30 results and 30 new on page two | 30 results and 30 new on page two |

On the disposable Android emulator all three switches defaulted off. With both sources and encrypted DNS enabled, Pornhub showed scrollable native results. Rule34Video initially reported a connection failure. Its homepage retry was inconclusive. Entering the search query test produced scrollable native results. These checks cover listings only.

## Thumbnails and playback

The new build uses the same DNS preference for listing, thumbnail, watch page and player requests. It validates HTTPS media hosts and each redirect by provider. Rule34Video supplied MP4 paths with a trailing slash and redirected playback to a boomio-cdn.com host. Pornhub supplied HLS playlists on phncdn.com.

Rule34Video home retries resets up to three times after the initial request, with delays of 400, 800 and 1600 ms. Timeouts and lookup failures get one retry. If the first two attempts fail, an in-memory homepage from the last 30 minutes can be shown with a cached-results notice. Disabling Rule34Video clears that snapshot. A cold start still requires a live connection. HTTP 403 and certificate failures remain terminal.

The updated APK and both lint tasks passed. Fifteen offline tests passed. Run the opt-in media check with `LOCAL_REELS_LIVE=1 ./gradlew :source:testDebugUnitTest --tests '*LiveMediaTest'`. It checks a live homepage, watch page, thumbnail bytes and MP4 or HLS signature. Android playback requires separate first-frame verification.

Rule34Video returned 23 entries with 23 thumbnails, HTTP 206 JPEG data and HTTP 206 MP4 data. The Android emulator decoded thumbnails and rendered the first video frame after the CDN fix. One Pornhub run returned 67 entries with 65 thumbnails, HTTP 206 JPEG data and an HLS playlist. Other runs hit connection timeouts.


### Pagination and connection retest

Rule34Video advertised `/2/`, which returned a permanent redirect to `http://rule34video.com/latest-updates/2/`. The adapter now canonicalizes numeric page paths before sending the request. The request uses HTTPS throughout. Provider checks, certificate validation and the redirect limit remain in force.

Both encrypted resolvers returned 66.254.114.41 for www.pornhub.com, with no IPv6 address. Independent HTTPS requests timed out during TCP connection setup before TLS. The client now uses a four-second connection timeout per Pornhub origin attempt, with one HTML fallback after an initial transient failure. DNS and read time can increase total elapsed time. A successful homepage is available in memory for up to 30 minutes after a transient failure. Disabling the source clears that snapshot. Neither HTTP errors nor invalid certificates trigger the fallback.

Seventeen offline source tests passed. The opt-in combined suite failed on Pornhub. Run `LOCAL_REELS_LIVE=1 ./gradlew :source:testDebugUnitTest --tests '*Live*Test'` to repeat it.

| Live check | Rule34Video | Pornhub |
| --- | --- | --- |
| Home | 23 items | Connection timed out |
| Home page two | 23 additional items | Unavailable |
| Search | 24 items plus 24 additional items on page two | Connection timed out |
| Media | JPEG and MP4 signatures verified, HTTP 206 | Connection timed out |

### Android verification

The instrumentation suite uses the same Media3 player factory as Watch. Live tests require a fresh listing, resolve a stream, wait for the first rendered frame and check that playback advances. A separate test serves generated color bars in a local HLS fixture. The fixture is packaged only in the test APK.

Run on a disposable test device with the debug and test APKs installed.

```sh
adb shell am instrument -w -e live true -e class dev.localreels.app.WebPlaybackTest dev.localreels.app.test/androidx.test.runner.AndroidJUnitRunner
```

The read-only ARM Android emulator ran three tests in 41.825 seconds. Rule34Video rendered a live frame and advanced playback. The synthetic HLS test also rendered and advanced. Pornhub failed before loading the catalog with a TCP connection timeout to 66.254.114.41 on port 443. The isolated Pornhub rerun failed the same way in 9.405 seconds. Live Pornhub playback remains unverified. The debug APK and test APK built successfully, and lint passed with warnings.

## Category filters, continuous scrolling and disk cache

Choose a chip or open Categories for the selected website. All returns to the unfiltered home feed. Selecting a category clears the current search. Submitting a search leaves the category. The client preserves the provider's category links or JSON category parameter in subsequent requests.

When one of the last four cards becomes visible, Browse requests the next page. A failed request pauses pagination until Retry. A repeated cursor, a page with no new URLs or the absence of a next link ends automatic loading. Changing filters creates a fresh list and cancels work for the previous list.

The application cache directory holds at most 10 MB of normalized listing data and 235 MB of thumbnails per site, under a combined 490 MB budget. Android may evict cache files. Page keys include the source, query, category and cursor. Listings less than 15 minutes old are served directly. Older pages can be used for up to seven days on a transient failure. The results label indicates cached data. The cache excludes video files and streaming URLs. Use Browse → Settings → Clear Browse cache to remove both catalogs and thumbnails. Turning off a website clears that website's cache. WebView storage is separate.

The debug build and lint completed. All 24 offline tests passed. Coverage includes category link parsing, Pornhub JSON filters and pagination, persistence across cache instances, expiry, refresh, source isolation, corrupt files, quotas, cursor loops and duplicate items. Pornhub live connectivity was deferred.

Run the optional Rule34Video check with `LOCAL_REELS_LIVE=1 ./gradlew :source:testDebugUnitTest --tests '*LiveCategoryTest'`. It returned 56 distinct categories and restored category results from disk. One category had ten items. The second returned 23 items and four additional unique items on the following page.

The Android smoke test enabled only Rule34Video and encrypted DNS. Scrolling expanded the home feed from 23 to 46 cards without a Load more action. Selecting a category reset the list to 10 cards. After a process restart, Browse restored 23 cached home entries. With no active network, a second restart restored the cached page and decoded two visible thumbnails. Clear Browse cache removed the listing and image files. Only the two empty cache indexes remained. The final build also lets a new search reuse fresh cached results. Submitting the same term again forces a refresh.

## Watch history, Watch Later and Save to phone

Both sources share the native watch screen. The first rendered frame records the watch page in History. Rewatching updates the timestamp for that URL. Watch Later is independent of History. Both lists are stored in a separate on-device Room database, scoped by provider. Clearing a list leaves saved videos intact. Turning off a provider leaves its lists accessible for removal but disables playback.

Save to phone uses the selected library tree. A missing or read-only grant opens the Android folder picker. Selecting a different folder changes the library. The app exports the stream to an MP4 in private temporary storage, checks for video samples and copies it to a temporary document under Saved. It renames the document and checks the refreshed library index before offering Open in feed. Duplicate filenames receive a numeric suffix. Saving needs temporary free space and a provider that supports writing and renaming. One export can run at a time. Cancel is available until publication begins. There is no process-death resume.

### Android storage verification

On a disposable emulator, choose a writable folder named M4SaveTest in the app before running the opt-in test below. This writes generated color-bar videos to that folder.

```sh
adb shell am instrument -w -e saveFixtures true -e class dev.localreels.app.WatchStorageTest dev.localreels.app.test/androidx.test.runner.AndroidJUnitRunner
```

Both Android storage tests passed. The list test checked deduplication and independent removal for each provider. The save test routed generated MP4 and HLS fixtures through the provider-specific media clients, Media3 export, Android document provider and live Room-backed feed index. Both appeared in Saved without a manual scan. A cold restart rendered local video pages 0 and 1 after a swipe. The extended run confirmed collision handling and cancellation. The APK, instrumentation build and lint passed with warnings. All 24 offline source tests passed.

These tests did not download live provider videos. Live Pornhub connectivity and playback remain deferred, along with M2 performance testing.

### Live Rule34Video saves and offline playback — passed

Tested the existing ARM64 debug APK on a disposable Android emulator. APK SHA-256 was `5c8a89745cebd24d044cbeb317dc6d16f6d1793bd3cae6e6a7da440f17ca73e1`. The selected test folder started empty. Only Rule34Video and encrypted DNS were enabled. The live homepage returned 23 items.

| Check | Observed result |
| --- | --- |
| Watch Later | Queued two items. History stayed empty before playback. Both items played from the queue. Removing one left one queued. |
| History | Count rose to one, then two, then three after three distinct live plays. All three remained after a cold restart. |
| Save to phone | Saved two live clips with listed durations of 50 and 19 seconds. Both saves showed Open in feed. |
| Offline startup | Force-stopped the app, disabled Wi-Fi and mobile data, verified no active default network, then launched the app. Local pages 0 and 1 rendered after launch and a swipe. No manual scan was used. |
| Playback progress | On a second pass in reverse order, two distinct MP4 filenames were visible. Android media player frame totals advanced from 452 to 504 and 250 to 360. Subtracting dropped frames, the counts increased by 52 and 33 respectively. |
| Offline lists | History retained three entries and Watch Later retained one. Clearing both showed their empty states and left both MP4 files indexed in Saved. |

The emulator had no active network before and after playback. The checks sampled playback and did not measure sustained smoothness or completion of either clip. The test report omits titles and media URLs. No live media was copied into the project. Pornhub and M2 were outside this run.

## Watch controls and Browse refresh — 2026-12-16

ARM64 debug APK SHA-256 `1dc4b530991f3112068de9245b6b35191a1d8cdaa420c30fab161826330feb02`.

- Browse cards now show a duration badge, author and date when available, thumbnail loading and failure states, and Watch Later. Version 2 of the catalog cache keeps the extra fields and still reads version 1.
- Pulling down or refreshing the current query requests page one with the current filter. Successful refreshes replace the old pagination state. A failed request or cached fallback keeps the loaded pages available for retry. Imported Site view links remain a fixed snapshot.
- The native player keeps the same Media3 instance across orientation changes. MainActivity handles orientation and screen size configuration changes. Back exits fullscreen first. An inline selector provides 0.5×, 0.75×, 1×, 1.25×, 1.5×, 1.75× and 2× playback. An earlier popup version hit an input timeout on the emulator. The inline selector passed the repeat check.
- Watch metadata comes from the playback page and listing. Related cards use same-source links, then category results and the current catalog if needed. The app excludes the current video and repeated IDs. Returning to a previous entry resolves its stream again and restores the saved playback position, speed and play state.

### Verification

- Both debug APK variants and the instrumentation APK built. App and source lint tasks passed. App lint reported 27 warnings and zero errors.
- 28 offline source tests passed. Five opt-in live tests were skipped during the offline run. Tests include both adapters, legacy and current cache formats, malformed structured data, cross-source filtering and duplicate IDs.
- Separate live Rule34Video tests passed. The homepage returned 23 items with 23 thumbnails. One watch page provided duration, author, publication date, category, description and 12 related items.
- Android API 30 ARM64 emulator. The initial build passed synthetic HLS, independent lists and live Rule34Video first-frame and playback-progress checks. After changing the controls, the final APK passed 1.5× selection, landscape auto-fullscreen, Back to inline landscape, rotation to portrait and manual fullscreen entry and exit.
- Opened a related video and used Back to return to the original. Both rendered first frames. The original showed 1.5× on return. A second Back returned to cached Browse results. Pulling down issued one new listing load and displayed 23 live items.
- Disabled Wi-Fi and mobile data on the disposable emulator. Pull-to-refresh displayed Retry and retained visible cards. After reconnecting, Retry returned to web results with cards visible and the error cleared.

The UI run did not measure exact seek position, paused-state continuity or audio overlap. Live Pornhub connectivity and the M2 swipe benchmark remain deferred. Pornhub coverage in this pass uses fixtures only.

## Live watch continuity — 2026-12-16

Android 11 (API 30) ARM64 emulator. Debug APK SHA-256 `b088214be91e80c2d35771777c942ecab7131a2e08a71351a2f8a7493cbd98fb`.

The opt-in `WatchContinuityTest` opens the app's Watch composable with a fresh Rule34Video listing. It reads Media3 currentPosition, playWhenReady and isPlaying on the main thread. It verifies player identity through both rotations and both fullscreen transitions. It plays a related video before dispatching Back and sampling the restored player. Times below are in milliseconds. The final sample comes at least 1.2 seconds after the first post-transition sample.

The initial runs exposed a timeout in the Android AVC decoder while paused. The original error handler removed the player. The fix keeps the player and clock on a decoding failure after a frame has rendered while playback is paused. Play prepares the decoder again if it is still idle. Active decoding failures still use the normal error path. The test permits an idle player only for this specific paused error and checks subsequent playback progress.

### Clip 1 — 1:53

After the extended pause, Play advanced the clock from 6000 to 6815 ms.

| Transition | State | Before | After | Follow-up | Elapsed to first check |
|---|---|---:|---:|---:|---:|
| Rotate to landscape | Paused | 6000 | 6000 | 6000 | 588 |
| Rotate to portrait | Paused | 6000 | 6000 | 6000 | 1001 |
| Enter fullscreen | Paused | 6000 | 6000 | 6000 | 195 |
| Exit fullscreen | Paused | 6000 | 6000 | 6000 | 443 |
| Back from related | Paused | 6830 | 6830 | 6830 | 10918 |
| Rotate to landscape | Playing | 8556 | 9024 | 10243 | 490 |
| Rotate to portrait | Playing | 10243 | 10779 | 11990 | 519 |
| Enter fullscreen | Playing | 11990 | 12701 | 13808 | 979 |
| Exit fullscreen | Playing | 13808 | 14441 | 15667 | 626 |
| Back from related | Playing | 15835 | 15992 | 17229 | 9028 |

### Clip 2 — 2:20

After the extended pause, Play advanced the clock from 6000 to 6880 ms.

| Transition | State | Before | After | Follow-up | Elapsed to first check |
|---|---|---:|---:|---:|---:|
| Rotate to landscape | Paused | 6000 | 6000 | 6000 | 828 |
| Rotate to portrait | Paused | 6000 | 6000 | 6000 | 1043 |
| Enter fullscreen | Paused | 6000 | 6000 | 6000 | 132 |
| Exit fullscreen | Paused | 6000 | 6000 | 6000 | 190 |
| Back from related | Paused | 6893 | 6893 | 6893 | 11638 |
| Rotate to landscape | Playing | 8406 | 8953 | 9414 | 691 |
| Rotate to portrait | Playing | 9414 | 10172 | 11381 | 759 |
| Enter fullscreen | Playing | 11381 | 11532 | 12735 | 155 |
| Exit fullscreen | Playing | 12735 | 12968 | 14173 | 239 |
| Back from related | Playing | 14327 | 14433 | 15657 | 8965 |

The playing samples include time spent updating the UI and reading the clock. The related-video interval includes the time spent away and reloading the original. These results cover the player clock and playback state on the emulator. They do not establish uninterrupted frame delivery or physical-device performance.

To repeat on a disposable test device with the debug and Android test APKs installed, run the following for clip indices 0 and 1. The live catalog changes over time. The test writes normal watch history on the device.

```sh
adb shell am instrument -w -e live true -e clipIndex 0 -e class dev.localreels.app.WatchContinuityTest dev.localreels.app.test/androidx.test.runner.AndroidJUnitRunner
```
