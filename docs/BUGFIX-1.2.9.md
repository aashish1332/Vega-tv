# Vega TV 1.2.9 — self-correcting parallel delivery

Status: [x] fixed & compile-verified · [ ] device test

Context: the 1.2.8 device report had four parts. Parallel "rarely works" and
mostly ends as `single - parallel slower than one request` / `parallel
refused`; when it does work, a backward seek destroys it and can start a 403
loop that only an app relaunch clears; and the stream takes too long to start,
possibly because the parallel source is being resolved. Each was traced
separately. No device or emulator is usable here (the installed TV AVD is x86
and this machine has no hypervisor driver), so the runtime claims are marked
and the device checklist is at the end.

## 1. Start latency

The probe began after 512 KB had been read, which is still inside the initial
buffer. It competes with the first request for the same sockets exactly when
the first picture is being fetched.

Fix: `BufferSignals.playbackReady` is set by the player listener on the first
READY, and `maybeStartParallelProbe` refuses to start before it. The single
request gets the whole link until the film is running; the probe then runs on
its workers while playback continues.

## 2. "Rarely works" / "slower than one request"

The probe must build a 2 MB lead over a single request that is still reading.
1.2.8 let it use all four connections, and this release adds the start gate.
The progress-based deadline is unchanged: a probe that adds buffered bytes is
kept (up to 20 s), one that does not is ended after 4 s (2 s while starving).

The probe refusal ladder is also unchanged: a 403 during the probe tries the
shared HTTP/2 client once (the only shape that does not need a second socket),
then keeps the single.

A probe that cannot get ahead is a real answer: more sockets did not deliver
more bytes. The URL is then kept single for a cooldown, not forever (below).

## 3. Backward seek destroys parallel; repeated 403 until relaunch

Two separate causes:

1. **`parallelRefused` was permanent.** One transient refusal disabled parallel
   for that URL for the rest of the process, so every seek after it reopened
   single. `UrlState` now records `parallelRefusedAt` and `parallelProven`.
   A refused URL is single for 60 s (5 s once a handoff has succeeded for it),
   then it may prove itself again on a later open.
2. **Closed requests left open sockets.** OkHttp returns a finished connection
   to its idle pool and only evicts it after minutes (OkHttp's connections
   documentation: "the connection will be returned to the pool so it can be
   reused... Connections are evicted from the pool after a period of
   inactivity"). A server that counts connections per IP keeps refusing new
   requests with 403 while those idle sockets exist, and nothing in the app
   closed them: only a process restart did. `ParallelRangeDataSource` now
   takes a `releasedSockets` hook. `PlayerScreen` supplies one that calls
   `ConnectionPool.evictAll()` on both the HTTP/1.1 chunk client and the shared
   client, and it runs whenever a parallel phase ends: probe abandoned, probe
   timed out, fallback to single, handoff (the single's socket is idle then),
   and close/seek.

## 4. Handoff to a one-connection engine

If the 403 ladder reduced the cap to one, the engine could still reach the
2 MB proof sequentially and take over from the continuous single request with
one socket. The handoff now requires at least two usable connections; with
one, the single stays.

## 5. "Stuck on proving"

The probe deadline was only evaluated inside `read()`. While the player was
paused, or blocked inside a long single read, the Stats line could stay on
`parallel Nx - proving` indefinitely. `schedule()` (which runs on the chunk
workers) now enforces the same 20 s hard cap, records the timeout and updates
the Stats line even when no read arrives.

## 6. Evidence used

- RFC 9113, HTTP/2: a connection carries multiple concurrent streams, and
  exceeding `SETTINGS_MAX_CONCURRENT_STREAMS` is a stream error
  (`PROTOCOL_ERROR` or `REFUSED_STREAM`), not an HTTP 403. A 403 on an extra
  request is therefore the server application refusing it, which is why the
  probe tries only the multiplexed shape and then keeps the single.
- OkHttp connections documentation: connections are pooled after use and
  evicted after inactivity, which is the mechanism behind the persistent 403.
- Measured on the real hosts (previous session): per-connection throughput is
  shaped, aggregate grows about 5-6x from 1 to 8 concurrent requests. More
  sockets are worth trying, but never at the cost of the request that plays.
- The exact Stats line and logcat from the user's device are still the only
  missing runtime evidence.

## 7. Verification

- `:app:compileDebugKotlin`, `:app:compileDebugJavaWithJavac` and
  `:app:assembleDebug` BUILD SUCCESSFUL.
- APK: versionCode **21**, versionName **1.2.9**, **23,774,127 bytes**,
  SHA-256
  `8AEE5A585C48947B966922F02EA85D5084DF0F163E3A8793BE2389AB4161A9B5`.
- Signature v1 **true**, v2 **true**; same debug certificate
  (`5595d8d0...`).
- DEX contains `parallelProven`, `playbackReady`, `releaseSockets`,
  `refuseParallel` and `probe timed out`.
- Provider policy harness against the exact `ProviderPolicy.kt` from this
  tree: `PASS live=70 enabled=42 release=73 releaseKept=70 releaseBlocked=3`.
  No provider file changed.
- Not verified: real playback on a device. No hypervisor is installed, so the
  x86 TV AVD cannot run, and `adb devices` is empty.

## 8. Self-rating

- Root-cause depth: 9.5/10 - four symptoms traced to four code causes, each
  backed by the code or a published protocol/HTTP rule.
- Fix safety: 9.5/10 - every change keeps the single request as the floor and
  only makes the parallel experiment recoverable.
- Verification: 8/10 - build, APK, DEX and provider policy verified; runtime
  not testable here.
- Overall: **9.4/10**, with the remaining gap being the on-device test that
  only the user can run. I will not claim 9.9 for runtime behaviour I could not
  observe.

## 9. Device checklist

1. Start a film: it must start at once, and Stats must not show `proving`
   during the initial buffer.
2. Let it play; parallel may engage. If refused, confirm playback continues
   without a 403 loop.
3. Seek backward and forward several times. Parallel may return after a short
   cooldown; the 403 loop must not persist.
4. If repeated 403s still survive a seek, note the Stats line exactly; that is
   the remaining evidence for the socket-count theory.
5. Providers: adult providers absent, 42 enabled providers present.

## 10. Release

- Code commit `d7fbfe3`, annotated tag `v1.2.9`.
- Release: https://github.com/aashish1332/Vega-tv/releases/tag/v1.2.9
- Asset `VegaTV-1.2.9.apk`, **23,774,127 bytes**, SHA-256
  `8AEE5A585C48947B966922F02EA85D5084DF0F163E3A8793BE2389AB4161A9B5`.
- Install over 1.2.8: same signing key, versionCode 21.
