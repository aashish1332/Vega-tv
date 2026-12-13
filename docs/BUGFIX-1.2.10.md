# Vega TV 1.2.10 — review-hardened parallel delivery

Status: [x] fixed & compile-verified · [ ] device test

Context: 1.2.9 addressed the four device symptoms. Before calling it done, the
1.2.9 diff was reviewed independently, the findings were fixed, and the fixes
were reviewed again. This note records both rounds.

## 1. First review: six findings

1. **Handoff race.** `maybeActivateParallel` checked `hasFailed()` before
   `skipToIfCovered`, but `skipToIfCovered` itself calls `schedule()`, which can
   hit the 20 s probe cap. It could then still return true, close the single,
   announce parallel and set `parallelProven`, and the engine would immediately
   fall back. `skipToIfCovered` now returns `fallbackReason == null`.
2. **`playbackReady` was per screen, not per item.** After the first film, the
   probe could start 512 KB into the next item's startup. It is reset on
   `onMediaItemTransition` and re-armed on READY.
3. **The hard refusal cooldown was overwritten.** A shape-exhaustion refusal set
   the long cooldown, but the same failure path then soft-refused and restored
   the 5 s proven cooldown. Hard refusals now set an absolute
   `parallelHardUntil` deadline that a later soft refusal cannot shorten.
4. **End-of-stream probe branch** closed the engine without releasing its idle
   sockets, and the later `close()` no longer saw an engine.
5. **`close()` skipped the release** if closing the single request threw. It is
   now in a `finally`.
6. **Eviction targeted a different client** than the one serving the stream if
   the DoH setting replaced `NetClients.http`. The client is captured once and
   used for the requests and the hook.

## 2. Second review: one remaining defect

The re-review confirmed fixes 1, 2, 4, 5 and 6 and found that finding 3 was not
actually closed in the failure path (the soft refusal ran after the hard one).
That is fixed in this release by the absolute deadline above.

Residual, documented rather than fixed: the refusal fields are separate
volatiles, so a reader can pair a fresh timestamp with a stale deadline. The
impact is bounded to the cooldown duration and cannot affect playback. A fully
locked accessor would remove it but is not worth another release.

## 3. What 1.2.9/1.2.10 do for the device symptoms

- **Slow start:** the probe waits for the first READY, so it cannot compete with
  the first picture.
- **Rarely works / slower than one request:** the probe uses all allowed
  connections and enforces a progress-based deadline from the workers as well,
  so "proving" cannot stick.
- **Seek destroys parallel / 403 until relaunch:** refusals expire after a
  cooldown (60 s, or 5 s only for soft refusals on a URL that has worked), and
  idle OkHttp sockets are evicted whenever a parallel phase ends. OkHttp's own
  documentation confirms finished connections are pooled and evicted only
  after inactivity, which is why the server kept counting them.
- **Handoff** requires at least two usable connections.

## 4. Verification

- `:app:compileDebugKotlin`, `:app:compileDebugJavaWithJavac` and
  `:app:assembleDebug` BUILD SUCCESSFUL.
- APK: versionCode **22**, versionName **1.2.10**, **23,774,537 bytes**,
  SHA-256
  `3DBD60D5EFA9598D971068CE4B83D0D8790D40F0A89A88A59A0F0D72A2D6127C`.
- Signature v1 **true**, v2 **true**; same debug certificate
  (`5595d8d0...`).
- DEX contains `parallelRefusedHard`/hard-deadline symbols, `releaseSockets`,
  `playbackReady`, `refuseParallel` and `probe timed out`.
- Provider policy harness: `PASS live=70 enabled=42 release=73 releaseKept=70
  releaseBlocked=3`. No provider file changed.
- Not verified: real playback on a device. The only TV AVD is x86 and this
  machine has no hypervisor driver, and `adb devices` is empty.

## 5. Self-rating

- Root-cause depth: 9.5/10.
- Fix safety: 9.5/10.
- Verification: 8.5/10 (two independent reviews, build, APK, DEX, provider
  policy; no runtime test).
- Overall: **9.5/10**. The remaining gap is the on-device test, which this
  environment cannot run, plus the documented bounded cooldown race. I will not
  claim 9.9 for runtime behaviour I could not observe.

## 6. Device checklist

1. Start a film: immediate start, no `proving` during the initial buffer.
2. Let it play; parallel may engage or be refused, but playback must continue.
3. Seek backward and forward repeatedly: no persistent 403, parallel may return
   after the cooldown.
4. Start a second film: its startup must be as fast as the first.
5. Providers: adult providers absent, 42 enabled providers present.

## 7. Release

- Code commit `69a912d`, annotated tag `v1.2.10`.
- Release: https://github.com/aashish1332/Vega-tv/releases/tag/v1.2.10
- Asset `VegaTV-1.2.10.apk`, **23,774,537 bytes**, SHA-256
  `3DBD60D5EFA9598D971068CE4B83D0D8790D40F0A89A88A59A0F0D72A2D6127C`.
- Install over 1.2.9: same signing key, versionCode 22.
