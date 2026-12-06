# Vega TV 1.2.6 — prove two range requests before the handoff, keep the single on a probe 403

Status: [x] fixed & compile-verified · [ ] device test

Context: 1.2.5 made the first picture reliable (the video now starts), but the
next device report was the 1.2.3 behaviour again: buffering while Stats showed
parallel, and 403 refusals shown as `parallel refused` / `connection limit`.
No device or logcat was available during this work, so the diagnosis below is
from the code and from RFC 9113; the missing runtime evidence is named at the
end.

## 1. What the code did (and why it could buffer)

1. **The handoff proof was too weak.** `PARALLEL_PROOF_BYTES` was 256 KB and
   `skipToIfCovered` only checks contiguous bytes. The first probe chunk is
   1 MB, so one accepted request could satisfy the proof on its own: the single
   request closed before a second range request had ever succeeded. If the
   second request was then refused, the player had only the first chunk and
   Media3's buffer, and the 403 ladder could run for seconds.
2. **A probe 403 ran the whole ladder.** While the single request was still
   open and feeding the player, a 403 on a chunk advanced through the 1 MB,
   connection-cap, open-ended, HTTP/2 and one-socket shapes, one burst per
   second. On a server that allows one connection, none of those shapes can
   succeed while the single holds the socket; the probe just competed with the
   single for up to `PARALLEL_PROBE_MS` (5 s).
3. **No stall signal.** The engine had no way to know the player had actually
   starved. `BufferSignals.starvationCount` existed (and is documented as read
   by this source) but was not wired into it, so the ladder could keep
   experimenting while the player drained.
4. **Post-handoff 403s could drain the buffer.** The ladder is useful when the
   buffer is healthy and the refusal is a range shape. With a thin buffer it
   only delays the fallback.

## 2. Why a 403 on an extra request is not a shape problem

RFC 9113 (HTTP/2), Section 5: a single connection carries multiple concurrent
streams, and Section 5.1.2 says exceeding the server's
`SETTINGS_MAX_CONCURRENT_STREAMS` is a **stream error** (`PROTOCOL_ERROR` or
`REFUSED_STREAM`), not an HTTP status. An HTTP 403 on an extra request is
therefore the server application refusing it -- a connection/account cap, a
range the server will not serve, or a credential rule -- and no request-shape
retry can change a connection cap while the proven request still holds the
socket.

This is why 1.2.6 tries exactly one other shape during the probe: the shared
HTTP/2 client. On an HTTP/2 connection it multiplexes onto the socket the film
is already using instead of opening a second one, so it is the only parallel
mode a one-connection server can accept. If that is refused too, the probe
stops.

## 3. The 1.2.6 changes

### 3.1 Two-request handoff proof

`PARALLEL_PROOF_BYTES` is now 2 MB. The first probe chunk is 1 MB, so two
contiguous megabytes can only exist after a second range request has delivered
a full megabyte. The single request closes only when both have succeeded.

### 3.2 Probe refusal ends the probe

- 403 during the probe: switch the chunk to the shared HTTP/2 client once and
  retry immediately. If that is refused too, mark the URL refused and keep the
  single.
- 429/503 during the probe: the usual host-limit cut runs, then the probe ends.
- A new playback stall during the probe (`BufferSignals.starvationCount`
  increased): abandon the probe and keep the single.

### 3.3 Post-handoff safety

- A 403 with less than one second of the selected bitrate buffered ahead
  (at least 2 MB, at most 8 MB) falls back to the single immediately instead of
  running the ladder.
- A playback stall after the handoff sets the fallback reason; the engine
  drains its buffered chunks (bounded by `DRAIN_TIMEOUT_MS` / `DRAIN_STALL_MS`)
  and reopens the single at the exact byte.

### 3.4 Window ramp

Bytes skipped by `skipToIfCovered` are no longer counted as consumed: they were
delivered by the single, not read from the engine. The window therefore stays
narrow until the player has actually read from the engine, so the head chunk
keeps the workers right after the handoff.

### 3.5 Deliberately unchanged

- The single-first open, the probe handoff through `skipToIfCovered`, and the
  `RangeFallbackDataSource` bounded-range recovery.
- The chunk sizes, the byte window and the 429/503 host-limit cut.
- The 1.2.3 adult-provider filter and every provider file.
- The spinner, the error card and `DefaultLoadErrorHandlingPolicy(4)`.

## 4. Verification

- `:app:compileDebugJavaWithJavac :app:compileDebugKotlin` BUILD SUCCESSFUL.
- `:app:assembleDebug` BUILD SUCCESSFUL.
- APK: versionCode **18**, versionName **1.2.6**, **23,768,209 bytes**,
  SHA-256
  `D0BF65A215C317B241727C967441DF4D7B6AA6DA4F00A24BD599E2861F57A3C5`.
- Signature: v1 **true**, v2 **true**, v3/v4 false, certificate SHA-256
  `5595d8d09c8b7e8cd9b261fb583a844889ec2957d23ee6e98ebefdc1d3b22252`
  (the same debug key as 1.2.5).
- The APK DEX (`classes13.dex`) contains `stopProving`, `lowWaterBytes`,
  `retrying on the shared HTTP/2 client`,
  `Playback stalled during the parallel probe` and
  `Server answered 403 with a thin buffer`, so the assembled APK carries this
  source.
- Provider policy harness, run against the exact `ProviderPolicy.kt` from this
  tree (SHA-256
  `4B7059BEC11996ADE39F41BD5EDC1DC221313C15E20C2640B7B3A38911542053`):
  `PASS live=70 enabled=42 release=73 releaseKept=70 releaseBlocked=3`.
  No provider file changed in 1.2.6.
- No device is attached, so runtime behaviour remains unconfirmed until the
  user's test.

## 5. Device checklist

Install `VegaTV-1.2.6.apk` (version 1.2.6) and test the server that showed the
403/buffering:

1. Play a film. It must start and keep playing. Stats should show
   `parallel Nx - one request first`, then either `parallel Nx` (handoff after
   two requests) or `single - parallel refused` (probe kept the single).
2. Watch for a 4-5 second buffer loop. There must be none: a refused probe now
   ends within one or two requests.
3. Seek, change quality and play another film on the same server. Playback must
   stay smooth; the Stats line must not cycle through `parallel` ->
   `single - fell back from parallel` -> 403.
4. Open Providers: pornhub, xHamster and MissAV must be absent and the 42
   enabled providers must remain.
5. If a server still buffers, capture the Stats source line and logcat lines
   tagged `VegaParallelStream` and `VegaPlayer`. That names the exact refused
   shape, which is the only missing evidence for that host.

## 6. Release

- Code commit `be8e1e5`, annotated tag `v1.2.6`.
- Release: https://github.com/aashish1332/Vega-tv/releases/tag/v1.2.6
- Asset `VegaTV-1.2.6.apk`, **23,768,209 bytes**, SHA-256
  `D0BF65A215C317B241727C967441DF4D7B6AA6DA4F00A24BD599E2861F57A3C5`.
  GitHub's asset digest matches.
- Install over 1.2.5: same signing key, versionCode 18.
- The released 1.2.3, 1.2.4 and 1.2.5 assets were not modified.
