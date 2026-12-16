# M5 Nearby validation

2026-12-16 · Android 11, API 30, ARM64 debug builds

## Two Android emulators

The sender indexed the synthetic seek.mp4 and sample.avif fixtures in Movies/NekoSend. The receiver started with an empty Movies library. Both used Android's system folder picker.

| Check | Result |
| --- | --- |
| Wi-Fi discovery | Each emulator advertised a separate private IPv4 endpoint and displayed the other device's name |
| Selection | The feed share button selected the video. Edit selection added the photo |
| Pairing | Both screens showed the same six digits. Both users confirmed |
| Review | Both thumbnails appeared with names and sizes. The MP4 showed 32 seconds. The original AVIF label was image/unknown, corrected and retested in NearbyTest |
| Preview | AVIF rendered and MP4 played. Seeking and pausing worked before acceptance |
| Before acceptance | No offered media in the receiver's Movies tree |
| After acceptance | Both files in Movies/Received. The receiver's library counted one video and one photo, and its feed played the video |

Independent SHA-256 checks on both devices matched.

| File | SHA-256 |
| --- | --- |
| sample.avif | d84bd408fc4cd5b0df3f5d1c1f6592c0c504bbf543f660b0db8785e6fc913342 |
| seek.mp4 | 10c1a661f5cb5c471f0fa6ee3357aa3d4c7fc1bf17eef078a6dbf586448a5cc0 |

## Automated checks

- Five JVM tests cover offer serialization, metadata and range rejection, preview followed by acceptance, SHA-256 and a 100 MiB loopback transfer. The loopback test exercises framing over TCP. Android exercises mutual TLS.
- NearbyTest used two Android Keystore identities on one emulator. It verified the manual IP endpoint path, matching codes, one-sided confirmation withholding metadata, cancellation before confirmation, decline after preview, reads crossing 256 KiB blocks, acceptance and digest verification.
- PhotoFeedTest and FeedControlsTest passed for shuffle stability, five photo formats and feed gestures.
- The tests used synthetic fixtures. No third-party services are required for Nearby.

## Remaining checks

Test two physical phones, Android 17 permission denial and recovery, Wi-Fi disconnection, provider-specific rename failures, long offers and large transfers. Background transfers, notifications and resume remain in M6.

## Implementation notes

Preview uses an Android read-only proxy file descriptor backed by TLS range requests. There is no local HTTP listener or temporary preview file. Both phones confirm each offer. Local Android Keystore keys sign the TLS handshake. A self-signed certificate proves possession of a key, and users authenticate the peer by comparing the fresh codes. Android lint flags the custom trust manager. It is confined to Nearby and does not affect website or updater TLS.
