# Vega TV 1.2.1 — 403 on seek/quality/later videos, parallel for every video, full quality labels

Status: [ ] pending · [~] in progress · [x] fixed & compile-verified · [B] verified on device

Context: 1.2.0 is released, but the viewer reports that seeking, changing
quality and starting another video all end in a 403. Two further requests came
with it: the parallel source must be used for every video regardless of size or
the server's single-connection speed, and the player's Quality list must show
the whole card label ("spiderman 2160p HDR iMAX 82GB"), not the bare "1080".

No device is attached during this work (`adb devices` is empty and the LAN scan
finds no TV), so every change is compile-verified locally and the runtime
behaviour is marked [B] only after the user's device test. "DO NOT MAKE
ASSUMPTIONS": every claim below is backed by the code in this tree, the Media3
1.4.1 artifacts or the official client reference, and the one claim that cannot
be checked without the device is named as such.

## Flow

1. [x] Trace the 403: follow the first open of a fresh URL through
   `MatroskaCueDataSource` → `ParallelRangeDataSource` → the single request.
2. [x] Read the official client's 403 rule
   (`RangeFallbackHttpDataSource` in the `react-native-video` patch) and prove
   what it changes and what it refuses to change.
3. [x] Port that rule into `RangeFallbackDataSource` and wrap every media
   request with it, under the parallel source.
4. [x] Keep a learned URL on exactly one bounded stream: the chunk engine must
   not re-chunk what the fallback already serves in 1 MB ranges.
5. [x] Keep a chunk-level 403 scoped to its URL, recover at the exact byte and
   leave every other video alone.
6. [x] Make parallel unconditional: remove the measured-rate policy, the
   bitrate/starvation signals and the 16 MB floor.
7. [x] Replace the size floor with a gate that is exact: Media3's two
   progressive `DataSpec` flags. Prove it against 1.4.1 bytecode.
8. [x] Compile-verify the Java/Kotlin changes.
9. [x] Make the detail card and the player Quality list share one label
   function so they cannot disagree; collapse the rendition deck.
10. [x] Compile-verify the label changes.
11. [x] Build `:app:assembleDebug`; verify version, signature, size, hash and
    that the new classes are in the DEX.
12. [ ] Device test: seek, quality switch, another video, repeated videos,
    parallel playback on a large file, full quality labels.

## 1. The 403 — what was happening

Media3's progressive pipeline opens a film as a whole-file `DataSpec`
(`length == LENGTH_UNSET`). While the position is 0 the HTTP source sends no
`Range` header at all; after a seek it sends `Range: bytes=N-`. Both are
open-ended GETs.

Some hosts in front of these providers refuse that shape with 403 and allow
only a bounded range (`Range: bytes=N-M`). That produces exactly the reported
pattern:

- A fresh title plays until something reopens it.
- A seek reopens at byte N → open-ended GET → 403.
- A quality switch opens a different URL → open-ended GET → 403.
- Every later video is a new URL whose first open is again open-ended → 403.

1.2.0 could not recover. Its bounded chunks were only reached *after* an
open-ended open had already succeeded (to learn the size and prove ranges) and
the measured-rate policy had approved a switch. The very request the server
rejects was the gate to the requests it accepts, so the policy was circular for
this host: the first 403 aborted the open before any chunk could run, and no
seek, quality or later title could ever get past it.

This is not a guess about what the official client does: the reference patch
ships a dedicated `RangeFallbackHttpDataSource` for this host behaviour, and
the official `ParallelDataSource.suitable()` refuses to chunk a URL that the
fallback has learned.

## 2. The 403 — fix

`RangeFallbackDataSource` now wraps the header-aware media factory:

```
MatroskaCueDataSource
  └─ ParallelRangeDataSource          (chunks, or one stream)
       ├─ single: RangeFallbackDataSource → OkHttp (shared client)
       └─ chunks: OkHttp (HTTP/1.1 client)
```

On a 403 of a media GET it follows the official rule:

1. A 403 alone does **not** establish range support.
2. Retry one 1 MB range at the exact failed byte with the same headers,
   cookies and user agent.
3. Accept the probe only on a valid `Content-Range`: it must start at the
   requested byte, end at or after it and name a total beyond it. A shorter
   range than requested is accepted and the next request continues from where
   it stopped.
4. On success, remember the URL and its total size, and stream the rest of the
   file in 1 MB bounded ranges for the rest of the session.
5. On failure, close the probe and rethrow the **original** 403, so the player
   shows its honest "choose another server" card instead of a fabricated error.

Scope is deliberately per URL, capped at 128 learned URLs (the map is cleared
rather than grown). Nothing marks a host, a provider or the session: one
refused URL cannot poison another video. Requests that are not a candidate are
left untouched:

- a non-GET (DRM licence POSTs);
- a gzip-flagged request (playlists, key responses and other text resources —
  Range and transparent gzip decompression do not compose);
- a bounded request of 1 MB or less (it is already a range).

The learned URL is then kept on one stream:

- `suitable()` refuses it, so the chunk engine never sees it;
- both the remembered-open path and the post-open decision check
  `requiresBoundedRanges` again;
- `switchToParallel()` refuses it.

A seek on a learned URL therefore opens a bounded range at the new byte
directly — no failed open-ended request is sent at all. A seek on a not-yet-
learned URL pays one 403 and one successful 1 MB probe, then continues.

Chunk-level failures are scoped the same way. A 403 from the chunk engine sets
`parallelRefused` for that URL only, stops the engine and reopens the single
stream at the exact byte the chunks stopped. That single stream is the
`RangeFallbackDataSource`, so if the reopen is also refused open-ended, the
same learned bounded path takes over. Other videos have other URLs and still
start parallel.

## 3. Parallel for every video

1.2.0 decided each open from a measured single-connection rate. A fast host
stayed serial; a file with less than 16 MB left stayed serial; a switch that did
not beat the single request by 15 % was remembered as unhelpful. The viewer's
requirement removes that policy: the parallel source is used for every video,
irrespective of size or the server's single-connection speed.

1.2.1 deletes, rather than disables:

- the 1.5 s / 1 MB rate windows and the 1.5 MB/s absolute floor;
- the bitrate + 25 % headroom comparison;
- the starvation switch and its `BufferSignals` argument;
- the 2 s / 16 MB / 115 % gain verification;
- `parallelVerified` / `parallelUnhelpful` and the 16 MB `MIN_PARALLEL_BYTES`
  floor.

Every eligible progressive open now goes parallel. The first open still makes
one normal request — it is the only way to learn the file's size and whether
the server honours ranges, and it remains the fallback stream. The moment that
response proves ranges (a 206, or `Accept-Ranges: bytes` validated by the first
chunk; a 1-byte probe at byte 0 settles a server that sends neither), the
source switches at the exact byte the player has reached. Nothing is downloaded
twice.

A later seek on the same URL skips the request entirely: the remembered size
gives the end position, and the engine starts at the seek byte. Every chunk is
still validated as a 206 at the requested offset, so a wrong memory only costs
one failed chunk before the single fallback.

Chunk pipeline unchanged: first chunk 1 MB, growing to 8 MB, at most four
HTTP/1.1 sockets, ordered delivery, two sockets until 512 KB have been read,
429/503 lowering the host's connection limit, existing crash-safety rules.

## 4. What counts as a video — the flags gate

Removing the 16 MB floor requires an exact way to keep HLS/DASH requests and
the Matroska cue probes out of the chunk engine. Request size cannot do that:
a full HLS segment is opened as an ordinary media GET, just like a film.

Media3 marks its progressive requests with two `DataSpec` flags and nothing
else does:

```
FLAG_DONT_CACHE_IF_LENGTH_UNKNOWN = 1 << 1 = 2
FLAG_ALLOW_CACHE_FRAGMENTATION     = 1 << 2 = 4
```

Evidence from the actual 1.4.1 artifacts used by this build:

- `ProgressiveMediaPeriod$ExtractingLoadable` calls
  `DataSpec.Builder.setFlags(6)` — `javap -c` on
  `media3-exoplayer-1.4.1.aar!classes.jar`; 6 is exactly 2 | 4.
- `HlsMediaChunk` sets 0 or 8; `HlsChunkSource` sets 1 on the encryption-key
  request. No HLS class sets 2 or 4.
- `DefaultDashChunkSource` and `RepresentationSegmentIterator` set 0 or 8.
  No DASH class sets 2 or 4.

`suitable()` therefore requires **both** flags. It also requires a whole-file
open (`length == LENGTH_UNSET`), an `http`/`https` scheme, a URL not learned as
bounded, and a URL the server has not already refused or declared range-less.
HLS playlists, keys and segments, DASH segments and the bounded Matroska probes
stay single-request. A side-loaded subtitle is loaded by
`SingleSampleMediaSource`, which sets only `FLAG_ALLOW_GZIP` (1), so it stays
single-request too.

## 5. Full quality labels

The label was assembled in two different places. The detail page could show a
release heading while the player rebuilt a label from the stream's bare
`quality` field, which is why "spiderman 2160p HDR iMAX 82GB" became "1080".

`movieCardLabel(season, cardTitle)` is now the single source of that string:

- the release heading wins when it names a rendition (a resolution or a file
  size) and the card is blank, does not name a rendition, or is contained in
  the heading;
- otherwise the card title is used;
- the bare `quality` field is the last resort.

`DetailViewModel` builds every movie card with it, and `qualityLinksOf()` builds
every player Quality entry with the same call and the same inputs. The label
the viewer picks on the detail page is therefore the label the player shows,
by construction, not by two implementations agreeing.

The rendition deck is also collapsed when the caller has already established
that the cards are renditions (`qualityAlternates.size > 1`), even if the
provider's shape defeats `isMovieInfo`. `isMovieInfo` now recognises a movie by
the absence of an episode list and of episode-named cards, and by at least two
playable links, instead of requiring exactly one link per entry — a provider
that lists two servers per quality is still a movie. A deck with episode titles
("S01E02", "Episode 3", "Ep 4") is still a show, never a movie.

## 6. What stays the same

Not touched in this build:

- `VegaLoadControl` and the official 8 s / 10 min / 1.5 s / 3 s policy, the
  5 s forward-full rule and the 2 s heap-reserve rule;
- the 4-connection cap and the HTTP/1.1 chunk client;
- the crash-safety rules from 1.2.0 (`ManagedSource` close-once, sources added
  under the engine lock, `RuntimeException` converted to a failed chunk);
- the per-stream header snapshot, cookies and user agent on every request;
- the Matroska cue wrapper above the parallel source;
- the single-request fallback and the honest error card when it also fails.

## 7. Verification

- Compile: `:app:compileDebugKotlin :app:compileDebugJavaWithJavac` BUILD
  SUCCESSFUL in 1m 39s, and `:app:assembleDebug` BUILD SUCCESSFUL in 1m 11s,
  both with the reduced heap/no-daemon settings this host needs.
- APK: `app-debug.apk`, versionCode **13**, versionName **1.2.1**,
  **23,890,607 bytes**, SHA-256
  `007835CDED703D3596658E56D0A327380AF703EEE77A7F4BB70E222A81DD0E8C`.
- Signature: v1 **true**, v2 **true**, v3/v3.1/v4 false, certificate SHA-256
  `5595d8d0…b22252` — the same debug key used since 1.1.4.
- DEX: 17 `classes*.dex`. `classes13.dex` contains
  `RangeFallbackDataSource`, `RangeFallbackDataSource$Factory`,
  `ParallelRangeDataSource`, `ParallelRangeDataSource$Factory`, the `Engine`,
  `Chunk`, `ManagedSource`, `UrlState` and the synthetic lambdas.
- Static traces:
  - seek on a range-less/403 host → open-ended 403 → 1 MB probe at N → 206
    accepted → URL learned → bounded stream, no chunk engine;
  - seek on a normal host → remembered size → chunks at N, no discovery
    request;
  - quality switch / next video → new URL → own decision, own state;
  - chunk 403 → `parallelRefused` for that URL only → single bounded stream at
    the stop byte;
  - HLS playlist/segment → flags gate false → single request;
  - movie card → `movieCardLabel` → same string in `qualityLinksOf` and the
    player Quality list.
- Not verified without the device: the host's actual 403 response, the probe's
  206, and therefore whether the reported seek/quality/later-video failures are
  gone. The user's test is the deciding evidence.

## 8. Device test checklist

1. Open a film, seek forward and back several times: no 403 card, playback
   resumes at the target.
2. Change Quality twice, including down to a lower rendition and back up.
3. Play another film, then return to the first: both start without a 403.
4. Repeat a title that previously failed: it must still start (the URL is
   learned for the session).
5. Play a large remux: the log line `VegaParallelStream` should read
   `Parallel 4x range` (or the host's lowered limit), not a single connection.
6. Open the Quality menu: every entry shows the full card label, and the
   current entry matches what was chosen on the detail page.
7. Play an HLS title: it must still start; HLS must stay single-request.

## 9. Release

- Code commit `52c84f4`, record commit `2cb34ce`, annotated tag `v1.2.1`.
- Release: https://github.com/aashish1332/Vega-tv/releases/tag/v1.2.1
- Asset `VegaTV-1.2.1.apk`, 23,890,607 bytes, SHA-256
  `007835CDED703D3596658E56D0A327380AF703EEE77A7F4BB70E222A81DD0E8C`.
  GitHub reports the same `sha256:` digest for the uploaded asset.
- Device test (item 12) remains open; the release notes ask for it.
