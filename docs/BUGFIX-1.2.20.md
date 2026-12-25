# VegaTV 1.2.20 - Automatic direct-vs-WARP fallback

WARP is now an automatic fallback for slow streams instead of a manual switch:
the player measures the stream through every DNS resolver, only considers WARP
when no resolver is fast, proves the tunnel carries the stream, and keeps it
only when it is measurably faster. The player's WARP state is always visible,
and the DNS experiment returns to the app default when the player closes.

## What changed

- **Every resolver is measured before WARP is considered**
  (`VideoDnsTuner.measureResolvers`, `WarpDecision.kt`): the stream is probed
  through the current resolver, system DNS, Cloudflare DoH and Google DoH with
  isolated clients and bounded reads. WARP is tried only when the best measured
  resolver is below 600 KB/s (or every resolver failed).
- **WARP must prove itself** (`shouldKeepWarp`): the tunnel is kept only when
  the stream through WARP delivered bytes, the exit trace does not report
  `warp=off`, the tunnel is still up, and WARP is at least 1.3x faster than the
  best direct path. Otherwise it is torn down and direct playback continues.
- **Persistent WARP badge** (`WarpBadge` in `PlayerScreen.kt`): checking,
  connecting, connected, not-needed and not-connected states stay on screen
  outside the auto-hiding chrome, with the measured KB/s and failure reason.
- **Consent and tunnel lifecycle**: VPN consent is requested only after every
  resolver is slow; denial or failure leaves a clear retry badge. WARP is
  stopped on player exit, link change, or when auto WARP is disabled.
- **Review hardening**:
  - Short-circuit resolver measurement once one resolver proves direct is fast.
  - Serialise `tune()` and `measureResolvers()` probes so two background
    checks never compete for the same stream host.
  - Clear a link's settled verdict when a new assessment starts, preventing a
    stale "checking..." badge after a quick A -> B -> A server switch.
  - Stall retries only rerun a settled verdict (never cancel an in-flight
    measurement, consent dialog or probe; never tear down a connected tunnel).
  - Evict player HTTP/probe connection pools whenever WARP starts or stops so
    playback sockets do not bypass the tunnel or stay bound to a dead one.
  - Stop WARP off the main thread on player disposal (`WarpSession.stopAsync`).
  - Make the retryable badge focusable and OK-button clickable for TV remotes,
    with a focus ring and proper playback-key handling; sanitize error text.
- **Settings** describes the slow-only fallback and badge retry behaviour.

## Verification

- `:app:compileDebugKotlin` - passed
- `:app:testDebugUnitTest` - 29 tests, 0 failures
- `:app:lintDebug` - passed (0 errors, 47 baseline warnings)
- `:app:assembleDebug` - passed

## Build

- `versionCode 32`, `versionName 1.2.20`, minSdk 21, targetSdk 34.
- Artifact: debug-built `VegaTV-1.2.20.apk` (same signing key as earlier
  releases so installed TVs update in place).
- SHA-256: `9FE02D76B93413D852E95FCB58F8C2395B5BCA05B930901483B136D72BE1BDB8`.
