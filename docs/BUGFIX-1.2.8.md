# Vega TV 1.2.8 — the probe uses every allowed connection

Status: [x] fixed & compile-verified · [ ] device test

Context: after 1.2.7 the device still settled on
`single - parallel slower than one request`. The same report said 4khdhub's
Spider-Man: Brand New Day (4K IMAX HDR, 81.94 GB) does not play in the app.
No device or logcat is available during this work; the runtime symptom is
still unknown and is asked for at the end.

## 1. Why the probe still timed out

The probe must build a 2 MB contiguous lead while the single request keeps
playing. `window()` limited the probe to two chunk requests (`min(2,
connections)`), so the engine's aggregate was two connections against the
single's one. On a host that shapes connections the lead grows slowly, and a
slow host can miss the 20 s cap even when parallel is several times faster
than the single.

## 2. The change

During the probe the chunk window is now the full allowed connection count
(up to four), so the engine can build the lead with every socket the URL is
allowed. Everything else is unchanged:

- the single request still opens first and keeps feeding the player;
- the handoff still requires 2 MB contiguous (the first chunk is 1 MB, so a
  second request must have delivered a full megabyte);
- a refused probe still keeps the single, and a stall still tightens the
  deadline.

## 3. Spider-Man: Brand New Day, 81.94 GB on 4khdhub

The live stream was resolved by hand from the site:

- `4khdhub.one` -> `/spider-man-brand-new-day-movie-8279/`
- the 81.94 GB 2160p iMAX WEB-DL HDR DV item -> HubCloud
- `hubcloud.mov/drive/iyg1esssz0jasyz` -> `gamerxyt.com/hubcloud.php?...`
- the provider's first stream is **CF Storage**: a direct signed Cloudflare R2
  URL.

Measured on 2026-12-08 with HTTP range requests:

- **The file is real:** `Content-Range: bytes 0-1023/87981804839`
  (81.94 GiB).
- **Bounded ranges return 206**, and an open-ended `bytes=0-` also returns 206
  with a full `Content-Range`. Unlike the Interstellar/GDrive source, nothing
  here refuses the app's first request.
- **OkHttp 4.12.0** (the app's exact HTTP stack) parses the signed URL without
  changing it (`canonical-url-same=true`) and receives 206 with the right
  `Content-Range`, so the app's request shape is not what breaks the link.
- **Throughput:** 2.5-6 s to first byte; one connection 0.14-0.29 MB/s;
  0.38 MB/s at 4 concurrent requests; 0.84 MB/s at 8. The test machine's own
  link measures 4.3 MB/s (36 Mbps), so the host is the limit, not the link.
- The film averages about 97 Mbps (roughly 12 MB/s). At the measured rates it
  cannot play continuously from this machine, even with parallel delivery. A
  faster path to the CDN could change that on the viewer's TV.

So the source itself is alive and seekable; the "does not play" symptom is
either the host's throughput on the viewer's path or a player-side failure
(container/codec) that cannot be reproduced here. The exact on-screen result
would separate those.

## 4. Deliberately unchanged

- Search's per-provider rails from 1.2.7.
- The 1.2.3 adult-provider filter and every provider file.
- Chunk sizes, the byte window, the 429/503 host-limit cut, the 403
  request-shape ladder after a handoff, and the single-first open.

## 5. Verification

- `:app:assembleDebug` BUILD SUCCESSFUL.
- APK: versionCode **20**, versionName **1.2.8**, **23,686,796 bytes**,
  SHA-256
  `8BA05B3DB62592CD1EB471BF6B2CCD521ADD5102F00200E3B60600E9D7C22214`.
- Signature v1 **true**, v2 **true**; same debug certificate.
- Provider policy unchanged (no provider file touched):
  `PASS live=70 enabled=42 release=73 releaseKept=70 releaseBlocked=3`.

## 6. Device checklist

1. Play the server that showed `single - parallel slower than one request`.
   Stats should reach `parallel Nx` if the host scales with connections.
2. Play Spider-Man: Brand New Day 4K IMAX HDR (81.94 GB) on 4khdhub. Report
   the exact symptom if it still fails: error-card text, spinner forever, or
   black screen, plus the Stats source line.
3. Confirm the provider rails in Search still show each provider's name.

## 7. Release

- Code commit `0684346`, annotated tag `v1.2.8`.
- Release: https://github.com/aashish1332/Vega-tv/releases/tag/v1.2.8
- Asset `VegaTV-1.2.8.apk`, **23,686,796 bytes**, SHA-256
  `8BA05B3DB62592CD1EB471BF6B2CCD521ADD5102F00200E3B60600E9D7C22214`.
- Install over 1.2.7: same signing key, versionCode 20.
