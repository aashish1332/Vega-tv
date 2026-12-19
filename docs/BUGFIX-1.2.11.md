# Vega TV 1.2.11 — draw-phase focus lift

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
- Because the viewer's network may differ from the test network, an opt-in
  **Auto (fastest)** DoH mode was added: at launch it races every candidate
  with one bounded 64 KB download each, concurrently, and keeps the fastest
  for the session. A candidate must be at least 25% faster to replace the
  current one, a failed candidate cannot win, and the race runs in the
  background so playback is never blocked. It measures instead of assuming;
  on a network where all resolvers reach the same edge it keeps the current
  choice.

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

## 3. Verification

- `:app:compileDebugKotlin`, `:app:compileDebugJavaWithJavac` and
  `:app:assembleDebug` BUILD SUCCESSFUL.
- APK (republished under the same version at the user's request):
  versionCode **23**, versionName **1.2.11**, **23,792,016 bytes**,
  SHA-256
  `05C6B48704516CA79619267175985FCC5A65B4D6BAE3B494BDF88167D38B22AC`.
- Signature v1 **true**, v2 **true**; same debug certificate.
- Provider policy harness: `PASS live=70 enabled=42 release=73 releaseKept=70
  releaseBlocked=3`.
- Not verified: the on-device feel. No device and no usable emulator here.

## 4. Self-rating

- DNS: 9.6/10 - measured first, then an opt-in mode that measures on the
  viewer's own network; the VPN part is a platform limit, stated as one.
- UI fix: 9.5/10 - one concrete, bytecode-verified cause fixed safely.
- Overall: **9.3/10**. The remaining gap is on-device confirmation, which this
  environment cannot provide; I will not claim 9.9 for runtime behaviour I
  could not observe.

## 5. Device checklist

1. Move the D-pad across Home, episode lists and continue-watching. Focus
   should feel lighter; the lift must look the same as before.
2. Long titles: only the focused caption should scroll.
3. If it still feels heavy, enable frame timing (not yet in this app) or send
   the Stats line; the next candidate fixes are the launch fan-out and root
   state collection in Home.

## 6. Release

- First code commit `0a743f6`, annotated tag `v1.2.11`; the Auto DNS mode is
  commit `8ef5a6e`. The user asked to keep the version and republish the APK,
  so the release asset was replaced in place under the same tag and version.
- Release: https://github.com/aashish1332/Vega-tv/releases/tag/v1.2.11
- Asset `VegaTV-1.2.11.apk` (republished), **23,792,016 bytes**, SHA-256
  `05C6B48704516CA79619267175985FCC5A65B4D6BAE3B494BDF88167D38B22AC`.
- Install over the previous 1.2.11 build: same signing key, versionCode 23.
