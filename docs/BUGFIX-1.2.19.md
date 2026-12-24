# VegaTV 1.2.19 - WARP verification follow-ups

Re-verifying the WARP / 1.1.1.1 VPN against the live Cloudflare service proved
the tunnel itself works (registration, WireGuard handshake, ICMP and DNS over
the tunnel). It also exposed five ways the in-app comparison could still get
the wrong answer:

1. **HLS was compared on its playlist.** `probePath` read 512 KiB of
   `cur.link`. For an HLS title that URL is a `.m3u8` playlist of a few KB,
   so both the direct and WARP probes timed a text fetch instead of video
   bytes. WARP can be much faster at video and still lose that race, or the
   reverse.
2. **Exit trace timeout was shorter than the first handshake.** The trace ran
   with a 2500 ms total timeout; a live first WireGuard handshake took about
   1 s on a fast link and a TV box can be slower. A timeout also lost the
   only independent confirmation of which path carried the app.
3. **`warp=off` was recorded but ignored.** Cloudflare's trace says
   `warp=off` when the request did not leave through WARP. The decision did
   not treat that as a failed tunnel, so a VpnService that came up without
   routing this app (or a route that silently fell back to direct) could
   still win on probe noise.
4. **`WarpSession.isUp` was never updated when the tunnel died.** The WireGuard
   backend reports a revoked tunnel through `Tunnel.onStateChange`, but the
   callback only logged it. A tunnel taken over by another VPN stayed "up" in
   the app, and `stop()` skipped cleanup.
5. **`VpnService.prepare` ran on the main thread.** It is a binder call made
   inside the player's `LaunchedEffect`; a slow system VPN service could
   delay a frame.

## Fixes

- **HLS-aware probe** (`WarpProbe.kt`, `PlayerScreen.kt`): HLS URLs are
  followed playlist -> highest-bandwidth variant -> media playlist -> first
  media segment (`#EXT-X-MAP` init segment when no `#EXTINF` exists yet), and
  that segment's bytes are measured. Playlist reads are capped at 512 KiB and
  at most 3 playlist hops. Progressive files are read directly as before.
- **Trace timeout and semantics** (`WarpTrace.kt`, `PlayerScreen.kt`): trace
  timeout raised to 6000 ms; `traceSaysWarpOff` makes an explicit `warp=off`
  a hard failure (`exit trace still direct (warp=off)`) that drops the tunnel
  and uses direct. A missing trace is still not treated as proof either way.
- **Failed WARP probe falls back explicitly**: a WARP probe returning 0 KB/s
  now records `probe through WARP failed` instead of looking like a slow but
  usable tunnel.
- **Tunnel state is live** (`WarpSession.kt`): `PlayerTunnel.onStateChange`
  mirrors the backend state into `WarpSession.isUp`, and the keep decision
  requires the tunnel to still be up.
- **Consent off the main thread**: `WarpSession.consentIntent` is called on
  `Dispatchers.IO`.
- **Tests**: new `WarpProbeTest` (7 tests: master/media playlists, relative
  and absolute URIs, init segments, bare segment lists, bad input) and a
  `traceSaysWarpOff` test in `WarpDecisionTest`.

## Re-verification of WARP against the live service

Done from the development machine (no Android device attached was available):

- Registration via the app's exact request returns HTTP 200 with an interface
  address and peer key; an invalid key returns 401.
- Generated INI parses with `com.wireguard.config.Config.parse` from the
  WireGuard tunnel AAR, which ships `libwg-go.so` for all four Android ABIs.
- `GoBackend` bytecode: waits for `VpnService`, resolves the endpoint,
  restricts the tunnel to `tv.vega.tv` (`addAllowedApplication`), and calls
  `Tunnel.onStateChange` on revoke.
- Live handshake + data plane (`wg_datapath_test.py`): handshake OK,
  ICMP echo `172.16.0.2 -> 1.1.1.1` answered inside the tunnel, DNS A query
  for `example.com` via `1.1.1.1` returned a valid answer inside the tunnel.
  `162.159.192.3:2408` answered 5/5 handshakes; `.1` and `.2` each had a
  timeout in 5 tries.

## Verification commands

- `:app:compileDebugKotlin` - passed
- `:app:testDebugUnitTest` - 25 tests, 0 failures (7 + 4 + 7 + 7)
- `:app:lintDebug` - passed
- `:app:assembleDebug` - passed

## Build

- `versionCode 31`, `versionName 1.2.19`, minSdk 21, targetSdk 34.
- Artifact: debug-built `VegaTV-1.2.19.apk` (same signing key as earlier
  releases so installed TVs update in place).
- SHA-256:
  `398FECA28540EDB67089D2D206BA21A783DAED4DB85521F20C85053E62CF8CD1`.
