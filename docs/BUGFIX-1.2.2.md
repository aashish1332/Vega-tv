# Vega TV 1.2.2 — 403 request-shape recovery, no stall on fallback, full quality labels

Status: [ ] pending · [~] in progress · [x] fixed & compile-verified · [B] verified on device

Context: 1.2.1 reduced the 403s but did not remove them. The device test also
reported that parallel playback was not working, that the Stats overlay showed
`single - fell back from parallel`, and that playback still buffered. The
Quality list was changed to use the whole card label in 1.2.1, but that change
has not yet been confirmed on the device.

No device is attached during this work (`adb devices` is empty and the LAN scan
finds no TV), so every change is compile-verified locally and runtime behaviour
is marked [B] only after the user's device test. "DO NOT MAKE ASSUMPTIONS":
every claim below is backed by the code in this tree, the Media3 1.4.1
artifacts, or the official client reference. The one thing that cannot be
checked without the device is which 403 shape the provider actually refuses;
1.2.2 names that shape in the Stats overlay and logcat so the next test is
evidence, not a guess.

## 1. Why the overlay said `single - fell back from parallel`

`fallBackToSingle()` writes that line after the chunk engine gives up. In 1.2.1
a single 403 from any chunk set `parallelRefused` for the URL immediately,
stopped the engine, and reopened one normal request at the exact byte the
chunks had reached. The line did not include the cause, so every failure —
403, a range-ignoring server, a changed file size, a dead chunk socket — looked
the same.

The buffering that followed is the same event seen from the player. The chunk
pipeline is what gives the film several sockets of aggregate throughput. Once
it is dropped, the rest of the open is one HTTP request. If the server shapes
that one connection below the film's bitrate (an 80–100 Mbps remux is the
normal case), the player cannot fill its forward buffer and rebuffers. The
fallback keeps playback alive, but it cannot make one connection faster than
the server allows.

A 403 is also not proof that the server refuses parallel playback. The single
request is closed and up to four HTTP/1.1 chunk sockets open immediately; a
server can answer 403 because:

- it still counts the single request that was just closed, so four more
  sockets exceed its per-client cap;
- it caps concurrent connections below four;
- it rejects a large bounded range, or an open-ended `bytes=N-` range;
- it rejects the HTTP/1.1 chunk client while accepting the HTTP/2 client the
  single request used.

1.2.2 treats the 403 as a question about request shape, not as a verdict on the
URL.

## 2. The 403 request-shape ladder

`ParallelRangeDataSource.advanceForbiddenShape()` changes one dimension per
burst, in this order:

1. **3 connections** — only when more than three requests are actually
   running, so the cap reduces the current count;
2. **2 connections** — only when more than two requests are actually running;
3. **1 MB bounded ranges** — the shape the official client's
   `RangeFallbackHttpDataSource` proves before it streams a refused URL;
4. **open-ended `bytes=N-` ranges** — skipped when this URL already proved it
   needs bounded ranges;
5. **the shared HTTP/2 client** — the same client and headers the working
   single request uses; a learned 1 MB size is kept;
6. **1 connection** — only when at least one other request is running.

The "actually running" condition matters at startup. The engine starts with
two chunks, so capping four sockets to three or two would change nothing; the
cap steps are skipped and the ladder reaches the range and HTTP/2 shapes before
the player's stall deadline. A cap that cannot reduce the current request count
is left for a later refusal, when more chunks are in flight.

A 403 within `FORBIDDEN_BURST_MS` (1 s) is one burst: several sockets can be
refused at the same instant, and one burst must advance only one shape. The
refused chunk is retried just past that window, so a sequential retry is a new
burst and actually advances the ladder instead of repeating the same shape.
Each chunk records the ladder step its request was made with. A refusal from an
older step — an in-flight request that outlived the shape it was sent with —
cannot advance or exhaust the ladder; it retries with the shape that is current
now. Without that check, four late 403s from the old shape could walk the ladder
from four sockets to "refused" without the new shape ever being tried.

Only when every shape is refused does `parallelRefused` become true and the URL
stay on one stream for the rest of the session. One same-shape retry is allowed
first, because the last 403 is often the previous stream's sockets still being
counted. A later successful shape does not leave the flag set, and the state is
per URL — a new video has a new URL and starts parallel again.

The ladder is bounded by the player, not only by its own retries. If the
reader has no bytes for `FORBIDDEN_STALL_MS` (4 s) while a 403 ladder is still
active, the engine falls back to one request. This keeps a server that refuses
every shape from turning a startup or a seek into a 15–20 s stall; the learned
`forbiddenStep` survives, so the next open resumes at the next shape. The stall
fallback does **not** set `parallelRefused`, so the next open still tries
parallel.

## 3. A 403 on seek, quality switch or the next video

The initial open is still one normal request: it is the only way to learn the
file's size and whether ranges work, and it remains the fallback stream. A 403
here is often the previous stream's sockets still being counted. 1.2.2 retries
that open up to `MAX_OPEN_ATTEMPTS` (3) on 403, 429 or 503 with a 1 s / 2 s
backoff before surfacing a playback error. The same retry exists on the
`reopenSingle()` path after a chunk fallback, with a shorter 403 limit
(`MAX_FORBIDDEN_REOPEN_ATTEMPTS = 3`).

A persistent 403 still reaches the player's error card. That is deliberate: a
persistent refusal usually means the signed URL has expired, and only the
player's retry path re-resolves a fresh link. Retrying forever would hide the
one action that can recover it.

## 4. Draining before the fallback

The chunks already downloaded are valid data the player has not consumed.
`Engine.read()` now drains them before reopening one stream:

- a head chunk that is still receiving bytes gets a bounded grace period;
- a head chunk that is not running (waiting for a retry, or already dead)
  stops the drain at once;
- a drain with no byte progress for `DRAIN_STALL_MS` (1 s), or longer than
  `DRAIN_TIMEOUT_MS` (4 s) in total, falls back;
- the fallback reopens at the exact byte the reader reached, so no bytes are
  repeated and none are skipped.

This keeps the player's buffer intact across a failed parallel phase and gives
the closed chunk sockets a moment to leave the server's count before the single
request opens.

## 5. Bounded URLs now use the chunk engine too

1.2.1 kept a URL learned by `RangeFallbackDataSource` on one bounded stream and
`suitable()` refused it. 1.2.2 removes that exclusion: a bounded URL enters the
chunk engine in 1 MB pieces (`state.chunkRequestBytes = CHUNK_SIZE`), which is
the same request shape that proved the URL works. The engine still validates
every chunk as a 206 at the requested offset, so a server that only tolerates
bounded ranges is served correctly without giving up ordered parallel
delivery.

## 6. What counts as a video

Unchanged from 1.2.1: the chunk engine requires both progressive `DataSpec`
flags (`FLAG_DONT_CACHE_IF_LENGTH_UNKNOWN | FLAG_ALLOW_CACHE_FRAGMENTATION`,
value 6). Media3 1.4.1's `ProgressiveMediaPeriod$ExtractingLoadable` sets
exactly 6; HLS sets 0, 1 or 8 and DASH sets 0 or 8. HLS/DASH playlists, keys
and segments, and the Matroska cue probes, therefore stay on one request.
Side-loaded subtitles carry only `FLAG_ALLOW_GZIP` and also stay single.

## 7. Full quality labels

Unchanged from 1.2.1: `movieCardLabel(season, cardTitle)` is the single source
of the label used by the detail page and by `qualityLinksOf()` for the player
Quality list. The player renders the whole string (two lines, ellipsis only
after the full card text), and the current-quality chip uses the same label
when the playing link is one of the movie's quality cards. The bare stream
`quality` field is the last resort, not the first choice.

## 8. What stays the same

- `VegaLoadControl`: 8 s minimum, very long maximum, 1.5 s start, 3 s after a
  rebuffer, 5 s forward-full byte gate, 2 s heap-reserve gate.
- The four-connection ceiling (lowered per URL only by the 403 ladder), the
  HTTP/1.1 chunk client, 1 → 8 MB chunks, ordered delivery, and the 429/503
  host-limit cuts.
- The per-stream header snapshot, cookies and user agent on every request.
- The Matroska cue wrapper above the parallel source.
- The crash-safety rules: `ManagedSource` close-once, sources added under the
  engine lock, `RuntimeException` converted to a failed chunk, no unchecked
  exception on a worker thread.
- The honest error card when the single fallback also fails.

## 9. Verification

- Compile: `:app:compileDebugKotlin :app:compileDebugJavaWithJavac` BUILD
  SUCCESSFUL in 1m 19s with the reduced-heap/no-daemon settings this host
  needs, before the final diagnostics-suffix edit.
- Assemble: `:app:assembleDebug` BUILD SUCCESSFUL in 1m 38s; this run compiled
  Kotlin and Java again after that edit and produced the verified APK.
- APK: `app-debug.apk`, versionCode **14**, versionName **1.2.2**,
  **23,712,496 bytes**, SHA-256
  `0A4A919D4BB4F850172C2B6EE79847892C57CB1670BC3488249080F51A69EFAB`.
- Signature: v1 **true**, v2 **true**, v3/v3.1/v4 false, certificate SHA-256
  `5595d8d09c8b7e8cd9b261fb583a844889ec2957d23ee6e98ebefdc1d3b22252` — the
  same debug key used since 1.1.4.
- DEX: `classes13.dex` contains `advanceForbiddenShape`,
  `Server answered 403 at byte`, `HTTP/2 chunks`, `retrying the last shape
  once`, `too many request shapes`, `requestStep`, `drainChunk`,
  `fell back from parallel`, `resetDiagnostics` and
  `RangeFallbackDataSource`; `classes10.dex` contains `resetDiagnostics` as
  well.
- Not verified without the device: which shape the provider refuses, whether
  the 1 MB or HTTP/2 shape clears it, and whether the full quality label is
  rendered on the TV. The user's test is the deciding evidence.

## 10. Device test checklist

1. Open a film that previously showed `single - fell back from parallel`.
   Read the Stats source line and report it exactly. The expected forms are
   `parallel 4x`, `parallel 3x`, `parallel 2x`, `parallel 1x`, optionally
   followed by ` 1MB ranges`, ` open-ended` or ` HTTP/2`.
2. If it falls back, report the parenthesis, e.g.
   `single - fell back from parallel (HTTP 403)` or
   `(server ignored the byte range)`. After a later open the line can also be
   `single - parallel refused` (every shape was refused) or
   `single - URL connection limit` (only one socket was accepted). That reason
   is the evidence the next build needs.
3. Seek forward and back several times: no 403 card, playback resumes at the
   target.
4. Change Quality twice, including down and back up.
5. Play another film, then return to the first: both start without a 403.
6. Play a large remux: the first seconds should not buffer once the buffer
   stabilises, and the Stats line should show a parallel mode if the server
   accepts one.
7. Open the Quality menu: every entry shows the whole card label
   ("spiderman 2160p HDR iMAX 82GB"), not only "1080"; the current entry
   matches the detail page.
8. Play an HLS title: it must still start; HLS must stay single-request.
9. If a 403 card appears, use Retry: the retry re-resolves a fresh URL and must
   not be poisoned by the previous failure.

## 11. Release

- Code commit `19253de`, annotated tag `v1.2.2`.
- Release: https://github.com/aashish1332/Vega-tv/releases/tag/v1.2.2
- Asset `VegaTV-1.2.2.apk`, 23,712,496 bytes, SHA-256
  `0A4A919D4BB4F850172C2B6EE79847892C57CB1670BC3488249080F51A69EFAB`.
  GitHub reports the same `sha256:0a4a919d...69efab` digest for the uploaded
  asset.
- Device test (items 1–9) remains open; the release notes ask for it.
