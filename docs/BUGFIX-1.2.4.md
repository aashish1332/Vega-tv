# Vega TV 1.2.4 — stop the 403 fallback loop, keep the head request on the only socket

Status: [x] fixed & compile-verified · [ ] device test

Context: 1.2.3 shipped the adult-provider filter and the UI pass; the playback
engine was unchanged from 1.2.2. The next device report was the 403 fallback
loop again, now with a steady 4–5 second buffering cadence: the Stats overlay
showed parallel, then `single - fell back from parallel`, then 403 again on the
next open. This note records the code-confirmed cause and the smallest fix.

No device is attached during this work (`adb devices` is empty), so runtime
behaviour is marked [B] only after the user's test. Every claim below is backed
by the code in this tree or by a resolved Media3 1.4.1 artifact. The one thing
that cannot be checked without the device is which request shape the provider
actually refuses; the Stats line and `VegaParallelStream` logcat still name it.

## 1. Why the loop repeated

`ParallelRangeDataSource` had three interacting behaviours:

1. **The ladder reached one connection last.** The 1.2.2 order was 3 sockets,
   2 sockets, 1 MB ranges, open-ended ranges, HTTP/2, then 1 socket. At startup
   only one chunk is running, so the 3- and 2-socket steps were no-ops: they
   changed the cap but not the request count. The ladder then spent one
   `FORBIDDEN_BURST_MS` (1 s) on each remaining shape, reaching one connection
   at about 4.4 s.
2. **The stall deadline fired first.** `FORBIDDEN_STALL_MS` is 4 s. When the
   player ran dry while the ladder was still retrying, the engine fell back to
   one request at 4 s — before the one-connection shape was ever tried. That is
   the 4–5 s buffer.
3. **The fallback did not remember the refusal.** The stall fallback set
   `fallbackReason = "HTTP 403"` but deliberately left `parallelRefused` false,
   so the next `open()` — a seek, a quality change or the player's own 403
   retry — started parallel again and repeated the same 4 s stall.

A fourth issue made the one-connection case worse: `schedule()` started the
head chunk and the second chunk in the same call. On a server that allows one
request, either could win the socket. When the head lost, the reader had no
bytes while the head retried, so the fallback happened even though the second
chunk was healthy.

Media3's `DefaultLoadErrorHandlingPolicy(4)` retries a 403 with delays of 0, 1,
2 and 3 seconds. Combined with the 4 s data-source stall, that produces exactly
the observed 4–5 second cadence and makes the next retry re-enter parallel.

## 2. The fix

### 2.1 The head owns the first request (`primed`)

`Engine` now starts with one chunk only. The first bytes from that head chunk
set `primed` and call `schedule()`; the normal 1→2→8 chunk window then ramps up.
The first byte is not delayed — the reader consumes a chunk as it fills — but a
second request cannot take the only socket before the URL has proved it can
serve the first one.

### 2.2 The ladder learns the real concurrency in one burst

`advanceForbiddenShape` now runs:

| Shape | What changes | Why |
| --- | --- | --- |
| 0 | 1 MB bounded range | The official client's 403 probe. If the URL already streams 1 MB ranges, the same shape is retried once instead of advancing, so a transient 403 does not cost parallel delivery. |
| 1 | cap to the number of requests still working | On a one-connection server the head is still downloading, so the cap becomes 1 and the next retry uses one socket. On a server that allows two or three, the cap becomes two or three. |
| 2 | open-ended ranges | For a host that refuses the bounded shape. Skipped when the URL already proved it needs bounded ranges. |
| 3 | shared HTTP/2 client | For a host that refuses the HTTP/1.1 chunk client. |
| 4 | one connection | Last resort before the URL stays single. |

`forbiddenStep` is now a generation counter and `forbiddenShape` is the ladder
index. Every shape change bumps the generation, so a late 403 from a request
made with an old shape is ignored instead of skipping a shape that has not been
tried. The old single counter could be advanced by stale refusals.

The cap is read from `running` after the refused chunk has decremented itself,
so it is exactly the number of requests the server accepted. The previous fixed
3→2→1 steps could not learn a server that allows two; this one can.

### 2.3 A 403 fallback stays single for that URL

The stall branch now sets `state.parallelRefused = true` before publishing
`fallbackReason`. Every HTTP 403 fallback — the 4 s stall and the ladder
exhaustion — therefore leaves that URL on one request for the rest of the
session. A seek, a quality switch or the player's 403 retry reopens it single
instead of repeating the stall. A new video has a new URL and still starts
parallel.

The flag is per URL, not per host. A refusal on one file must not silently
serialise every later video on the same CDN; the per-URL design is unchanged
from 1.2.2.

### 2.4 Deliberately unchanged

- The adult-provider filter and the 1.2.3 UI work.
- Chunk sizes, the first-chunk size, the byte window, and the 1 MB bounded-range
  probe size.
- The 429/503 host-limit path.
- The single fallback's bounded-range wrapper and its 403 retry loop.
- The full movie-card quality labels.

## 3. Verification

- Compile: `:app:compileDebugJavaWithJavac` BUILD SUCCESSFUL (30 s) after the
  final ladder edit.
- Assemble: `:app:assembleDebug` BUILD SUCCESSFUL (7 m 5 s).
- APK: `app-debug.apk`, versionCode **16**, versionName **1.2.4**,
  **23,679,284 bytes**, SHA-256
  `2B35A0D6219343B30CBB844218135E5B2B7CB51661757D7B4482EF50C5F88566`.
- Signature: v1 **true**, v2 **true**, v3/v3.1/v4 false, certificate SHA-256
  `5595d8d09c8b7e8cd9b261fb583a844889ec2957d23ee6e98ebefdc1d3b22252`.
- Provider policy harness, run against the exact `ProviderPolicy.kt` from this
  tree (SHA-256
  `4B7059BEC11996ADE39F41BD5EDC1DC221313C15E20C2640B7B3A38911542053`):
  `PASS live=70 enabled=42 release=73 releaseKept=70 releaseBlocked=3`.
  The live manifest was re-fetched for this run; its SHA-256 is unchanged
  (`BED556BF62664EE596E0047B61C488919D8FD02DF2EF5C25FE32427A555A438F`),
  so all 70 current providers still survive the filter and all 42 enabled
  providers remain available.
- The APK DEX contains the `primed` field, the `parallelRefused` field and the
  new ladder strings, so the assembled APK carries this source.

## 4. Device checklist

Install `app-debug.apk` (version 1.2.4) and test the server that showed the
loop:

1. Play a film. The first 4 s stall should be gone; on a one-connection server
   the Stats overlay should settle on `parallel 1x` (the chunk engine with one
   socket) or `single - parallel refused`, not repeat
   `single - fell back from parallel`.
2. Seek, change quality and play another film on the same server. The same URL
   must stay single without a fresh 4 s stall; a new URL may try parallel once.
3. On a normal server, confirm the overlay still reports `parallel 4x` and the
   picture starts as before.
4. Open Providers. Pornhub, xHamster and MissAV must be absent; the list should
   show the 42 enabled providers, and several non-adult providers must still
   fetch posts.
5. If a specific server still fails, capture logcat lines tagged
   `VegaParallelStream` plus the Stats line. Those lines name the shape the
   server refused, which is the only missing piece for that host.

## 5. Release

- Code commit `3bdc326`, annotated tag `v1.2.4`.
- Release: https://github.com/aashish1332/Vega-tv/releases/tag/v1.2.4
- Asset `VegaTV-1.2.4.apk`, **23,679,284 bytes**, SHA-256
  `2B35A0D6219343B30CBB844218135E5B2B7CB51661757D7B4482EF50C5F88566`.
  GitHub's asset digest matches.
- Install over 1.2.3: same signing key, versionCode 16.
