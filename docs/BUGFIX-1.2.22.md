# VegaTV 1.2.22 - Fix "Could not load this title" on every card

## Reported symptom

On 1.2.21 (tested with 4khdhub):

- the Home feed appeared normally;
- tapping any card showed **"Could not load this title. Try again."**;
- the Providers screen showed no error;
- Settings diagnostics were empty.

## What was verified first

- `git diff v1.2.20..v1.2.21` touches only `NetClients.kt`,
  `VideoDnsTuner.kt`, `WarpDecision.kt`, `PlayerScreen.kt`, the version file and
  release notes. No repository, Detail, feed or provider-module code changed in
  1.2.21.
- The exact string "Could not load this title. Try again." exists only as the
  fallback in `DetailViewModel.load()`'s failure handler. It is reached only
  when `repository.meta(link)` fails with an exception that did not match any
  known error pattern. A feed row can still be drawn from a provider's
  `posts.js` while `meta` fails before or inside the sandbox.
- Live 4khdhub check on 2026-12-27: upstream manifest is now `2.23`
  (`4865e75`). A local Node harness running the real `provider_runtime.html`
  against the real downloaded 4khdhub modules returned `meta` successfully for
  `https://4khdhub.lol/dark-series-8713/` (title `Dark`, type `series`, 10
  `linkList` entries; `/page/1` and the title page both return HTTP 200).
  So the provider is not globally broken at the time of this fix.
- The failure path matching all four reported facts is a missing or stale
  persisted `active_provider_ref`:
  - Home builds its feed rows from the **installed** provider list, so it
    still paints;
  - `repository.meta()` calls `active()` first and throws `"No provider"` when
    the stored ref does not match an installed, policy-allowed provider;
  - that throw happens before provider JS runs, so Providers shows no
    runtime error and no trace;
  - `readableProviderError` did not recognize `"No provider"`, so Detail showed
    the generic fallback;
  - Detail failures were never written to the crash/playback/WARP files shown in
    Settings, so Settings diagnostics were empty.
  - On single-provider and filtered Home rows `providerRef` was blank, so Detail
    could not self-heal from the tapped row; the failure repeated for every
    card.
- **Honesty limit:** no test device or emulator was available (`adb devices`
  empty), so the device's actual exception text and stored active-ref value
  could not be captured. The stale-ref path is code-proven and matches every
  reported symptom; it is not device-confirmed. The changes below also make
  sandbox/network failures visible and map their pre-invoke messages, so the
  next on-device failure (if any) is diagnosable.

## What changed

- **Deterministic active-provider recovery** (new pure
  `ActiveProviderResolver`, wired into `ProviderManager`):
  - keep the persisted `author:value` when it still names an installed,
    policy-allowed provider with a usable source;
  - otherwise repair it to the first usable installed provider (the same order
    the Providers screen lists), persist the repair so the Providers badge and
    requests agree, and restore a missing source registration from the URL
    stamped on the installed extension when possible;
  - accept an unambiguous bare provider value and canonicalise padding;
  - serialise reads/repairs and explicit activations with a mutex so a repair
    cannot overwrite a newer user choice.
- **Every catalog row carries its provider ref**, including single-provider and
  filtered views. Tapping any card now hands Detail the provider that listed
  it, so Detail can activate it even without relying on the persisted record.
- **Providers screen shows resolved state**: its ACTIVE badge is computed after
  the same recovery, so a stale stored ref is repaired on screen load.
- **Readable errors instead of the generic fallback**:
  - `"No provider"` now says to activate a provider on the Providers screen;
  - bare-hostname / `Native fetch failed: ...` network errors, DNS timeouts,
    `fetch failed`, `failed to connect`, EOF and connection failures are
    mapped;
  - pre-invoke failures (`Unknown source ...`, empty/oversized modules,
    missing modules, version out-of-sync) are named;
  - cancellation is distinguished from a real sandbox timeout.
- **Detail timeout handling**: a `TimeoutCancellationException` (or socket
  timeout in the cause chain) is treated as a provider timeout instead of user
  cancellation, so the screen reports it instead of staying on Loading forever.
- **Forensic Detail diagnostics**: a failed Detail load writes stage, exception
  chain, link, pending provider, stored/resolved provider before and after,
  installed providers, last JS error and trace tail to
  `diag_last_detail.txt`, shown in **Settings > About > Diagnostics** as
  "Last title load failure" and cleared by "Clear diagnostics". Stale detail
  diagnostics are superseded by the latest failure and timestamped.
- **Sandbox base-URL priming off the UI thread**: `ProviderJs.refreshBaseUrls()`
  previously ran blocking OkHttp on the caller's dispatcher (Main for Detail
  and Home). It now runs on `Dispatchers.IO` with a 4 s call timeout; failure is
  still non-fatal because providers fetch `urls.json` themselves through JS.
- **Cancellation trace** now includes the exception class/message so timeouts
  and cancellations are distinguishable in the Providers log.

## Verification

- `:app:compileDebugKotlin` - passed
- `:app:testDebugUnitTest` - 52 tests, 0 failures (17 new tests in
  `ActiveProviderResolverTest` and `ProviderErrorsTest`)
- `:app:lintDebug` - passed, 0 errors / 47 baseline warnings
- `:app:assembleDebug` - passed
- Live provider harness against upstream 4khdhub `2.23`: `meta` OK for the
  title page above (after the code changes; no provider module code changed).
- **No on-device validation was possible**: `adb devices` is empty and no
  emulator is available on this machine.

## Honest scores

- Developer confidence: **8.5/10**. The recovery and diagnostics are
  unit-tested, the failure path is proven by code and the live provider is
  healthy, but the exact device state that triggered the report could not be
  inspected and the APK has not been run on a TV.
- User score: **pending device test** - cannot honestly be set or raised
  without confirming a card opens and plays on the user's device.

## Build

- `versionCode 34`, `versionName 1.2.22`, minSdk 21, targetSdk 34.
- Artifact: debug-built `VegaTV-1.2.22.apk` (same signing key as earlier
  releases so installed TVs update in place; version bump lets 1.2.21 discover
  the update).
- SHA-256: `1F13184E347154A8CE4A785FF14B968CCDD6ACFC5108AE0BA5EF78EB85F7DB41`.
