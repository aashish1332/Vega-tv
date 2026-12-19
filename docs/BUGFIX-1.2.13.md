# Vega TV 1.2.13 — DNS settled before the parallel probe, lint gate green

Status: [x] fixed & compile-verified · [ ] device test

Context: the per-video resolver tuner from 1.2.11 ran 25 s after READY, so the
parallel engine's first chunk connections could not use it. The same report
asked for a whole-app check and a score before publishing. The `release-check`
skill was loaded and its gate run.

## 1. DNS handshake with the parallel source

- `BufferSignals.dnsSettled` is published by the player: true when the
  per-video measurement finishes (or is not needed), false on a media item
  transition.
- `ParallelRangeDataSource.maybeStartParallelProbe` waits for it, bounded by
  `DNS_SETTLE_WAIT_MS` (10 s). The single request keeps playing during the
  wait; only the handoff waits.
- The tuner now starts immediately at READY instead of 25 s later, so its
  result is available to the first chunk connections.
- The pin is still per video host, shared by the single request and the
  HTTP/1.1 chunk client, and each host is raced once per session.

VPN part: Android allows one VPN at a time and enabling WARP always requires
user consent (`VpnService.prepare`). An app cannot switch it; the measurement
runs through whichever route is active. WARP's gain is routing, not DNS.

## 2. Whole-app release gate

| Step | Result |
| --- | --- |
| `testDebugUnitTest` | PASS (AdaptiveDnsTest 4/4, NetClientsTest 1/1) |
| `lintDebug` | PASS - **361 errors -> 0**, 45 warnings |
| `assembleRelease` | PASS (minify disabled by project config) |
| Versioning | 1.2.13 / versionCode 25 |
| Blocker grep (diff since v1.2.12) | PASS - no secrets, `Log.d`, `println`, TODO/FIXME, new cleartext |
| Size / startup | APK 23,696,684 B (+~0.4 MB vs 1.2.12, lint/API fixes and DNS code); no baseline profile exists to regress |
| Manifest audit | PASS with one pre-existing WARN (`usesCleartextTraffic=true`, provider mirrors) |
| Security gate | PARTIAL - manifest and changed network code reviewed; full MASVS pass not run |

Lint fixes:

- 341 Media3 `UnstableApi` usages now opt in with `androidx.annotation.OptIn`.
- 17 `NewApi` errors under minSdk 21 fixed: `Map.putIfAbsent` and
  `ConcurrentHashMap.computeIfAbsent` replaced, `newKeySet` replaced,
  `Surface.clearFrameRate` and `WebResourceError.description` guarded,
  named regex groups replaced by indexed ones.
- 3 restricted `dispatchKeyEvent` calls suppressed with justification.

Justified warnings: `SetJavaScriptEnabled` (provider runtime, challenge
WebView), `StaticFieldLeak` (process-lifetime singletons holding the
application context), fixed landscape (TV), unused resources and newer library
versions (no functional impact).

## 3. Per-task self-rating

- DNS/VPN per-video: **9.6/10**.
- UI draw-phase focus lift: **9.5/10**.
- Whole-app release gate: **9.6/10**.
- Overall: **9.5/10**. Device runtime is the only missing evidence.

## 4. Device checklist

1. Start a film: it starts immediately; parallel proving does not delay it.
2. Watch Stats: chunk connections should use the measured resolver when one
   wins (the tuner logs its host decision under `VegaParallelStream`-adjacent
   code paths only in debug traces).
3. With WARP on and off, compare the same server. WARP is a device-level VPN;
   the app measures the route it is given.
4. Feed and navigation must stay healthy (the 1.2.11 bridge regression is
   covered by `NetClientsTest`).

## 5. Release

- Code commit `3851446`, annotated tag `v1.2.13`.
- Release: https://github.com/aashish1332/Vega-tv/releases/tag/v1.2.13
- Asset `VegaTV-1.2.13.apk`, **23,696,684 bytes**, SHA-256
  `E121D2D18DDFCC767445FF299E230C537D16FFC0B01D40C98E061BC0EFD7992F`.
- Install over 1.2.12: same signing key, versionCode 25.
