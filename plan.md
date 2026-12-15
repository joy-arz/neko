# Nekö project plan

Android application ID stays dev.localreels.app.

## 1. Goal

A light Android app for scrolling through the videos in your folder. It also lets you browse videos from two website sources, rule34video.com and pornhub.com, and send items to other app users on the same WiFi. No account, no cloud of its own, no ads, no analytics.

Priorities, in order:
1. Scroll: a smooth vertical feed of local videos and photos. The app opens here
2. Browse: a YouTube-style screen for the two website sources
3. Share: same WiFi sending

## 2. Stack

| Part | Choice | Reason |
|---|---|---|
| Language and UI | Kotlin, Jetpack Compose | Smaller and faster than a cross platform build |
| Video | libmpv (dev.jdtech.mpv:libmpv) | Uses FFmpeg, so it plays far more formats than the built-in player |
| Images | Coil 3, libmpv as fallback | Small and handles GIF |
| File access | Storage Access Framework | You pick a folder. No full storage permission |
| Index | Room (SQLite) | Fast restart with large folders |
| Discovery | NsdManager (mDNS), service _localreels._tcp | Built into Android |
| Transfer | TLS sockets with a small custom protocol | No server library needed |
| Website requests | OkHttp with disk cache, kotlinx.serialization | Small and reliable |

Minimum Android 8.0 (API 26). Target Android 17 (API 37).

## 3. Size and speed targets

- APK for arm64: under 40 MB
- App open to first local video: under 1.5 seconds
- Swipe to first video frame: under 400 ms for 1080p H.264
- No black screen between items. Show the first frame as a placeholder until playback starts
- At least 95% of frames on time while swiping on a mid-range phone
- Preload the next item. Use a second player only if libmpv supports it and memory stays stable
- Thumbnail cache limit: 200 MB
- No background work when the app is closed and no transfer runs

## 4. Features for version 0.1.0

Bottom tabs: Scroll, Browse, Nearby, Settings.

### Scroll (local, main feature)
- Pick a source folder. The app scans it and all subfolders
- Full screen vertical feed. One swipe moves one item
- Videos autoplay and loop. Tap the center to pause. Hold right for 2×, 2.5× or 3×. Drag the bar to seek
- Videos resume smoothly after you switch tabs or rotate the phone
- Images fit the screen. Pinch to zoom
- Order: shuffle, newest, name
- Filter: all, videos, photos, favorites, one subfolder
- Double-tap left or right to seek five seconds
- The app remembers your last position
- Grid view for quick jumps
- Rescan on app open and on pull to refresh
- Works with no internet

### Browse (website, YouTube style)
- List of large thumbnail cards with title, author, duration and date
- Search and category chips
- Pull to refresh and endless scroll
- Tap a card to open the watch page: player on top, then title, author, description and related videos
- Full screen in landscape, seek, speed control
- Watch history and "Watch later", stored on your phone only
- "Save to phone" puts an item in a "Saved" subfolder, so it shows up in Scroll
- To send a web item to someone nearby, save it first
- Choose between the two website sources in Browse. Enable each source separately in Settings
- The app contacts a website only after you enable it
- Cache limit: 500 MB

### Website adapter
Both website sources use the same adapter interface: load a page, search, filter by category and get the next page. Version 0.1.0 includes a JSON feed adapter:

```json
{
  "version": 1,
  "searchUrl": "https://example.com/feed?q={query}",
  "categories": ["Nature"],
  "items": [
    {
      "id": "abc123",
      "type": "video",
      "url": "https://example.com/media/abc123.mp4",
      "thumbnail": "https://example.com/thumbs/abc123.jpg",
      "title": "Sample",
      "author": "Name",
      "description": "Short text",
      "category": "Nature",
      "duration": 95,
      "pageUrl": "https://example.com/p/abc123",
      "createdAt": "2026-12-14T00:00:00Z"
    }
  ],
  "next": null
}
```

Without searchUrl, the app searches the loaded items. Related videos come from the same category.

Configure an adapter for each source. Use the JSON adapter for a compatible feed, or implement a source-specific adapter for its supported interface. Keep pagination and cached results scoped to the selected source.

### Formats
- Video containers: MP4, MKV, WebM, MOV, AVI, FLV, TS, M2TS, WMV, 3GP, MPG, OGV
- Video codecs: H.264, HEVC, VP8, VP9, AV1, MPEG-2, MPEG-4, VC-1, ProRes, and others that the bundled FFmpeg decodes
- Images: JPEG, PNG, WebP, GIF, BMP, HEIC, AVIF, plus TIFF and JXL when libmpv decodes them
- A file the app cannot open shows its name, the reason and a Skip button

Android does not let you pick the storage root or the Download folder itself. Pick a folder inside them.

### Nearby sharing
- Choose a display name on first run
- A "Visible on WiFi" switch, off by default
- Nearby screen lists other visible users
- Send one or many items from the feed or grid
- The receiver sees sender name, file name, type, size, duration and thumbnail
- The receiver can play or view the full file before accepting. The app streams it and saves nothing
- Accept or Decline. Progress, cancel and resume
- Saved files go to a "Received" subfolder inside your source folder
- Manual "Connect by IP" option

## 5. Architecture

Gradle modules:

- app: Compose screens, navigation, permissions, foreground service
- media: folder scan, index, thumbnails, player
- source: the source interface, local source, JSON feed adapter, web cache
- share: discovery, TLS, transfer
- protocol: pure Kotlin, message format, testable without a phone

## 6. Sharing protocol

1. Each install creates a device ID and a self-signed certificate in Android Keystore.
2. Peers connect over TLS 1.2 or higher and exchange certificates.
3. On first contact, both screens show the same 6 digit code built from the two certificate fingerprints. Both users confirm it.
4. The sender sends OFFER with item IDs, names, sizes, types, durations and small thumbnails.
5. The receiver pulls bytes with READ (item ID, offset, length). Preview and download use the same message.
6. For preview, the receiver runs a proxy on 127.0.0.1 with a random token. libmpv plays from it.
7. ACCEPT starts the download. The app writes a temporary file, checks SHA-256, then renames it.
8. DECLINE, CANCEL and DONE close the session.

Rules:
- The sender serves only the items in the active offer
- The receiver cleans file names and blocks path characters
- The sharing service accepts connections from private network addresses only
- The website source uses HTTPS only
- An offer expires after 5 minutes

## 7. Permissions

- INTERNET: website source and local sockets
- ACCESS_NETWORK_STATE: detect WiFi
- ACCESS_LOCAL_NETWORK: required on Android 17 for discovery and transfer
- POST_NOTIFICATIONS: transfer progress
- FOREGROUND_SERVICE and FOREGROUND_SERVICE_DATA_SYNC: finish transfers

The local feed and the web feed work when you deny the local network permission.

## 8. Milestones

| Step | Result |
|---|---|
| M1 | Project setup, folder pick, scan |
| M2 | Local scroll feed, tuned until it meets section 3 |
| M3 | Grid, order, filters, favorites, settings |
| M4 | Browse: two source integrations, source selection, cards, search, watch page, save to phone |
| M5 | Discovery, pairing, offer, preview |
| M6 | Download, resume, hash check, notifications |
| M7 | Tests, size check, GitHub Actions, release v0.1.0 |

## 9. Tests

- Unit tests: protocol messages, offsets, resume, hash, file name cleaning
- JVM integration test: two peers on localhost send a 100 MB file
- Web source tests with a mock server: pages, bad JSON, timeouts, offline
- Sample media made with FFmpeg: one short file per main codec and image format
- Two real phones: discovery, pairing, preview, send, cancel, resume
- A folder with 5,000 files: scan time and scroll smoothness
- 200 fast swipes in a row: no crash, no stuck audio, stable memory

## 10. Release

- A tag v* starts GitHub Actions
- The workflow runs tests and lint, builds signed APKs (arm64-v8a, armeabi-v7a), creates SHA256SUMS.txt and publishes the GitHub Release
- The signing key stays in GitHub Secrets. You keep a private backup

## 11. Later ideas

Desktop version, send whole folders, PIN lock, hidden folders, picture in picture.
