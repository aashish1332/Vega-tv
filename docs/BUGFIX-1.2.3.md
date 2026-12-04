# Vega TV 1.2.3 — adult providers excluded, UI responsiveness pass

Status: [x] fixed & compile-verified · [ ] device test

Context: 1.2.2 fixed the 403 request-shape failures, the seek/quality reopens
and the full quality labels. Two reports remain from the same test session:

1. the app feels heavy — frame skips and a remote that needs a moment before
   focus moves;
2. adult providers (Pornhub, xHamster and similar) must not appear in the
   provider list at all.

No device is attached during this work (`adb devices` is empty and the LAN scan
finds no TV), so every claim below is backed by the code in this tree, the
resolved dependency artifacts, or the standalone policy harness. Anything that
needs the TV is in the device checklist and stays unverified until the user's
test.

## 1. Adult providers are excluded at every provider boundary

`tv.vega.tv.data.providers.ProviderPolicy` is a new internal object. It is
deliberately narrower than `FamilyFilter`:

- `FamilyFilter` removes adult *titles* from feeds and history. It runs on post
  metadata and must stay permissive about provider identity.
- `ProviderPolicy` inspects only a provider's identity fields: `value`,
  `display_name`, `path` and `icon`. A provider is a brand, not a synopsis.

Matching normalises the text first (`xHamster`, `x-hamster` and `X Hamster` all
become `x hamster`) and then applies three layers:

1. a curated brand list (`pornhub`, `xhamster`, `xvideos`, `missav`, `javhd`,
   `onlyfans`, …), matched as whole tokens;
2. unambiguous adult words (`porn`, `hentai`, `xxx`, `adult`, `sex`, …), also
   whole tokens — so `Sussex` is not blocked by `sex`;
3. multi-word forms whose individual tokens are safe (`porn hub`, `x hamster`,
   `18 plus`, …), matched as padded phrases.

`Adult Swim` is explicitly removed before the token pass: it is a mainstream
animation brand, and the generic `adult` token would otherwise hide it. A
stronger adult token in the same name still blocks it (`adult swim porn` is
blocked). Broad regional words that can belong to a legitimate catalog
(`desi`, `mallu`, `bold`) are intentionally absent: a false positive would hide
a working provider.

The policy is enforced at every boundary, not only in the UI:

| Boundary | Change |
| --- | --- |
| `ExtensionStore.installed()` / `available()` / `manifestCache()` | filter on read, so a value already persisted by an older build cannot surface |
| `ExtensionStore.setInstalled()` / `setAvailable()` / `setManifestCache()` | filter before writing, so it cannot be re-read later |
| `ExtensionStore.install()` | refuses a blocked entry outright |
| `ProviderApi.refreshManifest()` | filters both the cached list and the freshly decoded manifest before caching |
| `ProviderManager.checkForUpdates()` | works on the filtered installed list, so a blocked entry is never updated or activated |
| `ProviderManager.active()` / `setActive()` / `activate()` | filtered lookup; `setActive` refuses a blocked entry |
| `ProviderManager.installed()` / `searchTargets()` | filtered, so Home's sidebar, search fan-out and the repository never see one |
| `ProviderManager.install()` | refuses before downloading modules |

`ExtensionsScreen` reads `pm.store.installed()` / `available()` directly, which
is why the store-level read filter is required as well as the manager filter.
`VegaRepository` uses `pm.installed()`, so catalog work is covered too.

### Verification

A standalone Kotlin harness (`provider-policy-check`, outside the repository)
compiles the exact `ProviderPolicy.kt` from this tree against the real
73-entry default manifest:

```
PASS manifest=73 adults=3
```

Exactly `pornhub`, `xhamster` and `missav` are blocked; all 70 legitimate
providers are kept. The harness also covers:

- an adult brand hidden in an icon URL and in a provider `path`;
- the `adult` token and an `18+` age rating;
- `Adult Swim` kept while `Adult Swim Porn` is blocked;
- `Sussex` kept (token boundary, not substring);
- `filter()` preserving order and blocking the same entries.

The app file and the harness copy are byte-identical (SHA-256
`4B7059BEC11996ADE39F41BD5EDC1DC221313C15E20C2640B7B3A38911542053`), so the
harness result describes the code that ships.

## 2. UI responsiveness pass

### 2.1 Image pipeline

- The global Coil crossfade is removed. It animated a layer for every image
  that arrived; a rail of six posters therefore started six concurrent fades
  on a weak GPU and delayed the first frame. Memory-cache hits already paint
  instantly, and the disk cache still survives process death.
- Every `AsyncImage` call site now holds its `ImageRequest` in `remember`:
  `VegaCard`, `EpisodeCard`, `ResumeCard`, `HeroSection`, both `DetailScreen`
  backdrops, `HomeScreen.ProviderButton` and `ExtensionsScreen.ExtrRow`.
  `ImageRequest` is a value object with `equals`/`hashCode` (verified in the
  resolved Coil 2.7.0 artifact), so Coil's model comparison never restarts a
  load; the win is not rebuilding the request and its listener graph on every
  focus-driven recomposition.

### 2.2 Spinner

`VegaSpinner` used a 16 ms coroutine tick that wrote a `Float` state, which
recomposed the composable and re-recorded its `Canvas` about 60 times a second.
It now uses `rememberInfiniteTransition` and reads the angle inside
`graphicsLayer { rotationZ = angle }` — a draw-phase read. The spinner costs one
layer transform per frame and no recomposition.

### 2.3 Player

- `PlayerClock` holds position, duration and buffered values. The 5 Hz tick
  writes the holder; the scrubber and the stats panel read it locally. The
  player root never reads it, so the tick cannot recompose the surface and
  re-run the `AndroidView` update block (frame-rate and subtitle settings).
- `PlayerStats` holds the stats panel values for the same reason. Decoder
  format reads and the data-source diagnostics are polled only while the panel
  is open; dropped-frame callbacks write the holder, never the player root.
- The slow-buffer hint is a `derivedStateOf` boolean keyed on the selected
  link, so it flips twice per stall instead of recomposing the root once a
  second. The key matters: `bufferingFor` itself is re-remembered per link, and
  an unkeyed derived state would keep observing the old state object after a
  server switch.
- `PlayerClock` and `PlayerStats` are annotated `@Stable`: every public
  property is snapshot-backed, and without the annotation the whole chrome is
  inferred unstable and recomposed for every parent pass.

### 2.4 Home feed

- The mixed feed is rebuilt off the main thread (`Dispatchers.Default`) instead
  of on the frame the viewer pressed. Partial provider pages arrive faster than
  a full rebuild, so publishes are conflated: each new snapshot cancels the
  previous build and only the newest `publishSeq` may land.
- `buildMixedResult(targets, feeds, isCancelled)` is pure, so it is safe off
  main and can stop early when superseded.
- A row that loses nothing to cross-provider dedupe keeps the provider's own
  `posts` list instance. Compose then sees the same value and skips that rail
  instead of re-invoking every card on each partial publish.
- Publishing is guarded by `cacheEpoch` and a blank-filter check, so a build
  that started before a filter change or a teardown cannot overwrite the newer
  view. `publishJob` is cancelled by `fetch`, `setProviderFilter`,
  `cancelLoad` and `pauseFeedWork`.
- A publish build is not treated as resumable feed work: only a real fetch,
  refresh or provider switch sets `pendingFeedLoad` when Home is paused.
- The left rail is now `HomeSidebar`, outside the feed's recomposition scope.
  Catalog publishes no longer revisit the rail's buttons and provider icons.
- `visibleFeedMissing()` answers "is there any cached page for this scope?"
  without building the mixed result.

### 2.5 Deliberately unchanged

- Navigation fades stay at 140 ms in / 90 ms out. They are one layer each and
  remove the hard cut between feed, detail and player; there is no evidence
  they are the bottleneck.
- The 1.05 focus scale and the tv-material focus border stay. They are one
  layer per focused card, and shrinking them would change the TV feel without
  a measurement.
- No layout redesign, no new dependency, no change to the playback data source,
  the 403 ladder, the parallel engine or the quality labels from 1.2.2.

## 3. Verification

- Compile: `:app:compileDebugKotlin` BUILD SUCCESSFUL (1m 42s) after the final
  player edits; an earlier run (1m 27s) covered the first wave.
- Assemble: `:app:assembleDebug` BUILD SUCCESSFUL; the final APK was rebuilt
  after the last comment-only edit.
- APK: `app-debug.apk`, versionCode **15**, versionName **1.2.3**,
  **23,942,321 bytes**, SHA-256
  `39C9E940949089103C466E589A37A426FE177632646E1C7F7E5A3B217E40398B`.
- Signature: v1 **true**, v2 **true**, v3/v3.1/v4 false, certificate SHA-256
  `5595d8d09c8b7e8cd9b261fb583a844889ec2957d23ee6e98ebefdc1d3b22252` — the
  same debug key used since 1.1.4, so 1.2.3 installs over 1.2.2.
- DEX: `tv.vega.tv.data.providers.ProviderPolicy` is present with the
  `pornhub`, `xhamster`, `missav` and `adult swim` constants; `PlayerClock`,
  `PlayerStats`, `PlayerChrome`/`PlayerBottomControls` and `HomeSidebar` are
  present with the new signatures.
- Not verified without the device: D-pad latency, scroll smoothness, the
  player chrome under a real decode, and the Providers screen with the live
  default source. The user's test is the deciding evidence.

## 4. Device test checklist

1. Install 1.2.3 over 1.2.2 (same signing key, versionCode 15).
2. Open **Providers**. With the default source, Pornhub, xHamster and MissAV
   must be absent from both the installed list and the available list. No
   adult name may appear anywhere on the screen.
3. Home with several providers: move focus up/down the sidebar and left/right
   along the rails quickly. Focus should follow the remote without a visible
   pause; rows should not flicker or rebuild as provider pages stream in.
4. Press Refresh. The rows should update in place; the sidebar should not
   visibly rebuild.
5. Open a film from a mixed row, then another from a different provider. Both
   detail pages must resolve against their own provider.
6. Player: the scrubber must move smoothly, and the chrome must appear/hide
   without stuttering. Open **Stats** (INFO): values update, and the Source
   line still reports the parallel/single decision from 1.2.2.
7. Stall a stream past 6 seconds: the slow-server hint must appear once and
   clear when playback resumes. Switch server while it is up and confirm the
   hint does not stay stuck on the new stream.
8. Regression checks from 1.2.2: seek forward/back, change quality twice, play
   the next film, and play an HLS title. No 403 card, no restart at 0:00.
9. Report whether the remote feels faster than 1.2.2 and which screen still
   stutters, if any.

## 5. Release

- Code commit `c938241`, annotated tag `v1.2.3`.
- Release: https://github.com/aashish1332/Vega-tv/releases/tag/v1.2.3
- Asset `VegaTV-1.2.3.apk`, 23,942,321 bytes, SHA-256
  `39C9E940949089103C466E589A37A426FE177632646E1C7F7E5A3B217E40398B`.
  GitHub reports the same `sha256:39c9e940...e40398b` digest for the uploaded
  asset.
- Device test (items 1–9) remains open; the release notes ask for it.
