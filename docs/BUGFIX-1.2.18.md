# VegaTV 1.2.18 — WARP consent, real comparison, diagnostics

## What was broken in 1.2.17

1. **Dead external proxy killed all networking.** A saved SOCKS5/HTTP proxy
   (`127.0.0.1:1080`) was applied to every OkHttp call even when nothing was
   listening, so Home/provider fetches, probes and playback all failed with
   `ECONNREFUSED`.
2. **VPN consent was fire-and-forget.** The player launched the system VPN
   dialog and immediately continued as if WARP were up (`warpChecked = true`),
   then ran the WARP probe over the still-direct path. The dialog's result was
   ignored, so WARP was never actually started before the comparison.
3. **No evidence.** The WARP start result was swallowed with
   `runCatching { ... }.isSuccess` with no exception text, no exit-IP check and
   no persisted record of what happened.

## Fixes

- **External proxy reachability gate** (`NetClients.kt`): `ProxyStatus { OFF,
  ACTIVE, UNREACHABLE }`. An enabled proxy is probed with a 350 ms TCP connect;
  only a reachable one is applied. An unreachable stored proxy is ignored and
  direct networking keeps working. Settings shows "Proxy unreachable — ignored,
  using direct network" with a one-tap "Turn off proxy".
- **Settings copy split**: "External proxy (optional)" vs "In-app WARP tunnel
  (player)" — the stale claim that WARP cannot run in the app is gone.
- **Real VPN consent flow** (`PlayerScreen.kt`): the consent result is now
  awaited through a `CompletableDeferred` (up to 180 s). Only an approved
  consent (or no consent needed) starts WARP. Direct speed is probed first,
  then WARP is started, the Cloudflare exit trace is fetched, and the same
  bounded probe runs over the tunnel. WARP is kept only when
  `shouldKeepWarp(direct, warp)` — `warp > direct * 1.3`, or direct failed and
  WARP delivered data; otherwise the tunnel is stopped and playback stays
  direct. Denial, timeout, and start failure each produce a readable on-screen
  status and fall back to direct.
- **Diagnostics**: `WarpSession.start` now logs the backend class, exit trace
  (`ip=`, `warp=`, `loc=`) proves which path carried the request, and each
  comparison writes consent / direct KB/s / WARP KB/s / exit / decision /
  error to logcat `VegaWarp` and to `DiagLog.LAST_WARP`, shown in
  Settings → Diagnostics as "Last WARP session" and cleared by the existing
  "Clear diagnostics" button.

## Tests

- `NetClientsTest`: disabled proxy is `OFF` without probing; reachable proxy is
  `ACTIVE`; dead proxy is `UNREACHABLE`.
- `WarpDecisionTest`: margin threshold, failed-probe rules, non-finite values,
  Cloudflare `/cdn-cgi/trace` parsing (valid, missing ip, missing warp/loc).

## Build

- `versionCode 30`, `versionName 1.2.18`, minSdk 21, targetSdk 34.
- `:app:compileDebugKotlin`, `:app:testDebugUnitTest`, `:app:lintDebug`,
  `:app:assembleDebug` verified.
