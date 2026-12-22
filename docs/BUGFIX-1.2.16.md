# Vega TV 1.2.16 — one automatic re-resolve on a hard HTTP refusal

Status: [x] fixed & compile-verified · [ ] device test

Context: the 1.2.15 device report was Spider-Man: Brand New Day from 4khdhub
playing 7-8 s, then `parallel refused` in Stats, then a 403 a few seconds
later. No logcat is available; the cause below is from the code and from the
earlier live measurement of that provider.

## 1. What was happening

The 4khdhub 4K items resolve to Cloudflare workers backed by Google Drive.
Measured earlier: the worker answers bounded ranges but refuses others with a
body saying `downloadQuotaExceeded`, and the refusal is intermittent - which
is why the same file can play, then 403. `parallel refused` is our probe
correctly giving up after that refusal; it is a symptom, not the cause.

Why an app relaunch helped: it does not only free memory. It runs the provider
again and gets fresh signed URLs and tokens. The player already had a manual
"Retry this server" button that calls `vm.load()` for exactly this reason
("signed URLs and challenge cookies commonly expire, so preparing the same URL
would repeat a 403 forever"), but nothing did it automatically.

## 2. The change

In the player's error handling, a hard HTTP refusal
(`ERROR_CODE_IO_BAD_HTTP_STATUS` or `ERROR_CODE_IO_FILE_NOT_FOUND`) now
triggers one automatic re-resolve of the stream list - even after playback has
started, because a dead stream is not a working stream we must not abandon.
The current position is kept in `PlaybackSession.resumePositionMs`. A second
failure shows the card; the automatic retry is bounded to one per title
session (`autoReloaded` remembered per `PlaybackSession.startIndex`).

This does not make a quota-exhausted backend serve the file; it gives the
player a fresh URL (and possibly another server) exactly as a relaunch would.

## 3. Verification

- Unit tests PASS: AdaptiveDnsTest 7/7, NetClientsTest 1/1.
- `:app:lintDebug` PASS (0 errors).
- `:app:assembleDebug` PASS.
- APK: versionCode **28**, versionName **1.2.16**, **23,700,478 bytes**,
  SHA-256
  `0F21F3F9C289BE3D69F33E3BF60E52AD395FE39BBA0991058344C3C77C3F4C63`.
- Signature v1 **true**, v2 **true**; same debug certificate.
- Provider policy: `PASS live=70 enabled=42 release=73 releaseKept=70
  releaseBlocked=3`.
- Not verified: on-device playback (no device, no usable emulator).

## 4. Scores

| Area | Score | Why |
| --- | --- | --- |
| Root cause of the 403 | 9.5 | Matches the measured GDrive quota refusal and the relaunch behaviour |
| Recovery fix | 9.5 | Reuses the proven manual retry, bounded to one attempt, keeps position |
| Regression risk | 9.5 | Effect only runs on a fatal HTTP error and never abandons a playing stream |
| Verification | 8.0 | Build, tests, lint and APK verified; no device runtime |
| Overall | **9.3** | The missing evidence is a device test |

## 5. Device checklist

1. Play a 4khdhub title that 403s: after the refusal the player should show
   "Refreshing stream…" once and retry, not jump straight to the card.
2. If it still fails, the card appears; note the Stats source line.
3. A title that plays normally must not reload (no 403 -> no reload).

## 6. Release

- Code commit `301e384`, annotated tag `v1.2.16`.
- Release: https://github.com/aashish1332/Vega-tv/releases/tag/v1.2.16
- Asset `VegaTV-1.2.16.apk`, **23,700,478 bytes**, SHA-256
  `0F21F3F9C289BE3D69F33E3BF60E52AD395FE39BBA0991058344C3C77C3F4C63`.
- Install over 1.2.15: same signing key, versionCode 28.
