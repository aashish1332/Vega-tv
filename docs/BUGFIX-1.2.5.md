# Vega TV 1.2.5 — the first picture never waits for a chunk request

Status: [x] fixed & compile-verified · [ ] device test

Context: 1.2.4 shipped the reordered 403 ladder and the `primed` gate. The next
device report was worse than the loop: the film never started, no 403 card
appeared, the Stats source line showed 403, and the spinner did not turn. The
user could not say whether that attempt was a fresh start or a seek, and no
device/logcat was available during this work. The diagnosis below is therefore
code-based; the missing runtime evidence is named at the end.

## 1. Why 1.2.4 could show 403 with no picture and no card

1.2.4 opened the chunk engine as soon as the URL had proven range support. The
`primed` gate only delayed the *second* chunk; the first chunk was still the
only source of the first picture. If that first chunk was refused with 403, the
player had no bytes: the single request was not open, so there was nothing to
fall back to until the ladder drained or the stall deadline fired.

The stall path then marked the URL `parallelRefused` and reopened the single at
the current position. If the server still counted the just-closed chunk
sockets, that reopen could also receive a 403. The result was a player with no
data and no error card for as long as the retries lasted.

Media3 1.4.1 explains the missing card. `DefaultLoadErrorHandlingPolicy(4)`:

- returns `min((errorCount - 1) * 1000, 5000)` for a 403 (the bytecode only
  returns "no retry" for parser, file-not-found, cleartext, unexpected-loader
  and position-out-of-range failures), so a 403 is retried with delays of 0,
  1, 2 and 3 seconds;
- treats 403 as fallback-eligible, so it can switch a track or renderer before
  surfacing `onPlayerError`.

The card is therefore not missing from the UI; it is delayed behind the
retries/fallback. The spinner was a `rememberInfiniteTransition`, which honours
the system animation scale. On a TV with animations turned off the arc can sit
still, which looks exactly like a hang.

The exact 1.2.4 Stats text (`single - fell back from parallel (HTTP 403)` or
`single - parallel refused`) and the `VegaParallelStream` logcat lines are still
needed to name the refused request shape on that host. They are not required
for the fix: the fix removes the dependency on a chunk request for the first
picture.

## 2. The 1.2.5 fix

### 2.1 One proven request first, on every open

`open()` now always opens the normal single request first, including every
seek, quality change and later video. That request is the one shape the server
has just accepted, and it feeds the player immediately. The URL's known range
support and total size are learned from its response.

`parallelPending` is set only after the response proves ranges (a 206, or
`Accept-Ranges: bytes` validated by the first chunk). The chunk engine does not
run yet.

### 2.2 Probe alongside the single, hand over only after a buffered prefix

After 512 KB have been delivered (`PARALLEL_AFTER_BYTES`), `read()` starts the
chunk engine at the player's current byte while the single request keeps
feeding. The engine's first chunk uses `singleFactory`, the same HTTP stack that
just opened the film; later chunks normally use the HTTP/1.1 `chunkFactory`.

The single is closed only when `Engine.skipToIfCovered(position, position +
256 KB)` returns true. That method:

- computes the contiguous prefix of bytes actually present in `Chunk.filled`;
- requires every byte through the 256 KB proof point to be present;
- then advances the engine's read position to the player's position using only
  those already-filled bytes.

No undelivered byte is skipped, and the single is never closed before the
engine can feed the player. A refused chunk therefore cannot stop the first
picture.

### 2.3 Every probe failure keeps the single

- Engine failure during the probe: the engine is closed, the URL is marked
  `parallelRefused`, and the single continues. Stats settles on
  `single - parallel refused`.
- Probe timeout (`PARALLEL_PROBE_MS = 5000`): the engine is closed, the URL
  stays single, and the single continues. Stats settles on
  `single - parallel slower than one request`.
- Single read failure during the probe: `recoverSingleAfterProbeFailure()`
  abandons the probe and reopens the single at the exact byte the player
  reached. The film does not stop for the delivery experiment.

No seek starts on a remembered chunk. The remembered-chunk path was removed:
a seek must never depend on a chunk request the server has not just accepted.

### 2.4 Shorter 403 bounds

| Constant | 1.2.5 | Effect |
| --- | --- | --- |
| `FORBIDDEN_STALL_MS` | 2000 ms | One request takes over sooner if the ladder cannot feed the player. |
| `DRAIN_TIMEOUT_MS` | 2000 ms | Buffered chunks are drained for at most 2 s. |
| `DRAIN_STALL_MS` | 750 ms | A drain with no progress is a dead socket, not a slow one. |
| Open/reopen retries | 3 attempts, 500 ms then 1000 ms | A transient socket-counting 403 clears; a persistent one reaches the card sooner. |

The 429/503 host-limit path, the chunk sizes, the byte window and the
`RangeFallbackDataSource` bounded-range recovery are unchanged.

### 2.5 Spinner

`VegaSpinner` is now driven from the frame clock (`withFrameNanos`) and reads
the angle inside the Canvas draw lambda. It turns whenever frames are drawn and
does not depend on the system animation scale. A draw-phase read costs no
recomposition.

### 2.6 Deliberately unchanged

- The 1.2.3 adult-provider filter and every provider file.
- The full movie-card quality labels.
- The player's error card, `tailFailed` near-end suppression and
  `DefaultLoadErrorHandlingPolicy(4)`. A genuine single-request 403 still
  reaches the card after the policy's retries.

## 3. Verification

- Compile after the final source edit:
  `:app:compileDebugJavaWithJavac :app:compileDebugKotlin` BUILD SUCCESSFUL
  (44 s).
- Clean assemble: `:app:clean :app:assembleDebug` BUILD SUCCESSFUL (58 s).
- APK: `app-debug.apk`, versionCode **17**, versionName **1.2.5**,
  **23,682,299 bytes**, SHA-256
  `119B65C553E790F80B5B40D4EA3FCF8D89ACF641033811D347F6F52377A64C82`.
- Signature: v1 **true**, v2 **true**, v3/v4 false, certificate SHA-256
  `5595d8d09c8b7e8cd9b261fb583a844889ec2957d23ee6e98ebefdc1d3b22252`
  (the same debug key as 1.2.4).
- The APK DEX (`classes13.dex`) contains `maybeStartParallelProbe`,
  `skipToIfCovered`, `proving while one request plays`,
  `single - parallel slower than one request`, `one request first` and
  `single - parallel refused`, so the assembled APK carries this source.
- Provider policy harness, run against the exact `ProviderPolicy.kt` from this
  tree (SHA-256
  `4B7059BEC11996ADE39F41BD5EDC1DC221313C15E20C2640B7B3A38911542053`):
  `PASS live=70 enabled=42 release=73 releaseKept=70 releaseBlocked=3`.
  The live manifest was re-fetched for this run; its SHA-256 is unchanged
  (`BED556BF62664EE596E0047B61C488919D8FD02DF2EF5C25FE32427A555A438F`),
  so all 70 current providers still survive the filter and all 42 enabled
  providers remain available. Only `pornhub`, `xhamster` and `missav` from the
  older 73-entry manifest are blocked.
- No provider file or manifest entry changed in 1.2.5. The enabled-provider
  endpoint check from the 1.2.4 cycle (all 42 enabled providers, 168/168
  `posts.js`/`meta.js`/`stream.js`/`catalog.js` responses HTTP 200) therefore
  describes the same provider code and manifest that this APK ships.
- Media3 1.4.1 `DefaultLoadErrorHandlingPolicy` was inspected from the resolved
  AAR. The 403 retry/fallback behaviour above is from its bytecode, not from
  documentation.
- No device is attached (`adb devices` is empty), so runtime behaviour remains
  unconfirmed until the user's test.

## 4. Device checklist

Install `VegaTV-1.2.5.apk` (version 1.2.5) and test the server that failed:

1. Play a film. It must start without a 403 card. The Stats source line should
   show `parallel Nx - one request first`, then either `parallel Nx` (handoff)
   or `single - parallel refused` / `single - parallel slower than one request`
   (probe kept the single). The spinner must turn.
2. Seek, change quality and play another film on the same server. The first
   picture must come from the single request every time; no 403 card and no
   4-5 second loop.
3. If the server refuses parallel, confirm playback continues on the single
   instead of stopping. The Stats line should say which shape was refused.
4. Open Providers. Pornhub, xHamster and MissAV must be absent; the list should
   show the 42 enabled providers, and several non-adult providers must still
   fetch posts.
5. If a specific server still fails, capture the Stats source line and logcat
   lines tagged `VegaParallelStream` plus `VegaPlayer`. Those lines name the
   request shape and the playback error, which is the only missing piece for
   that host.

## 5. Release

- Code commit `b5cb87a`, annotated tag `v1.2.5` (tag points at the code commit,
  matching the 1.2.4 convention).
- Release: https://github.com/aashish1332/Vega-tv/releases/tag/v1.2.5
- Asset `VegaTV-1.2.5.apk`, **23,682,299 bytes**, SHA-256
  `119B65C553E790F80B5B40D4EA3FCF8D89ACF641033811D347F6F52377A64C82`.
  GitHub's asset digest matches.
- Install over 1.2.4: same signing key, versionCode 17.
- The released 1.2.3 and 1.2.4 assets were not modified.
