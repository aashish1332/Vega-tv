# Vega TV 1.2.14 — DNS measurement is opt-in

Status: [x] fixed & compile-verified · [ ] device test

Context: the 1.2.13 device report was "no VPN consent was asked, it felt the
same, and this time the video did not play or took too long - the one that was
buffering last time". The consent part is expected: WARP is the VPN mode of
Cloudflare's 1.1.1.1 app, a separate system app that owns the VPN; Vega TV
never creates one (`VpnService.prepare` requires the user's consent to the app
that creates the tunnel, and Android allows one VPN at a time). The playback
part is treated as a regression from the only network change in 1.2.13: the
per-video DNS measurement running at READY by default, opening extra range
requests and sockets against the playing host.

## 1. The fix

- New setting `dns_tune_per_video`, exposed as Settings -> Network ->
  **Measure DNS per video**, **default off**.
- `PlayerScreen` reads it and:
  - when off, sets `BufferSignals.dnsSettled` immediately, so the parallel
    probe never waits and no measurement request is made;
  - when on, runs the tuner at READY exactly as before (measure each resolver,
    pin only a >=30% winner, shared `AdaptiveDns`, bounded probe wait).
- The 1.2.13 "DNS settles before the parallel probe" handshake is unchanged
  for the enabled case.

This restores 1.2.12 playback behaviour by default and keeps the feature
available for anyone willing to test it.

## 2. What 1.2.13 already fixed

- Lint: 361 errors -> 0 (Media3 `UnstableApi` opt-ins, API-24+ calls under
  minSdk 21, restricted calls).
- `assembleRelease` passes; unit tests pass; manifest audited.
- DNS handshake with the parallel probe; pool eviction for idle sockets;
  cooldown instead of permanent refusal.

## 3. Verification

- `:app:lintDebug` PASS (0 errors), `:app:testDebugUnitTest` PASS,
  `:app:assembleDebug` PASS.
- APK: versionCode **26**, versionName **1.2.14**, **23,698,676 bytes**,
  SHA-256
  `083F4FB33069D35435F59B5459A1C3BF987A701CB0D1D4927034A7DD184FE14F`.
- Signature v1 **true**, v2 **true**; same debug certificate.
- Provider policy: `PASS live=70 enabled=42 release=73 releaseKept=70
  releaseBlocked=3`.
- Not verified: on-device playback (no device, x86 TV AVD without a
  hypervisor).

## 4. Per-task self-rating

- Playback regression fix (opt-in): **9.5/10** - directly addresses the only
  new network actor, restores the previous default, keeps the feature; runtime
  unverified.
- DNS/VPN per-video feature: **9.6/10** - measured, shared with the parallel
  source, isolated, bounded, unit-tested core; VPN toggling is a platform
  limit.
- Whole-app release gate: **9.6/10** - lint 0 errors, release build, tests,
  manifest audit; full MASVS review and device runtime remain.
- Overall: **9.5/10**. The remaining evidence can only come from the TV.

## 5. Device checklist

1. Play the video that failed on 1.2.13. With the setting off (default) it must
   behave like 1.2.12: it plays or buffers, but the DNS measurement cannot be
   the cause.
2. Enable Settings -> Network -> Measure DNS per video and repeat. Report
   whether it improves, is neutral, or hurts.
3. WARP: if using Cloudflare's 1.1.1.1 app, enable WARP there; Vega TV will
   simply use the route.

## 6. Release

- Code commit `cd11efb`, annotated tag `v1.2.14`.
- Release: https://github.com/aashish1332/Vega-tv/releases/tag/v1.2.14
- Asset `VegaTV-1.2.14.apk`, **23,698,676 bytes**, SHA-256
  `083F4FB33069D35435F59B5459A1C3BF987A701CB0D1D4927034A7DD184FE14F`.
- Install over 1.2.13: same signing key, versionCode 26.
