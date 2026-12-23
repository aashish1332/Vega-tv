# 1.2.17

## Playback

- **Continue Watching 403.** Automatic stream selection now stays inside the
  fresh provider resolve. Saved-only mirrors (URLs signed when the history row
  was written, often expired) remain selectable but can never win an automatic
  pick. The hard-HTTP-refusal auto-reload keeps the failed links, clears the
  remembered server and leaves failover eligible, so the retry cannot land on
  the same dead URL.
- **Spartacus labels.** Provider module code was uploaded to the WebView as
  `atob()` chunks (Latin-1) and eval'd, turning every non-ASCII character in
  provider source into mojibake (`•` became `â€¢`, `–` became `â€“`). The code is
  now accumulated as base64 and decoded once with `TextDecoder('utf-8')`.
- **Quality tab.** `qualityLinksOf` no longer treats a series' episode deck as
  movie quality cards: a declared non-movie type returns no alternates, and
  `Episode-01` is recognised as an episode title. Season rows on the detail
  page are ordered by season, then quality/size, so a show that lists the same
  season once per quality leads with 2160p instead of provider order.

## Pixeldrain

- The parallel range engine never starts for Pixeldrain hosts (no probe, no
  chunk engine); every other host keeps it.
- A slow stall on Pixeldrain marks its free quota as throttled for 3 hours:
  `preferPixeldrain` and the best-stream pick stop hoisting it, and the player
  switches to the best other mirror keeping the position.

## WARP

- Optional player-owned WARP tunnel using the official embeddable WireGuard
  engine (`com.wireguard.android:tunnel`), split-tunnelled to this app.
- Per session the player probes the default path and the WARP path with a
  bounded read and keeps WARP only when it delivers more (or the default
  failed). The tunnel is dropped on player exit.
- Registration through Cloudflare's client API, with a Settings setup button;
  a local WARP proxy (SOCKS5/HTTP) remains available as an alternative.
- Per-video DNS pins are cleared when the player closes.

## Verification

- `:app:compileDebugKotlin`, `:app:compileDebugJavaWithJavac` clean.
- `:app:testDebugUnitTest` and `:app:lintDebug` green.
- `:app:assembleDebug`: versionCode 29, versionName 1.2.17, minSdk 21,
  targetSdk 34, SHA-256 `E783E4CD93A41D97B6A47707947FDF9E7F16AF029EF6AA5BF65AB0B30834FD9E`.
