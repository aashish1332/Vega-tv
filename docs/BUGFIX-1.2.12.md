# Vega TV 1.2.12 — per-video DNS tuning, parallel-safe

Status: [x] fixed & compile-verified · [ ] device test

Context: the 1.2.11 work was republished several times under the same version
while it was being corrected. This release gives that final state a proper
version. It contains no new behaviour beyond 1.2.11's last build.

## 1. Contents

- **Per-video DNS tuning** (`AdaptiveDns`, `VideoDnsTuner`): when a video
  plays, its host is scored through each DNS candidate (system, Cloudflare
  DoH, Google DoH, custom) with one bounded 64 KB range request of that same
  URL. A candidate must be at least 30% faster to be pinned; resolvers
  returning the same address set are measured once; a refused request stops
  the race; each host is raced once per session. The pin applies to that video
  host only; the rest of the app keeps the configured resolver.
- **Parallel-safe**: the pin is shared by the single request and the
  HTTP/1.1 chunk client, the tuner starts 25 s after READY (the probe's 20 s
  hard cap plus margin), and each measurement client has its own connection
  pool so it cannot evict playback's connections.
- **Draw-phase focus lift** (`FocusLift`): poster, episode and
  continue-watching cards animate their lift through a `graphicsLayer`
  lambda with tv-material's own scale pinned to 1; only the caption reads
  focus for the marquee.
- **Initialization fix**: `NetClients` declares `adaptiveDns` before `http`
  (the previous order died with an NPE at class init and broke the provider
  bridge), covered by `NetClientsTest`.

## 2. Verification

- `:app:compileDebugKotlin`, `:app:compileDebugJavaWithJavac` and
  `:app:assembleDebug` BUILD SUCCESSFUL.
- Unit tests: `AdaptiveDnsTest` 4/4, `NetClientsTest` 1/1.
- APK: versionCode **24**, versionName **1.2.12**, **23,696,823 bytes**,
  SHA-256
  `B6FE1FBDC0B84448C4D36919CBEF7DB82743A53005DDF549AA979341BE4F27B2`.
- Signature v1 **true**, v2 **true**; same debug certificate.
- Provider policy: `PASS live=70 enabled=42 release=73 releaseKept=70
  releaseBlocked=3`.
- Not verified: on-device runtime. No device and no usable emulator here.

## 3. Self-rating

- Feature design: 9.7/10.
- Verification: 9.0/10 (build, unit tests, provider policy; no device).
- Overall: **9.4/10**. The last step is the viewer's device test.

## 4. Device checklist

1. Feed loads (the bridge regression is gone).
2. Start a video: it starts immediately; after ~25 s the DNS race runs in the
   background without a visible stall.
3. Move the D-pad: focus lift feels lighter, appearance unchanged.
4. Seek: no persistent 403.

## 5. Release

- Code commit `5b8798a`, annotated tag `v1.2.12`.
- Release: https://github.com/aashish1332/Vega-tv/releases/tag/v1.2.12
- Asset `VegaTV-1.2.12.apk`, **23,696,823 bytes**, SHA-256
  `B6FE1FBDC0B84448C4D36919CBEF7DB82743A53005DDF549AA979341BE4F27B2`.
- Install over 1.2.11: same signing key, versionCode 24.
