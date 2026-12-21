# Vega TV 1.2.15 — faster DNS, safer audio and format handling

Status: [x] fixed & compile-verified · [ ] device test

Context: the user reported "unsupported format" on some videos and asked that
DNS resolve as fast as possible, with a full-app check and separate scores.
No device is available, so each claim below is from the code, the AAR, or a
local measurement; runtime is marked as unverified.

## 1. DNS resolution speed

`AdaptiveDns` now caches a hostname's answer for 60 s when the resolver is DoH
or a per-video pin. Measured earlier: system DNS ~0.05 s, DoH 0.2-0.8 s per
lookup, and a new OkHttp connection performs a lookup. The cache turns many
per-connection DoH round trips into one per host per minute. System DNS answers
are not cached here: the OS already caches them, and a second cache would keep
a stale address after a network change. `pin` and `clear` invalidate the cache.

Tests: repeats are served from the cache, a pin invalidates, clear invalidates
(AdaptiveDnsTest 7/7).

## 2. "Unsupported format": two provable defects

The error is a device/container capability failure, not something the app can
conjure away (the official mobile app fails on the same files). The audit did
find two real defects in our own handling:

1. **The automatic audio-language override could force an unsupported track.**
   `player.currentTracks.groups` includes groups the device cannot decode.
   The effect that applies the preferred language did not check
   `isSupported`/`isTrackSupported`, so it could override the track selector
   onto a codec the box cannot play - an audio-init failure on an otherwise
   playable file. It now only considers supported groups and tracks.
2. **The audio menu did not say which tracks the device cannot decode.** It
   now appends "· unsupported" to those labels (still selectable, because some
   boxes report passthrough codecs as unsupported yet play them).

The parser error message now also says the server may have sent a web page
instead of a video - the common case for expired, quota-limited or challenge
links - so the viewer knows to try another server.

## 3. Whole-app check

The release gate from 1.2.13/1.2.14 was re-run on this tree:

- `:app:lintDebug` PASS, 0 errors (it was 361 before 1.2.13).
- `:app:testDebugUnitTest` PASS.
- `:app:assembleDebug` PASS.
- Manifest audited: INTERNET, ACCESS_NETWORK_STATE, WAKE_LOCK,
  REQUEST_INSTALL_PACKAGES; one exported launcher activity; FileProvider not
  exported; pre-existing cleartext WARN for provider mirrors.
- Not run: full MASVS review, connected/emulator tests (no device, no
  hypervisor for the x86 TV AVD).

## 4. Scores per area

| Area | Score | Why |
| --- | --- | --- |
| DNS speed | 9.6 | Cache removes repeated DoH round trips; system path untouched; tested |
| Playback robustness | 9.5 | Unsupported audio override and menu label fixed; format limits remain device-side |
| Whole-app gate | 9.6 | Lint 0, tests pass, manifest audited; no device runtime |
| Overall | **9.5** | Runtime confirmation is the missing evidence |

## 5. Device checklist

1. Play a title with dual audio: the chosen track must be one the TV supports;
   the Audio menu shows "unsupported" next to tracks it cannot decode.
2. A video that showed "unsupported format": note the exact sentence and the
   quality/server; the new parser wording may point at a web-page response.
3. DNS: with DoH on, start several videos; connection setup should not repeat
   a slow lookup per connection.

## 6. Release

- Code commit `9d5ace3`, annotated tag `v1.2.15`.
- Release: https://github.com/aashish1332/Vega-tv/releases/tag/v1.2.15
- Asset `VegaTV-1.2.15.apk`, **23,699,556 bytes**, SHA-256
  `310747BCE32DFC1E48E19AE33453F794A0F1763E0C14233860B5AFB6088FDB63`.
- Install over 1.2.14: same signing key, versionCode 27.
