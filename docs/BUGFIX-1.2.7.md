# Vega TV 1.2.7 — provider-separated Search and a progress-based parallel probe

Status: [x] fixed & compile-verified · [ ] device test

Context: 1.2.6 was tested on the device. Some videos settled on
`single - parallel slower than one request`; 4khdhub's Interstellar (66.68 GB)
stayed on `parallel proving`. The same report asked for Search results to be
separated by provider so the viewer knows which provider carries a title.

No device or logcat is available during this work, so runtime behaviour is
unconfirmed. Everything below is from the code, from the live provider
endpoints, or from HTTP measurements against the real stream URL.

## 1. Search: one rail per provider

`SearchOutcome` now carries `providerNames` (`"author:value"` -> the provider's
own display name), filled by `VegaRepository.search` from the same targets it
fans out to. Search posts already carried that ref in `VegaPost.origin`.

`SearchScreen` groups the posts by `origin` and renders one `VegaRow` per
provider in a `LazyColumn`, headed by the provider's display name and the count
(`4khdHub (3)`). The header is the provider's own `display_name`; if a name is
missing the ref's value is used, never a blank row. The global title dedupe is
unchanged: a title still appears once, under the first provider that returned
it, so the rail is the attribution.

## 2. The probe deadline was a fixed 5 s

The probe needs a 2 MB contiguous lead before the handoff (the first chunk is
1 MB, so a second request must have delivered a full megabyte). On a host that
delivers about 0.2 MB/s per connection, two connections need roughly 10 s to
build that lead while the single keeps playing. 1.2.6 aborted at 5 s and marked
the URL `parallelRefused`, so the film stayed on one connection exactly where
parallel was needed.

1.2.7 replaces the fixed deadline with a progress rule:

| Rule | Value |
| --- | --- |
| A probe that adds no new buffered bytes for | 4 s ends |
| While the player is starving, no progress for | 2 s ends |
| Hard cap on one probe | 20 s |

Progress is `contiguousAhead()` growing by at least 64 KB. A slow-but-working
engine stays alive and can hand off; a stuck one still ends quickly. The
starvation signal now tightens the deadline instead of aborting a probe that is
actively progressing.

## 3. 4khdhub Interstellar (66.68 GB): what the stream actually does

The chain was followed by hand from the live site:

- `4khdhub.one` search -> `/interstellar-movie-458/`
- the first HubCloud button (the 66.68 GB FraMeSToR-LUMiX IMAX remux)
- `hubcloud.mov/drive/8yy88y6om99d928` -> `gamerxyt.com/hubcloud.php?...`
- final file URL on a Cloudflare worker (the provider's "CF Worker" server)

Measured on 2026-12-07 with plain HTTP range requests:

- **The file is real: `Content-Range: bytes 0-1023/71592243089`** (66.68 GiB).
- **Bounded ranges work at every offset tested** (0, 10 MB, 1 GB, 30 GB) and
  for sizes from 1 KB to 8 MB: all HTTP 206.
- **An open-ended request (`bytes=0-`) is refused with HTTP 403**, and the body
  is Google Drive's `downloadQuotaExceeded`
  (`The download quota for this file has been exceeded`). This is exactly the
  case `RangeFallbackDataSource` exists for: the app's first open is
  open-ended, the bounded 1 MB probe succeeds, and the URL switches to bounded
  loading.
- **Throughput is the real problem.** One connection delivered ~0.15-0.2 MB/s.
  Aggregate: 2 requests 0.415 MB/s, 4 requests 0.789 MB/s, 8 requests
  0.951 MB/s. All eight concurrent requests were accepted, so this host does
  not refuse connections up to 8.
- The remux averages about 56 Mbps (71.6 GB over a 169-minute film), which is
  about 7 MB/s. The measured aggregate is under 1 MB/s from this test machine,
  so this file would buffer here even with parallel delivery. The viewer's
  path to the CDN may be much faster; the host, not the app, is the limit.
- The GDrive quota refusal can also hit individual bounded requests
  intermittently (one 4 MB request was refused with the same body and later
  served). A title whose Drive quota is exhausted can fail regardless of
  parallel settings; choosing another server in the stream list is the
  actionable fix.

## 4. Deliberately unchanged

- The 1.2.3 adult-provider filter and every provider file.
- The chunk sizes, the byte window, the 429/503 host-limit cut, and the 403
  request-shape ladder after a handoff.
- The single-first open and the `skipToIfCovered` handoff.

## 5. Verification

- `:app:compileDebugKotlin :app:compileDebugJavaWithJavac` BUILD SUCCESSFUL.
- `:app:assembleDebug` BUILD SUCCESSFUL.
- APK: versionCode **19**, versionName **1.2.7**, **23,686,053 bytes**,
  SHA-256
  `21B0D1C7479A694E8F8CD6C065724BA135D3FC6EEC9CDAED468C339566A9CB0A`.
- Signature v1 **true**, v2 **true**, v3/v4 false; same debug certificate.
- DEX carries `probeProgressAhead`, `Parallel probe made no progress` and
  `providerNames`.
- Provider policy harness against the exact `ProviderPolicy.kt`
  (SHA-256
  `4B7059BEC11996ADE39F41BD5EDC1DC221313C15E20C2640B7B3A38911542053`):
  `PASS live=70 enabled=42 release=73 releaseKept=70 releaseBlocked=3`.

## 6. Device checklist

1. Open Search, search a title carried by several providers. Each provider
   must have its own rail with its name and count; no mixed anonymous row.
2. Play the server that showed `single - parallel slower than one request`.
   Stats should reach `parallel Nx` on a slow host instead of giving up at 5 s,
   or settle on `single - parallel refused` if the engine truly cannot get
   ahead.
3. Play 4khdhub Interstellar (66.68 GB) on a fast connection. Expect
   `parallel Nx` and continuous playback; if it buffers, the Stats source line
   plus `VegaParallelStream` logcat will show whether it is the host's
   throughput or the app.
4. Confirm the 42 enabled providers are still listed and adult providers are
   absent.

## 7. Release

- Code commit `12a027b`, annotated tag `v1.2.7`.
- Release: https://github.com/aashish1332/Vega-tv/releases/tag/v1.2.7
- Asset `VegaTV-1.2.7.apk`, **23,686,053 bytes**, SHA-256
  `21B0D1C7479A694E8F8CD6C065724BA135D3FC6EEC9CDAED468C339566A9CB0A`.
- Install over 1.2.6: same signing key, versionCode 19.
