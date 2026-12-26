# VegaTV 1.2.21 - WARP playback fix and hardening

WARP now carries playback when it should. 1.2.20 could decide that WARP was
needed while playback was already starting on the slow direct path; when the
tunnel won, nothing re-prepared the stream through it, and a direct-path error
or stall could fail over away from the very stream WARP was fixing. 1.2.21
fixes that race and hardens the tunnel lifecycle around it.

## Root cause

- Playback started immediately on the direct path while the WARP assessment
  ran concurrently. A WARP verdict that arrived after playback started was only
  shown in the badge: the player was never re-prepared through the tunnel.
- A direct-path error or slow-buffer failover during the check abandoned the
  link (or triggered the Pixeldrain mirror jump) before WARP had a chance to
  take over.
- A tunnel prepared for a previous link could stay attached to playback; when
  that tunnel was dropped, the player was not rebuilt on the direct path.

## What changed

- **Bounded head start before the first prepare** (`WARP_PLAYBACK_HEAD_START_MS`
  = 12 s): the first stream waits for the WARP verdict (or the VPN consent
  dialog, which ends the wait immediately), then starts direct if the verdict
  is still pending, and is re-prepared on the chosen path when the verdict
  lands. Replacing an already-prepared link (server switch, next episode) or
  turning auto WARP off never waits. While it waits, the stage names what it
  is doing instead of showing a black screen.
- **Re-prepare when the path changes** (`warpNeedsPlaybackReload`): direct
  playback is rebuilt through the tunnel when WARP wins; tunnel playback is
  rebuilt direct when the tunnel is dropped or revoked. The position just
  watched is kept. Tunnel generations (`tunnelStoppedRev` / `preparedTunnelRev`)
  mark playback prepared through a stopped tunnel as stale even if WARP is
  reconnecting for the same link.
- **Failover held only while the chosen path is being prepared**
  (`shouldHoldFailover`): direct-path errors and Pixeldrain slow-buffer
  failover are held while the verdict is pending or a requested re-prepare has
  not completed, then re-evaluated. A prepare that failed outright leaves the
  revisions equal, so its error is shown instead of held forever.
- **Dropped tunnel recovery** (`warpTunnelDropped`): a connected tunnel revoked
  behind the player's back (another VPN took over, the system stopped it) is
  detected on player error, on a still-stalling stream, and once on resume.
  WARP is re-assessed so the badge and playback recover instead of claiming
  "connected" on a dead path. A tunnel that is still up is never torn down by
  a stall.
- **Every tunnel teardown is one operation** (`stopTunnelAndInvalidate`):
  stopping the VPN and evicting its pooled sockets always bump the tunnel
  generation together, non-cancellably, so a cancelled assessment or a
  re-assigned link cannot leave playback on an untracked tunnel.
- **Bounded resolver probes**: each probe has a shared deadline, clients use
  4 s connect / 5 s read / 7 s call timeouts and DoH bootstrap 3 s / 3 s / 4 s
  without retry, so the verdict wait and the probe lock cannot be held hostage
  by one slow resolver.
- **DNS tuning stays out of the tunnel's way**: `tune()` is skipped while WARP
  is pending or connected (never competing with the assessment or probing
  through the tunnel), the player listener reads the live WARP setting, and
  `VideoDnsTuner.close()` on exit stops an in-flight race from pinning a host
  after the player-scoped DNS answers were cleared.
- **Stall clock** follows the prepare (never re-keyed on its own value, so a
  fresh rebuffer cannot read "slow"), is cleared before the head-start wait,
  and a stall that began while the first assessment was measuring is retried
  once as soon as that verdict settles without a tunnel. Only a playable link
  is assessed: an unsupported DRM stream stops any previous tunnel and leaves
  a settled badge without sweeping resolvers or asking for VPN consent.
- **The WARP badge is part of the player chrome** (`shouldShowWarpBadge`): it
  appears with the controls and disappears with them instead of staying over
  the picture for the whole film, and yields while the menu panel, a server
  switch or the auto-next card is up. Focus and the OK-button routing are
  released when it hides, and the WARP state keeps updating behind it so the
  live state is shown again as soon as the chrome returns.

## Verification

- `:app:compileDebugKotlin` - passed
- `:app:testDebugUnitTest` - 35 tests, 0 failures (AdaptiveDns 7, NetClients 4,
  WarpDecision 17, WarpProbe 7)
- `:app:lintDebug` - passed (0 errors, 47 baseline warnings, 6 infos)
- `:app:assembleDebug` - passed
- Tunnel datapath (WireGuard handshake, DNS, TLS and HTTPS through the tunnel)
  was proven live earlier with the Python probe scripts; no additional live
  test device was available for this build (`adb devices` empty, nested
  emulator cannot start without hardware acceleration), so on-device
  behaviour was verified by code review, unit tests, lint and build only.

## Build

- `versionCode 33`, `versionName 1.2.21`, minSdk 21, targetSdk 34.
- Artifact: debug-built `VegaTV-1.2.21.apk` (same signing key as earlier
  releases so installed TVs update in place).
- SHA-256: `C53463F154C3E3B86D49329C30C6C218F67A83F0D1B14955414B50C8E4BCAD75`.
