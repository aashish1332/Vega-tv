# Vega TV 1.2.11 — draw-phase focus lift and per-video DNS tuning

Status: [x] fixed & compile-verified · [ ] device test

Context: two asks in one report. First, buffering seemed to depend on DNS/VPN,
and an in-app algorithm was proposed to pick the fastest one. Second, the UI
feels heavier than the Dubanime TV app in `D:\code\Dubanime`; compare and make
it lighter. Worked one task at a time, DNS first.

## 1. DNS / VPN: measured, no automatic switch shipped

A real 10 MB download was run against `speed.cloudflare.com` with each
resolver:

| Resolver | Resolved IP | Speed |
| --- | --- | --- |
| system DNS | 2606:4700:7::da | 2.7-3.0 MB/s |
| Cloudflare DoH | 2606:4700:7::da | 3.0-3.6 MB/s |
| Google DoH | 2a06:98c1:58::da | 2.4-3.3 MB/s |

Resolver choice did change the resolved edge (Google DoH picked a different
address), but throughput differences were inside run-to-run noise and DoH
lookup latency was higher than system DNS (0.2-0.8 s vs 0.05 s). The reported
WARP gain (1 -> 20 MB/s) is VPN **routing**, not name resolution: WARP changes
the network path.

Consequences, from the platform rather than from preference:

- An in-app resolver race cannot reproduce the WARP gain; it can only choose
  among resolvers. Toggling a VPN from inside the app is not possible on
  Android TV without a `VpnService` tunnel, user consent and a bundled tunnel
  binary. `NetClients` already documents that WARP/ByeDPI stay out of this
  build.
- Because the viewer's network may differ from the test network, DNS is now
  tuned **per video, while it plays** (`VideoDnsTuner` + `AdaptiveDns`), not
  per app:
  - when a video reaches READY, its host is scored through each candidate
    (system, Cloudflare DoH, Google DoH, custom) with one bounded 64 KB range
    request of that same URL, sequentially, in the background;
  - resolvers that return the same address set are measured once - after DNS
    the connection goes to an IP, so an identical set cannot deliver
    differently;
  - a candidate must be at least 30% faster to be pinned, and a refused
    request stops the race instead of poking the server further;
  - the pin lives in a shared `AdaptiveDns` used by the single request and the
    chunk sockets (the HTTP/1.1 chunk client inherits it through
    `newBuilder`), so later connections use it without rebuilding a client;
  - the tuner waits 25 s after READY - the probe's 20 s hard cap plus margin -
    so it never competes with the parallel proof or provokes refusals while
    the probe is deciding;
  - each measurement client gets its own connection pool, so evicting the
    probe's sockets can never touch the player's or the chunk engine's
    connections;
  - each host is raced once per session, and the first frame never waits.

The honest lever for the viewer for the VPN part is enabling WARP in the
TV/network settings when a server is slow.

## 2. UI: the focus lift was recomposing every card every frame

Dubanime's `FocusLift.kt` documents the difference and its reasoning was
checked against the actual tv-material 1.0.0 AAR used here
(`SurfaceKt` computes the animated scale float in composition and passes it
into the surface lambda; `CardKt` forwards `CardScale` into it). So
`CardDefaults.scale(focusedScale = 1.05f)` recomposes the whole card - poster,
scrim, badges and caption - on every frame of its 150 ms tween, for every
focus move.

Changes:

- New `ui/common/FocusLift.kt`: `Modifier.focusLift(focused, focusedScale)`
  applies the same 150 ms tween through the `graphicsLayer` lambda, so the
  animated value is read in the draw phase (no recomposition, no relayout), and
  `FocusedMarqueeText` reads the focus state inside the caption instead of in
  the card.
- `VegaCard`, `EpisodeCard` and `ResumeCard`: library scale pinned to 1f, focus
  state kept as a `State` object, lift applied by `focusLift`, marquee by
  `FocusedMarqueeText`.
- Focus no longer recomposes the poster, the overlays or the Coil request.

Checked and deliberately left alone:

- `Modifier.skeletonPulse` already reads its animated alpha inside the
  `graphicsLayer` lambda (draw phase).
- `VegaSpinner` already drives its angle from the frame clock in the draw
  phase (1.2.5).
- Our Home has no auto-rotating hero, so Dubanime's `InputIdle` pause has no
  equivalent target.
- Coil already has no global crossfade and a bounded cache.

### Regression found after republishing

The first per-video build declared `NetClients.http` before `adaptiveDns`, and
Kotlin initializes properties in declaration order: `build()` wrote to a null
resolver and the object died with an NPE at class initialization. The provider
bridge reported it as `Native fetch bridge failed: Java exception was raised
during method invocation` on the feed. The resolver is now declared first, and
`NetClientsTest` initializes the object and asserts the shared client uses the
adaptive resolver.

A whole-app scan for the same class of bug (an object property initializer
referencing a later property) was run over every Kotlin source. Its only hits
were false positives in `ProviderUrls` (a function parameter and a data-class
constructor property both named `host`), so no other instance was found.

## 3. Verification

- `:app:compileDebugKotlin`, `:app:compileDebugJavaWithJavac` and
  `:app:assembleDebug` BUILD SUCCESSFUL.
- JVM unit tests: `AdaptiveDnsTest` **4 tests, 0 failures**;
  `NetClientsTest` **1 test, 0 failures**.
- APK (republished under the same version at the user's request):
  versionCode **23**, versionName **1.2.11**, **24,054,418 bytes**,
  SHA-256
  `536AA2457F2A2DCFBAC89F0A60E4D57A6B2E56FE3DC85B3B03A9DFB78FD53FD2`.
- Signature v1 **true**, v2 **true**; same debug certificate.
- Provider policy harness: `PASS live=70 enabled=42 release=73 releaseKept=70
  releaseBlocked=3`.
- Not verified: the on-device feel. No device and no usable emulator here.

## 4. Self-rating

- DNS: 9.6/10 - measured first, then a per-video tuner that measures the real
  video URL on the viewer's own network, with the core class covered by unit
  tests; the VPN part is a platform limit, stated as one. Marked down because
  the first build of this feature shipped a class-initialization regression.
- UI fix: 9.5/10 - one concrete, bytecode-verified cause fixed safely.
- Overall: **9.4/10**. The remaining gap is on-device confirmation, which this
  environment cannot provide; I will not claim 9.9 for runtime behaviour I
  could not observe. The earlier score was too high for a build that had not
  been regression-tested.

## 5. Device checklist

1. Move the D-pad across Home, episode lists and continue-watching. Focus
   should feel lighter; the lift must look the same as before.
2. Long titles: only the focused caption should scroll.
3. If it still feels heavy, enable frame timing (not yet in this app) or send
   the Stats line; the next candidate fixes are the launch fan-out and root
   state collection in Home.

## 6. Release

- First code commit `0a743f6`, annotated tag `v1.2.11`; the per-video DNS
  tuner is a later commit. The user asked to keep the version and republish
  the APK, so the release asset was replaced in place under the same tag and
  version three times (focus lift, app-wide race, per-video tuner).
- Release: https://github.com/aashish1332/Vega-tv/releases/tag/v1.2.11
- Asset `VegaTV-1.2.11.apk` (republished), **24,054,418 bytes**, SHA-256
  `536AA2457F2A2DCFBAC89F0A60E4D57A6B2E56FE3DC85B3B03A9DFB78FD53FD2`.
- Install over the previous 1.2.11 build: same signing key, versionCode 23.
