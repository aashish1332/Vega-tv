@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.vega.tv.ui.player

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.IconButton
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.isActive
import kotlin.math.abs
import tv.vega.tv.data.ServiceLocator
import tv.vega.tv.data.diag.DiagLog
import tv.vega.tv.data.history.WatchEntry
import tv.vega.tv.data.net.NetClients
import tv.vega.tv.data.net.VideoDnsTuner
import tv.vega.tv.data.warp.WARP_PLAYBACK_HEAD_START_MS
import tv.vega.tv.data.warp.WARP_SLOW_KBPS
import tv.vega.tv.data.warp.WarpEndpoint
import tv.vega.tv.data.warp.WarpMeta
import tv.vega.tv.data.warp.WarpPhase
import tv.vega.tv.data.warp.WarpPreflight
import tv.vega.tv.data.warp.WarpSession
import tv.vega.tv.data.warp.warpCandidatePlan
import tv.vega.tv.data.warp.warpEndpointsToTry
import tv.vega.tv.data.warp.WarpUiState
import tv.vega.tv.data.warp.fetchExitTrace
import tv.vega.tv.data.warp.formatDnsSpeeds
import tv.vega.tv.data.warp.isHlsUrl
import tv.vega.tv.data.warp.nextHlsProbeTarget
import tv.vega.tv.data.warp.shouldHoldFailover
import tv.vega.tv.data.warp.shouldKeepWarp
import tv.vega.tv.data.warp.shouldRetryWarpOnStall
import tv.vega.tv.data.warp.shouldShowWarpBadge
import tv.vega.tv.data.warp.shouldTryWarp
import tv.vega.tv.data.warp.traceSaysWarpOff
import tv.vega.tv.data.warp.warpNeedsPlaybackReload
import tv.vega.tv.data.warp.warpTunnelDropped
import kotlinx.coroutines.NonCancellable
import tv.vega.tv.data.model.VegaStream
import tv.vega.tv.data.model.SkipInterval
import tv.vega.tv.data.model.identityKey
import tv.vega.tv.player.BufferSignals
import tv.vega.tv.player.MatroskaCueDataSource
import tv.vega.tv.player.ParallelRangeDataSource
import tv.vega.tv.player.VegaLoadControl
import tv.vega.tv.player.PlaybackSession
import tv.vega.tv.player.PlayerKeyBus
import tv.vega.tv.player.createDrmSessionManager
import tv.vega.tv.player.drmUnsupportedReason
import tv.vega.tv.player.playbackErrorMessage
import tv.vega.tv.player.isMovieInfo
import tv.vega.tv.player.qualityScore
import tv.vega.tv.ui.common.UiState
import tv.vega.tv.ui.common.VegaSpinner
import tv.vega.tv.ui.theme.ScrimHeavy
import tv.vega.tv.ui.theme.VegaPrimary

private const val AUTO_HIDE_MS = 5_000L
private const val UI_TICK_MS = 200L
private const val SEEK_STEP_MS = 10_000L
private const val AUTO_NEXT_SECONDS = 8
private const val MIN_TRACK = 0.001f

/**
 * Timeline values owned by the chrome clock. They are read only where they are
 * drawn (scrubber, stats overlay), never at the player root: a 5 Hz position
 * update must not recompose the surface and re-apply frame-rate/subtitle
 * settings through the AndroidView update block.
 *
 * @Stable because every public property is snapshot-backed: a write notifies
 * composition, and the identity equals is consistent. Without it the whole
 * chrome would be inferred unstable and re-composed for every parent pass.
 */
@Stable
private class PlayerClock {
    var positionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(1L)
    var bufferedMs by mutableLongStateOf(0L)
}

/**
 * Values of the "Stats for nerds" panel. Same rule as [PlayerClock]: the panel
 * reads them, the player root never does. Dropped-frame callbacks can arrive in
 * bursts during jank, and a root-level state read there would recompose the
 * surface (and re-run its AndroidView update) for every burst.
 */
@Stable
private class PlayerStats {
    var video by mutableStateOf("")
    var audio by mutableStateOf("")
    var dropped by mutableIntStateOf(0)
    var source by mutableStateOf("one connection")
}

private data class Skip(val title: String, val fromMs: Long, val toMs: Long)

/**
 * What the seek overlay shows: direction, the accumulated step of the current
 * key burst (±10s per press, so a held key reads as ±30s), and the target time.
 *
 * [blocked] is the honest answer for a source ExoPlayer cannot seek (a live
 * edge or an index-less file): the overlay says so instead of letting the seek
 * silently restart playback at 0:00. [live] picks the wording.
 */
private data class SeekOsd(
    val direction: Int,
    val targetMs: Long,
    val stepMs: Long,
    val blocked: Boolean = false,
    val live: Boolean = false,
)

/**
 * Burst-seek accumulator that survives key-handler effect restarts.
 *
 * The handler effect is re-keyed whenever the UI shows or hides, so state owned
 * by the effect dies at exactly the wrong moment: the keypress that starts a
 * seek is also the keypress that reveals the UI. This holder lives in
 * `remember`, one level above the effect's churn.
 */
private class SeekCoalescer {
    var pendingMs = 0L
    var job: Job? = null
}

/**
 * Forward-buffer budget in bytes for this device.
 *
 * A fixed cap cannot serve both a 2 GB TV stick and a 4K box. The old fixed
 * 64 MB was only ~6 s at 80 Mbps, and a 5 s back buffer took most of it (see
 * [VegaLoadControl]), so a large 4K HDR file had almost no forward cushion and
 * rebuffered continuously. The official client instead sizes the buffers from
 * the device: at most 35% of the app heap and 1/32 of total RAM. Keep the old
 * 64 MB as the floor so no device gets a smaller buffer than 1.1.3, and cap the
 * result at 256 MB — enough for ~20 s of a 100 Mbps remux while still a
 * fraction of the heap on the boxes that can afford it.
 *
 * [VegaLoadControl] applies this value as the forward read-ahead cap, exactly
 * like the official client: once the allocator holds the budget and more than
 * five seconds are buffered, loading stops until playback frees the blocks.
 * The five-second floor keeps a high-bitrate film from stopping with an empty
 * buffer, and the cap still bounds memory.
 */
private fun mediaBufferBudgetBytes(ctx: Context): Int {
    val heap = Runtime.getRuntime().maxMemory()
    val info = ActivityManager.MemoryInfo()
    (ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)
        ?.getMemoryInfo(info)
    // totalMem can be 0 on very old APIs; the heap is then the only bound.
    val totalRam = if (info.totalMem > 0) info.totalMem else heap * 8
    val safe = minOf((heap * 0.35).toLong(), totalRam / 32)
    return minOf(maxOf(64L * 1024 * 1024, safe), 256L * 1024 * 1024).toInt()
}

/**
 * Native player twin of the desktop/TV web console.
 *
 * Layout (visible while the UI is up, auto-hidden after [AUTO_HIDE_MS] of
 * stillness):
 *
 *   ┌──────────────────────────────────────────────────────────┐
 *   │ ←  Title / episode                        server · 1080p │  top bar
 *   │                                                          │
 *   │              ⏪ 10        ⏵ / ⏸       10 ⏩                │  center controls
 *   │                                                          │
 *   │   01:12 ────────●───────────────────────── -28:31        │  scrubber
 *   │  Audio CC Subs 1.0x 4K HDR …  Server  Fit  Stats  ◀ Prev  Next ▶ │  action row
 *   └──────────────────────────────────────────────────────────┘
 *
 * Keys (the remote, not the surface, drives playback — see [PlayerKeyBus]):
 *   OK          play/pause — or reveal the UI when it is hidden
 *   ← / →       seek: ±10% on the scrubber, ±10s otherwise, even while the
 *               chrome is hidden (no UI opens) — D-pad movement only between
 *               the other control buttons
 *   ↑ / ↓       spatial navigation / reveal the UI when hidden
 *   MENU        server · quality · audio · subs · speed panel
 *   BACK        closes the panel, cancels auto-next, hides the UI, exits
 */
@Composable
fun PlayerScreen(
    onBack: () -> Unit,
    onSolveWaf: (String) -> Unit = {},
    vm: PlayerViewModel = viewModel(),
) {
    val ctx = LocalContext.current
    val displayMetrics = ctx.resources.displayMetrics
    val displayWidth = displayMetrics.widthPixels.coerceAtLeast(1)
    val displayHeight = displayMetrics.heightPixels.coerceAtLeast(1)
    // Auto-quality reads this before the (slower) provider resolve completes.
    LaunchedEffect(displayHeight) { vm.maxPlaybackHeight = displayHeight }
    val state by vm.state.collectAsStateWithLifecycle()
    val wafUrl by vm.wafUrl.collectAsStateWithLifecycle()
    val nextError by vm.nextError.collectAsStateWithLifecycle()
    val nextErrorTitle by vm.nextErrorTitle.collectAsStateWithLifecycle()
    val switching by vm.switching.collectAsStateWithLifecycle()
    // ── Stage state ──────────────────────────────────────────────────────────
    // The player is the screen, not a reward for a successful resolve. Play
    // opens it at once — title, chrome, MENU — and the source is resolved
    // underneath. A resolve failure then has somewhere to land: the same stage,
    // with its own Retry / Solve / Back, instead of a bare error page that
    // replaces the player before playback ever begins.
    val streams = (state as? UiState.Success)?.data.orEmpty()
    val resolving = state is UiState.Loading
    val resolveError: String? = when (val s = state) {
        is UiState.Error -> s.message
        is UiState.Success ->
            if (s.data.isEmpty()) "The provider returned no playable streams for this title." else null
        else -> null
    }
    val sel = streams.getOrNull(vm.selectedIndex) ?: streams.firstOrNull()
    val hasMedia = sel != null
    // Hindi is the requested default. "auto" clears the preference and lets
    // the source pick; a manual MENU ▸ Audio choice still wins for this stream.
    val audioLanguage by ServiceLocator.settings.audioLanguage
        .collectAsStateWithLifecycle(initialValue = "hi")
    val dnsTune by ServiceLocator.settings.dnsTune
        .collectAsStateWithLifecycle(initialValue = false)
    val warpIni by ServiceLocator.settings.warpConfig
        .collectAsStateWithLifecycle(initialValue = "")
    val warpMetaRaw by ServiceLocator.settings.warpMeta
        .collectAsStateWithLifecycle(initialValue = "")
    val warpAuto by ServiceLocator.settings.warpAuto
        .collectAsStateWithLifecycle(initialValue = true)
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()

    var menuOpen by remember { mutableStateOf(false) }
    var menuTab by remember { mutableStateOf(0) } // 0 server 1 quality 2 audio 3 subs 4 speed
    // The timeline lives in one holder so only the scrubber/stats subtree reads
    // it; the player root and the video surface stay out of the 5 Hz updates.
    val clock = remember { PlayerClock() }
    var resizeMode by remember {
        mutableStateOf(androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT)
    }
    // Live WARP indicator state: shown persistently in the player, never
    // only while buffering. Needs a config and auto mode to ever connect.
    val warpConfigured = warpAuto && warpIni.isNotBlank()
    // Long-lived callbacks (the player listener) need the current value rather
    // than the one captured when they were created, without being re-keyed
    // (which would recreate the player) when the setting changes.
    val warpConfiguredNow = rememberUpdatedState(warpConfigured)
    var warpUi by remember { mutableStateOf<WarpUiState?>(null) }
    // Bumped to re-assess: WARP failed/denied earlier, or the stream stalled.
    var warpRetry by remember { mutableIntStateOf(0) }
    var warpSlowRetried by remember(sel?.link) { mutableStateOf(false) }
    // Link whose WARP decision is already settled (tunnel, if any, is for it).
    var warpForLink by remember { mutableStateOf<String?>(null) }
    // Link whose VPN consent dialog is currently open: playback must not sit
    // frozen behind a user-paced dialog, so it starts direct meanwhile.
    var warpConsentFor by remember { mutableStateOf<String?>(null) }
    // What the last successful prepare actually used. WARP can be decided
    // after playback already started direct, in which case the media must be
    // re-prepared through the tunnel (and back to direct if WARP is dropped).
    var preparedLink by remember { mutableStateOf<String?>(null) }
    var preparedWithWarp by remember { mutableStateOf(false) }
    // Bumped when a settled verdict makes the current prepare stale.
    var warpReloadRev by remember { mutableIntStateOf(0) }
    // [warpReloadRev] the last successful prepare started at.
    var preparedRev by remember { mutableIntStateOf(0) }
    // Bumped every time the tunnel is torn down. A prepare made through an
    // older tunnel generation is dead even if WARP reconnects for the same
    // link afterwards, so the two revisions are compared as well.
    var tunnelStoppedRev by remember { mutableIntStateOf(0) }
    // [tunnelStoppedRev] at the last successful prepare.
    var preparedTunnelRev by remember { mutableIntStateOf(0) }
    // Monotonic id of the WARP assessment that currently owns tunnel teardown,
    // bumped every time a tunnel is torn down. A cancelled assessment can still
    // be finishing a blocking probe/start (withContext waits for its IO block),
    // and its finally must not stop the tunnel a newer assessment has already
    // brought up for another link.
    val warpAssessmentGen = remember { java.util.concurrent.atomic.AtomicInteger(0) }
    // Link whose first prepare is deliberately waiting for a WARP verdict
    // (bounded head start), so the stage can show a spinner instead of black.
    // A link rather than a boolean, and never reset from a cancelled effect's
    // finally: a quick restart for another link must not be cleared by the
    // run it replaced.
    var awaitVerdictLink by remember { mutableStateOf<String?>(null) }
    // Stall duration for the current prepare. Kept here because re-preparing
    // on another path (e.g. direct -> WARP) resets it together with
    // preparedWithWarp, so failover never acts on the previous path's stall.
    var bufferingFor by remember(sel?.link) { mutableLongStateOf(0L) }
    val bufferingSlow by remember(sel?.link) { derivedStateOf { bufferingFor > 6 } }
    var playError by remember { mutableStateOf<String?>(null) }
    var rawPlayError by remember { mutableStateOf<String?>(null) }
    // The Media3 code behind the last raw error, for the one automatic
    // re-resolve a hard HTTP refusal earns.
    var lastErrorCode by remember { mutableIntStateOf(0) }
    var autoReloaded by remember(PlaybackSession.startIndex) { mutableStateOf(false) }
    // Mirrored from the player each tick *and* set on the button press itself,
    // so the play/pause glyph flips on the keypress rather than up to 200ms
    // later when the clock next runs.
    var isPlayingNow by remember { mutableStateOf(true) }
    var speedNow by remember { mutableFloatStateOf(1f) }

    // "Stats for nerds" overlay (INFO key / MENU ▸ Stats). The values live in
    // a holder read only by the panel, never at this root.
    var statsOpen by remember { mutableStateOf(false) }
    val stats = remember { PlayerStats() }
    // The seek-burst accumulator must outlive the key-handler effect: that
    // effect is re-keyed the moment the UI shows, and a job owned by it would
    // be cancelled mid-flight — the seek from the very keypress that revealed
    // the UI would silently vanish.
    val seekCoalescer = remember { SeekCoalescer() }

    // ── UI visibility ────────────────────────────────────────────────────────
    // A wall-clock stamp recomputed on every interaction, read by one loop.
    // The previous implementation keyed a delay off `showUI` transitions, so a
    // single key press left the controls on screen for the rest of the video:
    // the coroutine that would have hidden them had already run to completion.
    var showUI by remember { mutableStateOf(true) }
    var lastInteraction by remember { mutableLongStateOf(System.currentTimeMillis()) }

    fun touch() {
        lastInteraction = System.currentTimeMillis()
        showUI = true
    }

    var seekOsd by remember { mutableStateOf<SeekOsd?>(null) }
    var autoNextLeft by remember { mutableStateOf<Int?>(null) }
    var autoNextDismissed by remember { mutableStateOf(false) }
    // True when the stream died at its very last bytes (a truncated final
    // fragment, usually a lying Content-Length header). The picture is over
    // even though the player never reached STATE_ENDED, so the auto-next
    // countdown below must still be allowed to run.
    var tailFailed by remember { mutableStateOf(false) }

    // A failed auto-next must stop the countdown that produced it: otherwise
    // the loop keeps firing every cycle against the same provider error and
    // skips episodes one at a time.
    LaunchedEffect(nextError) {
        if (nextError != null) {
            autoNextDismissed = true
            autoNextLeft = null
        }
    }

    // Auto-hide is a single timer armed while the chrome is actually up, not a
    // 5 Hz poll for the whole movie. Every input that can reset or cancel it
    // (an interaction, a pause, the menu) is a key of this effect, so the
    // countdown restarts by itself and nothing runs while the controls are away.
    LaunchedEffect(
        showUI, menuOpen, playError, autoNextLeft, isPlayingNow, lastInteraction,
        resolving, resolveError, hasMedia,
    ) {
        // Never hide while paused: a frozen frame with no controls reads as
        // a crash, and every TV player keeps its chrome up when paused.
        // Nor while the stage has no source yet, or is showing a resolve
        // failure: that card is the only thing on screen saying what happened,
        // and it must not fade out from under the viewer.
        if (!showUI || menuOpen || playError != null || autoNextLeft != null || !isPlayingNow ||
            resolving || resolveError != null || !hasMedia
        ) {
            return@LaunchedEffect
        }
        val waited = System.currentTimeMillis() - lastInteraction
        delay((AUTO_HIDE_MS - waited).coerceAtLeast(0L))
        showUI = false
        // Focus must leave the (now uncomposed) controls, or the next
        // arrow press is consumed by an invisible focus target.
        focusManager.clearFocus()
    }

    // Where focus sits, so the key handler below knows whether a DPAD press is
    // navigation (let Compose move it) or playback (seek here).
    var controlFocused by remember { mutableStateOf(false) }
    var scrubberFocused by remember { mutableStateOf(false) }

    val trackSelector = remember {
        DefaultTrackSelector(ctx).apply {
            // No cap. Every rendition the provider offers is a real rendition:
            // banding audio on a 1080p stream to 2 channels because a heuristic
            // decided that was "typical" is a quality loss with no upside, and
            // AdaptiveSetSize is still in Media3 precisely because providers
            // hand out track sets that are not uniform.
            parameters = buildUponParameters()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                // HLS masters offer every ladder rung, not just the link the
                // provider named. Cap adaptive video at the panel's own size;
                // otherwise ExoPlayer happily pulls a 4K variant on a 1080p TV
                // and spends the whole film dropping frames.
                .setMaxVideoSize(displayWidth, displayHeight)
                .setPreferredAudioLanguages(*preferredAudioCodes(audioLanguage))
                .build()
        }
    }
    LaunchedEffect(audioLanguage) {
        trackSelector.parameters = trackSelector.buildUponParameters()
            .setPreferredAudioLanguages(*preferredAudioCodes(audioLanguage))
            .build()
    }
    // Header-aware HTTP stack: the factory reads the current header snapshot on
    // every request, so per-stream provider auth applies to media + segments.
    //
    // This is OkHttp rather than the platform URLConnection stack because a
    // film makes hundreds of segment/range requests: OkHttp keeps the TLS
    // connection and (for HLS) the HTTP/2 stream alive between them. The
    // platform stack re-handshakes far more often, which is exactly what turns
    // a 1080p HLS stream into periodic 2–4s stalls on a weak TV SoC.
    val mediaHeaders = remember {
        java.util.concurrent.atomic.AtomicReference<Map<String, String>>(emptyMap())
    }
    fun mediaFactory(client: okhttp3.OkHttpClient): DataSource.Factory =
        object : DataSource.Factory {
            override fun createDataSource(): DataSource =
                OkHttpDataSource.Factory(client)
                    .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0")
                    // Merged, not overwritten: a second setDefaultRequestProperties
                    // call replaces the first, which would silently drop every
                    // provider authorization header the moment an Accept were added.
                    .setDefaultRequestProperties(
                        // Cookies are provider credentials too. Dropping them
                        // makes otherwise valid signed/HLS servers return 403.
                        mediaHeaders.get() + ("Accept" to "*/*"),
                    )
                    .createDataSource()
        }
    // Every media request is wrapped so a server that answers a large
    // unbounded GET with 403 is retried as a bounded 1 MB range, exactly as
    // the official client does. Once that probe succeeds, the URL is streamed
    // in bounded chunks for the rest of the session, so a seek, a quality
    // switch or a later open on the same URL cannot turn into a 403.
    // Captured once: if the DoH setting replaces NetClients.http later, the
    // requests and the pool eviction must still refer to the same client.
    val sharedHttp = remember { NetClients.http }
    val headerHttp = remember {
        tv.vega.tv.player.RangeFallbackDataSource.Factory(mediaFactory(sharedHttp))
    }
    // Chunk downloads prefer genuinely separate sockets. On the shared
    // HTTP/2 client, "four connections" is four multiplexed streams on one TCP
    // connection, so a server that shapes each connection still starves the
    // film. The HTTP/1.1-only client reuses the same pool, headers, cookies
    // and DoH resolver but negotiates a fresh HTTP/1.1 connection per
    // concurrent range request. The shared client stays as the fallback for a
    // server that refuses those extra sockets but accepts multiplexed streams.
    val chunkClient = remember {
        sharedHttp.newBuilder()
            .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
            .build()
    }
    val rangeChunkHttp = remember { mediaFactory(chunkClient) }
    // A closed range request is not a closed socket: OkHttp keeps the
    // connection idle for minutes, and a server that counts connections keeps
    // refusing the next request (403) until those sockets are really gone.
    // Dropping the idle connections when a parallel phase ends is what stops
    // the refusal from outliving the experiment.
    val releaseSockets = remember {
        Runnable {
            chunkClient.connectionPool.evictAll()
            sharedHttp.connectionPool.evictAll()
        }
    }
    // Per-video resolver measurement: once playback is running, the host is
    // scored through each DNS candidate and the fastest is pinned for it.
    val dnsTuner = remember { VideoDnsTuner(sharedHttp, NetClients.adaptiveDns) }
    // Isolated pool: a socket opened for the "default" probe must never be
    // reused for the "through WARP" probe, or both numbers measure one path.
    val probeClient = remember {
        sharedHttp.newBuilder()
            .connectionPool(okhttp3.ConnectionPool(0, 1, java.util.concurrent.TimeUnit.SECONDS))
            // One bounded transfer per WARP verdict: a stalled tunnel must
            // answer "not kept" quickly instead of holding the check open for
            // the player's full media timeouts.
            .connectTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(7, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }
    // Drop idle sockets whenever the network path changes: connections pooled
    // before WARP came up bypass the tunnel, and connections opened through
    // the tunnel are dead once it stops. Active streams are not interrupted by
    // evictAll; only idle keep-alive sockets are closed.
    val evictPlayerPools = remember {
        Runnable {
            releaseSockets.run()
            probeClient.connectionPool.evictAll()
        }
    }

    /** Reads up to [WARP_PROBE_BYTES] from an open source, then closes it. */
    fun measureSource(
        source: DataSource,
        maxMs: Long = WARP_PROBE_MAX_MS,
        onError: (Throwable) -> Unit = {},
    ): Double {
        return try {
            val buffer = ByteArray(32 * 1024)
            var total = 0L
            val start = System.nanoTime()
            val deadline = start + maxMs.coerceAtLeast(1L) * 1_000_000L
            while (total < WARP_PROBE_BYTES) {
                if (System.nanoTime() > deadline) break
                val read = source.read(buffer, 0, buffer.size)
                if (read <= 0) break
                total += read
            }
            val ms = (System.nanoTime() - start) / 1_000_000.0
            if (ms <= 0.0) 0.0 else total / ms
        } catch (t: Throwable) {
            onError(t)
            0.0
        } finally {
            runCatching { source.close() }
        }
    }

    /**
     * KB/s over one bounded read of [link] on the current network path.
     *
     * A progressive file is read directly. An HLS URL is only a playlist
     * (a few KB), so the playlist is followed - master to highest variant to
     * media playlist - until it names the first media segment, and that
     * segment's bytes are what gets measured. Measuring the playlist itself
     * would compare two tiny text fetches instead of video throughput.
     */
    fun probePath(
        link: String,
        client: okhttp3.OkHttpClient = probeClient,
        maxMs: Long = WARP_PROBE_MAX_MS,
        onError: (Throwable) -> Unit = {},
    ): Double {
        val factory = tv.vega.tv.player.RangeFallbackDataSource.Factory(mediaFactory(client))
        val started = System.nanoTime()
        fun remainingMs(): Long =
            ((started + maxMs.coerceAtLeast(1L) * 1_000_000L - System.nanoTime()) / 1_000_000L)
                .coerceAtLeast(0L)
        fun bytesFrom(url: String): Double {
            val left = remainingMs()
            if (left <= 0L) return 0.0
            val source = factory.createDataSource()
            return try {
                source.open(
                    DataSpec(Uri.parse(url)).buildUpon()
                        .setPosition(0)
                        .setLength(WARP_PROBE_BYTES)
                        .build(),
                )
                measureSource(source, left, onError)
            } catch (t: Throwable) {
                onError(t)
                runCatching { source.close() }
                0.0
            }
        }
        if (!isHlsUrl(link)) return bytesFrom(link)
        var url = link
        repeat(3) {
            if (remainingMs() <= 0L) return 0.0
            val playlist = runCatching {
                val source = factory.createDataSource()
                try {
                    source.open(DataSpec(Uri.parse(url)))
                    val bytes = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8 * 1024)
                    while (bytes.size() < WARP_PLAYLIST_MAX_BYTES && remainingMs() > 0L) {
                        val n = source.read(buf, 0, minOf(buf.size.toLong(), WARP_PLAYLIST_MAX_BYTES - bytes.size()).toInt())
                        if (n <= 0) break
                        bytes.write(buf, 0, n)
                    }
                    bytes.toByteArray().toString(Charsets.UTF_8)
                } finally {
                    runCatching { source.close() }
                }
            }.onFailure(onError).getOrNull() ?: return 0.0
            val next = nextHlsProbeTarget(url, playlist) ?: return 0.0
            url = next.url
            if (!next.playlist) return bytesFrom(url)
        }
        return 0.0
    }
    // A progressive video starts on one proven request and is handed to
    // ordered 1->8 MB chunks only after a second range request has also
    // delivered. Chunks normally use separate HTTP/1.1 sockets; when the
    // server refuses those, the shared HTTP/2 client is tried because it
    // multiplexes onto the connection that is already playing. It sits
    // *below* the Matroska wrapper so the cue/header probes above stay
    // single-request; HLS/DASH requests (playlists, keys, segments) pass
    // untouched because they never carry both flags the source requires, and
    // a side-loaded subtitle carries only FLAG_ALLOW_GZIP.
    val bufferSignals = remember { BufferSignals() }
    val parallelHttp = remember {
        ParallelRangeDataSource.Factory(
            headerHttp,
            rangeChunkHttp,
            bufferSignals,
            releaseSockets,
        )
    }
    // Matroska files whose Cues are reachable only through a chained SeekHead
    // make Media3 report the stream as unseekable, and every seek then restarts
    // playback at 0:00. This wrapper rewrites that one SeekEntry in flight;
    // HLS/MP4 and every non-Matroska source pass through untouched.
    // `treatAsMatroska` is set from the provider's declared type before prepare.
    val matroskaHttp = remember { MatroskaCueDataSource.Factory(parallelHttp) }
    // Per-stream DRM. Media3 asks this provider once per media item; the map
    // is written immediately before setMediaItem, so a DRM configuration can
    // never leak from one server to the next (or to a clear stream).
    val drmByLink = remember { java.util.concurrent.ConcurrentHashMap<String, tv.vega.tv.data.model.StreamDrm>() }
    val drmProvider = remember {
        DrmSessionManagerProvider { item ->
            drmByLink[item.mediaId]
                ?.createDrmSessionManager(headerHttp)
                ?: DrmSessionManager.DRM_UNSUPPORTED
        }
    }
    // The listener outlives any single composition, so it reaches the UI
    // through this holder rather than through a state it captured. Without the
    // assignment below the listener would fire into a no-op and a 403 would
    // look exactly like a video that never started.
    val showError = remember { mutableStateOf<(String?) -> Unit>({}) }
    LaunchedEffect(Unit) { showError.value = { rawPlayError = it } }
    val player = remember {
        ExoPlayer.Builder(
            ctx,
            // A preferred-decoder init failure falls back to the next decoder
            // instead of failing the stream outright.
            DefaultRenderersFactory(ctx).setEnableDecoderFallback(true),
        )
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(ctx)
                    .setDataSourceFactory(matroskaHttp)
                    // Inline ClearKey / licence-server DRM from newer providers.
                    // A stream with no `drm` object resolves to DRM_UNSUPPORTED
                    // (Media3's no-DRM manager) and is unaffected.
                    .setDrmSessionManagerProvider(drmProvider)
                    // A connection dropped while re-fetching around a seek gets
                    // a few backoff retries before the error card shows.
                    .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(4)),
            )
            .setTrackSelector(trackSelector)
            .setLoadControl(
                // Official-client parity: 8 s minimum, a very long maximum,
                // start at 1.5 s, resume after a rebuffer at 3 s. The byte
                // budget is applied by VegaLoadControl with the same 5 s
                // forward-full rule as the official client, so a high-bitrate
                // film never stops with an empty buffer.
                VegaLoadControl(
                    // 256 KB chunks: at 4K bitrates the 64 KB default churned
                    // thousands of small allocations per minute.
                    DefaultAllocator(true, 256 * 1024),
                    mediaBufferBudgetBytes(ctx).toLong(),
                    bufferSignals,
                ),
            )
            .build()
            .also { p ->
                p.setAudioAttributes(
                    androidx.media3.common.AudioAttributes.Builder()
                        .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                        .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    /* handleAudioFocus = */ true,
                )
                // A TV has no route picker, so a session nobody can hear — box
                // muted at the system level — is indistinguishable from a broken
                // player. Start at full volume; the remote's own volume keys
                // adjust from there.
                p.volume = 1f
                // The screen is kept awake by the activity, but some TV
                // firmwares still put Wi-Fi into power-save between HLS
                // segments. Holding the network wake lock for the duration of
                // playback removes that source of periodic stalls.
                p.setWakeMode(C.WAKE_MODE_NETWORK)
            }
    }
    fun reloadIfPathChanged(link: String) {
        val phase = warpUi?.phase ?: return
        // Playback prepared through a tunnel generation that has since been
        // stopped is dead even when the new verdict is also CONNECTED: reload
        // it, so it starts on the tunnel that is up now (or direct).
        val staleTunnel = preparedWithWarp && preparedTunnelRev != tunnelStoppedRev
        if (warpNeedsPlaybackReload(phase, preparedLink, preparedWithWarp, link, staleTunnel)) {
            Log.i("VegaWarp", "re-preparing on ${if (phase == WarpPhase.CONNECTED) "WARP" else "direct"}")
            // The new prepare starts from the position just watched; an
            // errored player is IDLE and would otherwise lose it.
            val pos = player.currentPosition
            if (pos > 0 &&
                player.playbackState == androidx.media3.common.Player.STATE_IDLE
            ) {
                PlaybackSession.resumePositionMs = pos
            }
            warpReloadRev++
        }
    }
    // The single place a tunnel is torn down during playback: stopping the
    // VPN always invalidates whatever was prepared through it (and its idle
    // sockets). Non-cancellable as one unit: a cancelled assessment must not
    // stop the tunnel without also bumping the generation that marks a
    // tunnel-prepared playback stale (withContext throws on cancellation
    // before code after it would run).
    suspend fun stopTunnelAndInvalidate() {
        // Any teardown supersedes earlier assessments' claim on the tunnel.
        warpAssessmentGen.incrementAndGet()
        withContext(NonCancellable) {
            withContext(Dispatchers.IO) {
                WarpSession.stop()
                evictPlayerPools.run()
            }
            tunnelStoppedRev++
        }
    }
    /**
     * Teardown for an assessment's finally block: only while no newer
     * assessment or teardown has taken over the tunnel.
     */
    suspend fun stopTunnelIfCurrent(gen: Int) {
        if (warpAssessmentGen.get() == gen) stopTunnelAndInvalidate()
    }
    DisposableEffect(Unit) {
        PlaybackSession.playerActive = true
        onDispose {
            PlaybackSession.playerActive = false
            // Player exit is the end of the exclusive playback window; Home's
            // visibility effect is a second safety net if this screen is
            // removed by a route rebuild.
            PlaybackSession.playbackRequested = false
            // The per-video resolver pin is player-scoped: close the tuner
            // first (so a race still in flight cannot re-pin after the clear)
            // and drop its cached answers, so the rest of the app resolves
            // through the configured default again. The TV's own DNS is never
            // touched.
            dnsTuner.close()
            NetClients.adaptiveDns.clear()
            // The VPN is player-scoped: leaving the player always drops it.
            // Pool eviction is quick; backend teardown blocks, so it runs on
            // WarpSession's own worker instead of the main thread. Bumping the
            // generation also stops any winding-down assessment from touching
            // the tunnel.
            warpAssessmentGen.incrementAndGet()
            evictPlayerPools.run()
            WarpSession.stopAsync()
        }
    }
    // Swap provider-authorized headers per stream.
    fun dataSourceWith(headers: Map<String, String>) {
        mediaHeaders.set(headers)
    }
    // Wall-clock, not a coroutine: the listener below is called on the main
    // thread and must not start work of its own.
    var stalledSince by remember { mutableLongStateOf(0L) }
    // Bumped whenever Media3 publishes a new track list. Language tags are
    // often absent until the manifest is parsed, so the Hindi fallback must
    // re-evaluate then, not only when the stream URL is chosen.
    var tracksRev by remember { mutableIntStateOf(0) }
    // Opening-only auto-failover. It must survive the player's Loading state
    // (server retry) and the switch to Success, so it lives at screen scope,
    // keyed to the episode rather than to one stream.
    var autoFailoverAllowed by remember(PlaybackSession.startIndex) {
        mutableStateOf(true)
    }

    /*
     * Playback failures reach the screen here.
     *
     * `PlayerView` handles its own errors: it shows a brief "exo error" toast
     * and, on an unhandled `PlaybackException`, deliberately steps the player
     * to the next item. With exactly one item in the playlist that means it
     * calls `seekToNext()`, which is a no-op, and the screen sits on a black
     * surface with nothing on it. The listener is what turns a decode error, a
     * 403, or an unplayable container into a sentence the user can read.
     */
    DisposableEffect(player) {
        val l = object : androidx.media3.common.Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                // A progressive stream whose server lies about Content-Length —
                // or a CDN that truncates the final fragment — fails at the
                // last byte with "length=…, bytesRead=-1". The episode has
                // played out; replacing the finished picture with a card the
                // viewer cannot act on is noise. Mark the tail failure so the
                // auto-next countdown still fires, and show nothing.
                val d = player.duration
                if (player.playbackState == androidx.media3.common.Player.STATE_ENDED ||
                    (d > 0 && player.currentPosition >= d - 2_000L)
                ) {
                    tailFailed = true
                    return
                }
                // DRM failures and every other media failure get a sentence a
                // viewer can act on. The raw code and cause stay in logcat.
                Log.w("VegaPlayer", "Playback error ${error.errorCodeName}", error)
                lastErrorCode = error.errorCode
                showError.value(playbackErrorMessage(error))
            }

            override fun onMediaItemTransition(
                mediaItem: androidx.media3.common.MediaItem?,
                reason: Int,
            ) {
                // A new film or server starts its own first buffer: the probe
                // must not compete with its startup just because the previous
                // item was ready.
                bufferSignals.playbackReady.set(false)
                bufferSignals.dnsSettled.set(false)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                // Anything that leaves the player buffering for this long while
                // the user is watching is a stall, not a slow network.
                stalledSince = if (playbackState == androidx.media3.common.Player.STATE_BUFFERING) {
                    System.currentTimeMillis()
                } else 0L
                // READY is the point after which auto-failover must stop.
                // Set it directly from the callback rather than polling.
                if (playbackState == androidx.media3.common.Player.STATE_READY) {
                    autoFailoverAllowed = false
                    // The first picture is up; from now on the parallel probe
                    // may run without delaying the start, including during a
                    // later rebuffer where parallel is most useful.
                    bufferSignals.playbackReady.set(true)
                    // Score this video's host through each DNS candidate in the
                    // background. The parallel probe waits (bounded) for the
                    // result, so its first chunk connections use the measured
                    // resolver; the first frame is already playing meanwhile.
                    val currentLink = player.currentMediaItem
                        ?.localConfiguration?.uri?.toString().orEmpty()
                    // Never race the WARP check, nor probe through the tunnel,
                    // for resolver scores: those probes would compete with the
                    // WARP assessment (and the stream host would see two probes
                    // at once). Once WARP is settled off, tuning runs normally.
                    // This listener is created once, so read the current
                    // WARP configuration through the updated State.
                    val warpActive = warpConfiguredNow.value &&
                        (warpForLink != currentLink || warpUi?.phase == WarpPhase.CONNECTED)
                    if (!dnsTune ||
                        currentLink.isBlank() ||
                        currentLink.contains(".m3u8", ignoreCase = true) ||
                        warpActive
                    ) {
                        // No measurement: the parallel probe must not wait.
                        bufferSignals.dnsSettled.set(true)
                    } else {
                        scope.launch(Dispatchers.IO) {
                            try {
                                runCatching {
                                    dnsTuner.tune(currentLink) { client ->
                                        mediaFactory(client).createDataSource()
                                    }
                                }
                            } finally {
                                bufferSignals.dnsSettled.set(true)
                            }
                        }
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) return
                // A stream that produced even a second of video has started:
                // from now on only the viewer may change servers.
                autoFailoverAllowed = false
                // Playback owns the box now; tear down the hidden provider
                // WebView until the next provider call rebuilds it lazily.
                ServiceLocator.providers.js.suspendForPlayback()
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                tracksRev++
            }


        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }

    // Decoder health for the stats overlay. Formats are polled off the tick
    // clock instead (player.videoFormat), so this listener exists for the one
    // number no getter exposes: cumulative dropped frames.
    DisposableEffect(player) {
        val l = object : AnalyticsListener {
            private var lastFormat = ""

            override fun onDroppedVideoFrames(
                eventTime: AnalyticsListener.EventTime,
                droppedFrames: Int,
                elapsedMs: Long,
            ) {
                stats.dropped = droppedFrames
            }

            // The forensic trail for decoder-level failures: when a hardware
            // decoder takes the whole box down on a seek, the TV reboots
            // before any handler runs — but this note was written when the
            // decoder started and survives to the next launch.
            override fun onVideoInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?,
            ) {
                lastFormat = buildString {
                    append(format.sampleMimeType ?: "?")
                    append(' ').append(format.width).append('x').append(format.height)
                    format.frameRate?.takeIf { it > 0f }?.let { append(" @").append(it.toInt()).append("fps") }
                    format.bitrate?.takeIf { it > 0 }?.let { append(' ').append(it / 1_000_000).append(" Mbps") }
                    if (format.colorInfo != null) append(" hdr")
                }
            }

            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializationDurationMs: Long,
            ) {
                noteDecoder(decoderName)
            }

            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                noteDecoder(decoderName)
            }

            private fun noteDecoder(decoderName: String) {
                DiagLog.notePlayback(ctx, "decoder=$decoderName\nformat=$lastFormat")
            }
        }
        player.addAnalyticsListener(l)
        onDispose { player.removeAnalyticsListener(l) }
    }

    /*
     * D-pad, handled where the keys actually arrive.
     *
     * A Compose overlay is the only focusable thing on this screen most of the
     * time, and the `PlayerView` underneath gets hardware keys only while it
     * holds Android focus. Wiring OK/LEFT/RIGHT here means the remote works
     * whether the surface, the overlay, or nothing at all has focus.
     *
     * The split matters as much as the handling: while a button holds focus the
     * arrows must move between buttons, not step the play head, so every branch
     * returns false and lets Compose navigate. When the controls are hidden —
     * or the scrubber is the thing focused — the arrows belong to playback.
     */
    /**
     * The honest overlay for a source ExoPlayer cannot seek: a live edge, a
     * stream still preparing, or a file whose index is unusable. Without this
     * a seek on an unseekable item silently restarts playback at 0:00.
     */
    fun showSeekBlocked() {
        // Before the timeline exists there is nothing to seek, but saying
        // "unavailable" while the first frame is still loading would be wrong.
        if (player.playbackState != androidx.media3.common.Player.STATE_READY) return
        seekOsd = SeekOsd(
            direction = 0,
            targetMs = player.currentPosition.coerceAtLeast(0L),
            stepMs = 0,
            blocked = true,
            live = player.isCurrentMediaItemLive,
        )
        lastInteraction = System.currentTimeMillis()
    }

    DisposableEffect(
        player, hasMedia, resolveError, playError, nextError,
        menuOpen, showUI, controlFocused, scrubberFocused,
    ) {
        fun playing() = player.playbackState != androidx.media3.common.Player.STATE_IDLE

        fun seekBy(ms: Long, clampMs: Long = 10 * 60_000L): Boolean {
            if (!playing()) return false
            // ExoPlayer answers a seek on an unseekable item by restarting at
            // 0:00. That is the entire "seek is broken" symptom on index-less
            // MKVs and live edges, so never send the seek at all.
            if (!player.isCurrentMediaItemSeekable) {
                showSeekBlocked()
                return true
            }
            // TV remotes emit repeated key events in bursts. Coalesce them so
            // the decoder performs one seek instead of thrashing on every key.
            // The accumulator lives in `seekCoalescer` (remember-scoped), not
            // in this effect: the effect is re-keyed the moment the UI shows
            // and anything owned by it would be cancelled mid-seek.
            val c = seekCoalescer
            c.pendingMs = (c.pendingMs + ms).coerceIn(-clampMs, clampMs)
            val d = player.duration
            val target = (player.currentPosition + c.pendingMs)
                .coerceIn(0L, if (d > 0) d else Long.MAX_VALUE)
            c.job?.cancel()
            c.job = scope.launch {
                delay(350)
                player.seekTo(target)
                c.pendingMs = 0L
            }
            // The overlay speaks for the seek: the play head itself cannot show
            // a target that has not been reached yet.
            seekOsd = SeekOsd(if (c.pendingMs < 0) -1 else 1, target, c.pendingMs)
            showError.value(null)
            // Seeking is playback, not chrome: bump the auto-hide clock only.
            // Opening the whole control set on every LEFT/RIGHT would cover the
            // picture the viewer is trying to scrub through.
            lastInteraction = System.currentTimeMillis()
            return true
        }

        // The focused scrubber owns LEFT/RIGHT: one press is ±10% of the full
        // duration (accumulated across a burst), the timeline convention of
        // every streaming player. A 10% step of a long film exceeds the 10-
        // minute burst clamp the fixed-step seeks use, hence clampMs = d.
        fun scrubByFraction(fraction: Float): Boolean {
            if (!playing()) return false
            val d = player.duration
            if (d <= 0) return true
            return seekBy((d * fraction).toLong(), clampMs = d)
        }

        val onKey: (Int) -> Boolean = { key ->
            if (resolveError != null || playError != null || nextError != null) {
                // A failure card owns the remote: its Retry / Choose server /
                // Close buttons must receive OK and the D-pad before transport.
                // Without this gate the `else` branch below ate OK as play/pause
                // and the card could only be operated with BACK.
                // MENU does not come through here, so the panel still opens on
                // top of the cards.
                false
            } else when (key) {
                android.view.KeyEvent.KEYCODE_DPAD_CENTER,
                android.view.KeyEvent.KEYCODE_ENTER,
                -> {
                    when {
                        // The auto-next card owns OK while it is up: it has its
                        // own Play now / Cancel buttons, focused and visible
                        // over the ended picture.
                        autoNextLeft != null -> false
                        !showUI -> {
                            // Hidden: the first press only reveals the UI, so
                            // an accidental OK does not pause what is watched.
                            touch()
                            true
                        }
                        menuOpen -> {
                            // Navigating the panel is interaction too: without
                            // this it could auto-hide under the remote's focus.
                            touch()
                            false
                        }
                        // Nothing has resolved yet: the only things that can
                        // take OK are the exit button and the MENU panel.
                        !hasMedia -> false
                        // The timeline owns OK while focused — the same
                        // play/pause a thumb press used to give, on a target a
                        // remote can actually reach.
                        scrubberFocused -> {
                            if (player.isPlaying) player.pause() else player.play()
                            isPlayingNow = !isPlayingNow
                            touch()
                            true
                        }
                        controlFocused -> {
                            // Navigating the chrome is interaction too: without
                            // this the bar auto-hides under the remote's focus.
                            touch()
                            false
                        }
                        else -> {
                            // Controls up, focus not on one of them (nowhere):
                            // OK stays the universal play/pause.
                            if (player.isPlaying) player.pause() else player.play()
                            isPlayingNow = !isPlayingNow
                            touch()
                            true
                        }
                    }
                }

                // Menu open means focus is on the panel, and the overlay card
                // means focus is on its buttons: LEFT/RIGHT are spatial
                // navigation there, not transport.
                android.view.KeyEvent.KEYCODE_DPAD_LEFT ->
                    when {
                        autoNextLeft != null -> false
                        !showUI ->
                            if (hasMedia) seekBy(-SEEK_STEP_MS) || true else { touch(); true }
                        menuOpen -> false
                        scrubberFocused -> scrubByFraction(-0.1f)
                        else -> { touch(); false }
                    }
                android.view.KeyEvent.KEYCODE_DPAD_RIGHT ->
                    when {
                        autoNextLeft != null -> false
                        !showUI ->
                            if (hasMedia) seekBy(SEEK_STEP_MS) || true else { touch(); true }
                        menuOpen -> false
                        scrubberFocused -> scrubByFraction(0.1f)
                        else -> { touch(); false }
                    }
                android.view.KeyEvent.KEYCODE_DPAD_UP,
                android.view.KeyEvent.KEYCODE_DPAD_DOWN,
                -> {
                    // Any D-pad press shows UI if hidden; the auto-next card
                    // keeps its own spatial navigation.
                    if (autoNextLeft != null) {
                        false
                    } else if (!showUI) {
                        touch()
                        true
                    } else {
                        touch()
                        false // Let normal navigation happen
                    }
                }
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY,
                android.view.KeyEvent.KEYCODE_MEDIA_PAUSE,
                -> {
                    if (!playing()) false
                    else {
                        if (player.isPlaying) player.pause() else player.play()
                        isPlayingNow = !isPlayingNow
                        touch()
                        true
                    }
                }
                android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                android.view.KeyEvent.KEYCODE_MEDIA_REWIND,
                -> {
                    val dir = if (key == android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) 1L else -1L
                    seekBy(dir * 60_000L)
                }
                // The transport keys on a TV remote. The player screen is the
                // only place that knows what "next" means, so they are handled
                // here rather than left to the system's default no-op.
                android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    if (PlaybackSession.startIndex + 1 < PlaybackSession.episodes.size) {
                        vm.next()
                        true
                    } else false
                }
                android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    if (playing()) {
                        // Standard media convention: past the first few seconds
                        // this restarts the current item; at its very start
                        // (the just-started case) it steps back when there is a
                        // predecessor, and stays a plain restart on the first.
                        if (player.currentPosition > 5_000 ||
                            PlaybackSession.startIndex <= 0 ||
                            PlaybackSession.episodes.isEmpty()
                        ) {
                            player.seekTo(0)
                        } else {
                            vm.prev()
                        }
                        touch()
                        true
                    } else false
                }
                android.view.KeyEvent.KEYCODE_MEDIA_STOP -> {
                    onBack()
                    true
                }
                // INFO toggles the stats overlay, VLC's info pane.
                android.view.KeyEvent.KEYCODE_INFO -> {
                    statsOpen = !statsOpen
                    true
                }
                else -> false
            }
        }
        PlayerKeyBus.onKey = onKey
        onDispose {
            // Deliberately NOT cancelling a queued seek here: this effect
            // re-keys when the UI appears, and the seek started by the very
            // keypress that revealed the UI must still land.
            if (PlayerKeyBus.onKey === onKey) PlayerKeyBus.onKey = null
        }
    }

    DisposableEffect(resolveError, resolving) {
        PlayerKeyBus.onBack = {
            when {
                playError != null || nextError != null || resolveError != null -> {
                    // The failure card's own Back leaves the player; the remote's
                    // BACK must do the same instead of only hiding the chrome.
                    onBack()
                    true
                }
                menuOpen -> {
                    menuOpen = false
                    touch()
                    true
                }
                // Nothing has resolved yet: there is no picture to protect and
                // no control set worth hiding, so BACK is a plain cancel.
                resolving -> {
                    onBack()
                    true
                }
                autoNextLeft != null -> {
                    autoNextDismissed = true
                    autoNextLeft = null
                    true
                }
                showUI -> {
                    // First BACK puts the controls away; a second one exits.
                    // Leaving playback on the first press made BACK feel like
                    // the chrome was blocking the way out.
                    showUI = false
                    focusManager.clearFocus()
                    true
                }
                else -> {
                    // Chrome already hidden: BACK means leave playback.
                    onBack()
                    true
                }
            }
        }
        PlayerKeyBus.onMenu = {
            if (menuOpen) {
                menuOpen = false
                touch()
            } else {
                menuTab = 0
                menuOpen = true
                touch()
            }
        }
        onDispose {
            PlayerKeyBus.onBack = null
            PlayerKeyBus.onMenu = null
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            // Final progress flush (same 5s rule as periodic save). A local file
            // has no episode and must not resolve the write against whatever the
            // last streamed show happened to leave in `pendingLink`.
            val pos = player.currentPosition
            val dur = player.duration.coerceAtLeast(0)
            if (pos > 5000 && dur > 0) saveProgressSync(pos, dur)
            seekCoalescer.job?.cancel()
            runCatching { player.release() }
            PlayerKeyBus.onBack = null
            PlayerKeyBus.onMenu = null
        }
    }

    // The seek overlay expires on its own; a coroutine keyed to the *current*
    // overlay means a seek fired mid-expiry still clears exactly once.
    LaunchedEffect(seekOsd) {
        if (seekOsd != null) {
            delay(1100)
            if (seekOsd != null) seekOsd = null
        }
    }

    // One clock for the chrome: position, duration, buffered amount, and the
    // 10s progress save. 200ms keeps the scrubber from visibly stepping while
    // staying far below one frame of a remote's repeat rate. While nothing on
    // screen reads the values — chrome and stats both hidden — the state writes
    // (and the stats rebuild behind them) are skipped, so a full-screen movie
    // costs the decoder, not the UI thread; the resume checkpoint still ticks.
    LaunchedEffect(Unit) {
        var lastSave = 0L
        while (isActive) {
            delay(UI_TICK_MS)
            if (showUI || menuOpen || statsOpen) {
                clock.positionMs = player.currentPosition.coerceAtLeast(0L)
                val d = player.duration
                if (d > 0) clock.durationMs = d
                clock.bufferedMs = player.bufferedPosition
                speedNow = player.playbackParameters.speed
                // Stats values are polled only while the panel is up. They are
                // read solely by StatsOverlay; polling them for a merely
                // visible chrome would keep writing state nothing displays.
                if (statsOpen) {
                    val vf = player.videoFormat
                    stats.video = vf?.let { f ->
                        buildString {
                            if (f.width > 0 && f.height > 0) append("${f.width}×${f.height}")
                            if (f.frameRate > 0f) {
                                if (isNotEmpty()) append(" · ")
                                append("${f.frameRate.toInt()} fps")
                            }
                            f.sampleMimeType?.let {
                                if (isNotEmpty()) append(" · ")
                                append(it.substringAfter('/'))
                            }
                            if (f.bitrate > 0) {
                                if (isNotEmpty()) append(" · ")
                                append("${f.bitrate / 1000} kbps")
                            }
                        }
                    }.orEmpty()
                    val af = player.audioFormat
                    stats.audio = af?.let { f ->
                        buildString {
                            f.sampleMimeType?.let { append(it.substringAfter('/')) }
                            if (f.channelCount > 0) {
                                if (isNotEmpty()) append(" · ")
                                append("${f.channelCount}ch")
                            }
                            if (f.sampleRate > 0) {
                                if (isNotEmpty()) append(" · ")
                                append("${f.sampleRate / 1000} kHz")
                            }
                            if (f.bitrate > 0) {
                                if (isNotEmpty()) append(" · ")
                                append("${f.bitrate / 1000} kbps")
                            }
                        }
                    }.orEmpty()
                    stats.source = tv.vega.tv.player.ParallelRangeDataSource.diagnostics()
                }
            }
            isPlayingNow = player.isPlaying
            // Continue Watching can enter with no rebuilt episode list; the
            // pending link is still a streamed title, so its checkpoint must
            // keep ticking. (The final onDispose flush alone lost hours of
            // progress if the app was killed mid-film.)
            val streaming = PlaybackSession.episodes.isNotEmpty() ||
                PlaybackSession.pendingLink.isNotBlank()
            val pos = player.currentPosition
            val d = player.duration
            if (streaming && pos - lastSave > 10_000 && d > 0) {
                lastSave = pos
                saveProgress(pos, d)
            }
        }
    }

    // Selecting the server that is already playing (common after the failure
    // card sends the viewer to the list) must reload it too. Changing
    // `selectedIndex` back to the same value would otherwise recompose to an
    // identical link and do nothing at all.
    var mediaRev by remember { mutableIntStateOf(0) }

    // Many Indian providers leave the audio track language as "und"
    // and only label it "Hindi". Preferred-language matching cannot
    // see that, so after the first real track list arrives, pick the
    // Hindi-labelled track explicitly. Runs once per stream; a later
    // manual MENU -> Audio choice is never overridden.
    var audioAppliedFor by remember { mutableStateOf("") }
    LaunchedEffect(sel?.link, tracksRev, audioLanguage) {
        val cur = sel ?: return@LaunchedEffect
        if (audioAppliedFor == cur.link) return@LaunchedEffect
        // Supported groups only: DefaultTrackSelector already keeps tracks the
        // device cannot decode out of the selection, and forcing an override
        // onto one turns a playable film into an audio-init failure.
        val groups = player.currentTracks.groups.filter {
            it.type == C.TRACK_TYPE_AUDIO && it.isSupported
        }
        if (groups.isEmpty()) return@LaunchedEffect
        val selectedIsPreferred = groups.any { g ->
            g.isSelected && (0 until g.length).any { i ->
                g.isTrackSupported(i) && audioTrackMatches(g.getTrackFormat(i), audioLanguage)
            }
        }
        val preferred = groups.firstNotNullOfOrNull { g ->
            (0 until g.length).firstOrNull { i ->
                g.isTrackSupported(i) && audioTrackMatches(g.getTrackFormat(i), audioLanguage)
            }?.let { i -> g to i }
        }
        audioAppliedFor = cur.link
        var params = trackSelector.buildUponParameters()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
        if (!selectedIsPreferred && preferred != null) {
            params = params.setOverrideForType(
                TrackSelectionOverride(preferred.first.mediaTrackGroup, preferred.second),
            )
        }
        trackSelector.parameters = params.build()
    }

    // Automatic server failover is an opening-only convenience. It is
    // allowed while the chosen stream has never reached READY; once
    // playback has actually started (or the viewer picked a server),
    // an error must show the card instead of silently jumping to
    // another server. That prevents a slow/buffering server from being
    // abandoned mid-film without the viewer's consent.
    var failedLinks by remember(PlaybackSession.startIndex) {
        mutableStateOf(emptySet<String>())
    }
    var failoverLabel by remember { mutableStateOf<String?>(null) }

    // Re-evaluate a pending error when the WARP verdict or the path used by
    // the last prepare changes, without restarting for every phase tweak.
    val errorPathKey = listOf(
        warpForLink == sel?.link, warpUi?.phase, preparedLink, preparedWithWarp,
        preparedRev, warpReloadRev, preparedTunnelRev,
    )
    LaunchedEffect(rawPlayError, sel?.link, errorPathKey) {
        val reason = rawPlayError ?: return@LaunchedEffect
        val cur = sel ?: return@LaunchedEffect
        // A tunnel that was revoked or dropped behind the player's back
        // (another VPN took over, the system stopped it) leaves the verdict
        // stale: the badge would keep claiming "connected" while every request
        // on that dead path fails. Re-assess once so WARP can reconnect (the
        // retry runs automatically when it was this link's tunnel) or settle
        // on direct; the error below is re-evaluated when that verdict lands.
        if (warpTunnelDropped(warpConfigured, warpForLink, cur.link, warpUi?.phase, WarpSession.isUp)) {
            warpForLink = null
            warpUi = null
            warpRetry++
            return@LaunchedEffect
        }
        // While WARP is deciding, or after it won but playback has not been
        // re-prepared through the tunnel, an error belongs to the broken
        // direct path: never fail over away from the stream WARP is fixing.
        val holdForWarp = shouldHoldFailover(
            warpConfigured = warpConfigured,
            verdictForLink = warpForLink,
            link = cur.link,
            preparedAtRev = preparedRev,
            reloadRev = warpReloadRev,
        )
        if (holdForWarp) return@LaunchedEffect
        // The media id, not `sel`, is what actually failed: an error
        // can arrive in the same frame as a failover recomposition.
        val currentLink = player.currentMediaItem?.mediaId
            ?.takeIf { it.isNotBlank() }
            ?: cur.link
        val failed = failedLinks + currentLink
        failedLinks = failed
        // A hard HTTP refusal (403/404/410) usually means the signed URL or
        // token expired, and a fresh provider resolve is exactly what an app
        // relaunch does. Do it once automatically, even after playback
        // started: the stream is dead, not merely slow. The second failure
        // stays visible for the viewer.
        val reloadable =
            lastErrorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
                lastErrorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
        if (!autoReloaded && reloadable) {
            autoReloaded = true
            val pos = player.currentPosition
            if (pos > 0) PlaybackSession.resumePositionMs = pos
            playError = null
            rawPlayError = null
            // Keep the dead links: the reload resolves fresh URLs and the
            // identity that just refused must not win the new pick, but a
            // hard HTTP refusal is a dead link, not a slow server, so
            // failover stays eligible if the retry fails too.
            failedLinks = failed
            PlaybackSession.preferredStreamKey = ""
            autoFailoverAllowed = true
            failoverLabel = "Refreshing stream…"
            vm.load()
            touch()
            return@LaunchedEffect
        }
        if (!autoFailoverAllowed) {
            // Playback had already started (or the viewer chose this
            // server): stop here and make the choice explicit.
            failoverLabel = null
            playError = reason
            showUI = true
            touch()
            return@LaunchedEffect
        }
        val currentIndex = streams.indexOfFirst { it.link == currentLink }
            .takeIf { it >= 0 } ?: vm.selectedIndex
        // Never retry the same URL automatically: the player already
        // exhausted its internal retries before reporting the error.
        val next = streams.indices
            .map { (currentIndex + it + 1) % streams.size }
            .firstOrNull { i ->
                val candidate = streams[i]
                candidate.link.isNotBlank() &&
                    candidate.link != currentLink &&
                    candidate.link !in failed &&
                    candidate.drmUnsupportedReason() == null
            }
        if (next == null) {
            failoverLabel = null
            playError = reason
            showUI = true
            touch()
        } else {
            // A failed ExoPlayer source is already IDLE, which is the
            // one case where the media effect uses the session resume
            // value instead of the live position. Capture it first.
            val pos = player.currentPosition
            if (pos > 0) PlaybackSession.resumePositionMs = pos
            failoverLabel = "Trying another server…"
            rawPlayError = null
            vm.selectFailover(next)
            touch()
        }
    }

    LaunchedEffect(sel?.link) {
        while (failoverLabel != null &&
            player.playbackState != androidx.media3.common.Player.STATE_READY &&
            player.playbackState != androidx.media3.common.Player.STATE_ENDED &&
            playError == null
        ) {
            delay(200)
        }
        failoverLabel = null
    }

    // Remember which labelled server/quality is actually on screen.
    // History stores the label pair rather than the URL because links
    // rotate between resolves; the next resume uses it to start on the
    // same server instead of silently jumping to the best one.
    LaunchedEffect(sel?.link) {
        val cur = sel ?: return@LaunchedEffect
        PlaybackSession.playingStreamKey = cur.identityKey()
    }

    // A reloaded source that keeps playing earns every server back:
    // a transient CDN error hours into a film must not permanently
    // poison the list for the rest of the episode.
    LaunchedEffect(sel?.link, isPlayingNow) {
        val cur = sel ?: return@LaunchedEffect
        if (!isPlayingNow) return@LaunchedEffect
        delay(60_000)
        if (player.currentMediaItem?.mediaId == cur.link) failedLinks = emptySet()
    }

    // External-player setting (mirrors web useExternalPlayer).
    LaunchedEffect(sel?.link) {
        val cur = sel ?: return@LaunchedEffect
        val ext = ServiceLocator.settings.useExternalPlayer.first()
        // An external player receives only a URL: inline ClearKey and licence
        // endpoints cannot travel with it, so DRM streams stay in the app.
        if (ext && cur.link.isNotBlank() && cur.drm == null) {
            openExternal(ctx, cur)
            onBack()
        }
    }

    var vpnResult by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    val vpnConsent = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        vpnResult?.complete(result.resultCode == Activity.RESULT_OK)
    }
    // Rebuild key bumps when external subs are added (position kept).
    var subsRev by remember(sel?.link) { mutableStateOf(PlaybackSession.subsRevision) }
    // Two provider servers can legally expose the same URL with
    // different cookies/referer/token headers. Key on headers too, or
    // switching servers appears to do nothing and keeps the old auth.
    LaunchedEffect(sel?.link, sel?.headers, subsRev, mediaRev, warpReloadRev) {
        val cur = sel ?: return@LaunchedEffect
        if (cur.link.isBlank()) return@LaunchedEffect
        // Never hand an unplayable DRM configuration to ExoPlayer: a raw
        // ERROR_CODE_DRM_SCHEME_UNSUPPORTED card is what made DRM-only live
        // channels look like a player crash. The card above offers the server
        // list, and a clear mirror (if any) is one press away.
        cur.drmUnsupportedReason()?.let { reason ->
            PlaybackSession.resumePositionMs = 0L
            playError = reason
            showUI = true
            touch()
            return@LaunchedEffect
        }
        // An already-prepared item for another link (server switch, next
        // episode) is replaced immediately: the viewer must never watch the
        // old stream keep playing while WARP decides for the new one. If the
        // new link needs WARP, its verdict re-prepares it through the tunnel.
        val replacingOther = preparedLink != null && preparedLink != cur.link
        // This prepare supersedes errors and the stall of any earlier path.
        // Clearing before the wait matters: the previous path's stall clock
        // must stop now, not when the wait ends, or the slow-server retry
        // would cancel the very assessment playback is waiting for.
        rawPlayError = null
        lastErrorCode = 0
        stalledSince = 0L
        bufferingFor = 0L
        if (warpConfigured && !replacingOther) {
            // A stream that is slow or blocked direct must not be prepared on
            // the direct path before WARP has had its say: let the assessment
            // run first, but never wait longer than the bounded head start
            // (the VPN consent dialog ends it immediately). If the verdict
            // arrives later, warpReloadRev re-prepares on the chosen path.
            awaitVerdictLink = cur.link
            val decided = withTimeoutOrNull(WARP_PLAYBACK_HEAD_START_MS) {
                snapshotFlow {
                    !warpConfigured ||
                        warpForLink == cur.link ||
                        warpConsentFor == cur.link
                }.first { it }
            }
            if (decided == null) {
                Log.i("VegaWarp", "verdict still pending; starting direct meanwhile")
            }
        }
        // Reached only when the wait ended on its own: a cancelled run leaves
        // the value to the run that replaced it.
        if (awaitVerdictLink == cur.link) awaitVerdictLink = null
        runCatching {
            dataSourceWith(cur.headers)
            // The wrapper probes only what the provider declares as Matroska
            // (or a URL that plainly names an .mkv). HLS and MP4 keep the
            // direct, zero-overhead data path.
            matroskaHttp.treatAsMatroska = cur.type.contains("mkv", ignoreCase = true)
            drmByLink.clear()
            cur.drm?.let { drmByLink[cur.link] = it }
            val keep = if (player.playbackState == androidx.media3.common.Player.STATE_IDLE) {
                PlaybackSession.resumePositionMs.also { PlaybackSession.resumePositionMs = 0L }
            } else player.currentPosition
            val subs = cur.subtitles.mapNotNull { t ->
                if (t.uri.isBlank()) null else MediaItem.SubtitleConfiguration.Builder(t.uri.toUri())
                    .setMimeType(mimeOf(t.uri, t.type))
                    .setLanguage(t.language.ifBlank { "und" })
                    .setLabel(t.title.ifBlank { t.language })
                    .build()
            } + PlaybackSession.externalSubs.map { e ->
                MediaItem.SubtitleConfiguration.Builder(e.uri.toUri())
                    .setMimeType(e.mime)
                    .setLanguage(e.lang)
                    .setLabel(e.label.ifBlank { e.lang })
                    .build()
            }
            val item = MediaItem.Builder().setUri(cur.link)
                // Lets auto-next prove the ENDED it sees belongs to the
                // link that is still loaded, not to the player that is
                // being replaced.
                .setMediaId(cur.link)
                .setSubtitleConfigurations(subs).build()
            // The Stats overlay is per media item: a previous film's fallback
            // reason must never be shown against this one.
            tv.vega.tv.player.ParallelRangeDataSource.resetDiagnostics()
            preparedLink = cur.link
            preparedWithWarp = WarpSession.isUp
            preparedRev = warpReloadRev
            // The tunnel generation this prepare is bound to (only compared
            // when it was actually prepared through a tunnel).
            preparedTunnelRev = tunnelStoppedRev
            player.setMediaItem(item)
            player.prepare()
            // Fresh slow-buffer clock for the path that is taking over: a
            // stall on the previous path must not count against this one.
            stalledSince = System.currentTimeMillis()
            bufferingFor = 0L
            // The stream is selected: tear down the provider WebView
            // now rather than waiting for the first isPlaying tick, so
            // its JS/network work cannot compete with the first
            // seconds of decoding.
            ServiceLocator.providers.js.suspendForPlayback()
            if (keep > 5000) player.seekTo(keep)
            player.play()
        }.onFailure {
            preparedLink = null
            preparedWithWarp = false
            // A prepare that throws produces no player error to react to.
            // Keep the revisions in step (so failover is not held for a
            // rebuild that already happened) and hand the failure to the
            // error effect: next server on first open, card otherwise.
            preparedRev = warpReloadRev
            rawPlayError = "The video could not start on this server. Choose another server."
        }
    }

    // A stall past the point where the user has watch a spinner of TV
    // static is a slow server, and saying so is the only way they learn
    // there is another one to try. The clock restarts whenever playback is
    // prepared for a new path (initial start, WARP taking over), and this
    // loop follows the clock rather than being keyed on it: re-keying on
    // every state flip would leave the previous clock's value behind as the
    // new effect's first event, so a fresh 0 s rebuffer could still read
    // "slow" for one frame (or one composition, if the state left and
    // returned before it ran).
    LaunchedEffect(sel?.link) {
        while (true) {
            val started = stalledSince
            if (started == 0L) {
                bufferingFor = 0L
                snapshotFlow { stalledSince }.first { it != 0L }
            } else {
                bufferingFor = ((System.currentTimeMillis() - started) / 1000L).coerceAtLeast(0L)
                if (stalledSince != started) continue
                delay(1000)
            }
        }
    }

    // Pixeldrain throttles once its free per-IP quota is spent, and a throttled
    // stream stalls instead of erroring, so the HTTP-error failover never fires.
    // A slow stall on Pixeldrain is that quota talking: remember it (the next
    // resolve stops preferring Pixeldrain) and move to the best other mirror,
    // keeping the position.
    val pixeldrainWarpHold = shouldHoldFailover(
        warpConfigured = warpConfigured,
        verdictForLink = warpForLink,
        link = sel?.link.orEmpty(),
        preparedAtRev = preparedRev,
        reloadRev = warpReloadRev,
    )
    LaunchedEffect(bufferingSlow, sel?.link, pixeldrainWarpHold) {
        if (!bufferingSlow) return@LaunchedEffect
        val cur = sel ?: return@LaunchedEffect
        if (!isPixeldrain(cur)) return@LaunchedEffect
        // While WARP is still deciding, or after it won but playback has not
        // been re-prepared through the tunnel yet, a slow first buffer is the
        // throttled direct path talking. Do not abandon the link WARP exists
        // to rescue: when the verdict settles (or the tunnel prepare lands)
        // this key flips and the effect runs again if the stall is still real.
        if (pixeldrainWarpHold) return@LaunchedEffect
        PlaybackSession.pixeldrainThrottledAt = System.currentTimeMillis()
        val next = streams.indices.firstOrNull { i ->
            val c = streams[i]
            i != vm.selectedIndex && c.link.isNotBlank() &&
                !isPixeldrain(c) && c.drmUnsupportedReason() == null
        } ?: return@LaunchedEffect
        val pos = player.currentPosition
        if (pos > 0) PlaybackSession.resumePositionMs = pos
        playError = null
        rawPlayError = null
        failoverLabel = "Pixeldrain is throttled — switching server…"
        vm.selectFailover(next)
    }

    // Turning auto WARP off (or losing the link) must not leave a tunnel up.
    LaunchedEffect(warpConfigured, sel?.link) {
        if (!warpConfigured || sel == null || sel.link.isBlank()) {
            stopTunnelAndInvalidate()
            warpUi = null
            warpForLink = null
            warpConsentFor = null
            // Playback prepared through a tunnel that is now gone must be
            // rebuilt on the direct path.
            if (preparedWithWarp) warpReloadRev++
        }
    }

    // A VPN revoked while the app was in the background (system settings,
    // another VPN app taking over) can bring the viewer back to a player whose
    // badge still claims "connected". Check once per resume instead of
    // polling: if the tunnel is gone, re-assess so badge and playback recover.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val cur = sel ?: return@LifecycleEventEffect
        if (warpTunnelDropped(warpConfigured, warpForLink, cur.link, warpUi?.phase, WarpSession.isUp)) {
            warpForLink = null
            warpUi = null
            warpRetry++
        }
    }

    // A real stall past the slow-server threshold is grounds to look again,
    // once per link: the first look may have landed before the network
    // settled, or WARP may have been denied or failed. Only a settled verdict
    // is re-run: cancelling an assessment that is still measuring, waiting for
    // consent, or probing would throw that work away and start it over. A
    // connected tunnel is never torn down by a stall. OK/tap on the badge
    // retries a failed attempt too.
    LaunchedEffect(bufferingSlow, sel?.link, warpConfigured, warpUi?.phase) {
        if (!bufferingSlow || !warpConfigured || warpSlowRetried) return@LaunchedEffect
        val cur = sel ?: return@LaunchedEffect
        if (cur.link.isBlank()) return@LaunchedEffect
        // A connected tunnel revoked in the foreground (another VPN took over,
        // the system stopped ours) surfaces as a stall when no socket errors
        // yet: re-assess instead of trusting the dead verdict forever. A
        // tunnel that is still up is never torn down by a stall.
        if (warpTunnelDropped(warpConfigured, warpForLink, cur.link, warpUi?.phase, WarpSession.isUp)) {
            warpForLink = null
            warpUi = null
            warpRetry++
            return@LaunchedEffect
        }
        // Keyed on the phase too: a stall that starts while the first
        // assessment is still measuring is retried once as soon as it settles
        // (without a verdict, missed, or denied); the one retry per link is
        // spent only here, never by a reconnect that preceded the stall.
        if (!shouldRetryWarpOnStall(warpUi?.phase)) return@LaunchedEffect
        warpSlowRetried = true
        warpForLink = null
        warpRetry++
    }

    // WARP is a fallback for one situation only: no DNS resolver measured a
    // fast direct path. The check stops at the first fast resolver, and the
    // tunnel is raised only after every measured resolver was slow, proved to
    // carry the stream, and proved faster than the best direct path. Playback
    // waits for this verdict for at most WARP_PLAYBACK_HEAD_START_MS, then
    // starts direct and is re-prepared once the verdict settles.
    LaunchedEffect(sel?.link, warpConfigured, warpRetry) {
        val cur = sel ?: return@LaunchedEffect
        if (cur.link.isBlank() || !warpConfigured) return@LaunchedEffect
        // DRM the app cannot play is shown as an error card by the playback
        // effect: never sweep resolvers, ask for VPN consent, or leave a
        // previous link's tunnel running for it. warpForLink stays unset so
        // returning to a playable link always starts a fresh assessment.
        if (cur.drmUnsupportedReason() != null) {
            stopTunnelAndInvalidate()
            warpForLink = null
            warpConsentFor = null
            warpUi = WarpUiState(WarpPhase.NOT_NEEDED, "stream not supported")
            return@LaunchedEffect
        }
        if (warpForLink == cur.link) return@LaunchedEffect
        // Lets a blocking resolver sweep abandon promptly when this effect is
        // cancelled (link switch, transport toggle) instead of keeping the
        // probe lock and competing with the new assessment.
        val assessment = kotlinx.coroutines.currentCoroutineContext()
        // A new assessment supersedes any earlier verdict immediately. If
        // this run is cancelled by a quick A -> B -> A switch, the returning
        // link must not still look settled (its tunnel was already dropped)
        // and leave the badge stuck on an in-flight state forever.
        warpForLink = null
        warpConsentFor = null
        warpUi = WarpUiState(WarpPhase.CHECKING, "checking DNS resolvers…")
        // A previous link's tunnel (or a dead one) must be gone before this
        // link is measured or prepared; stopping bumps the tunnel generation
        // so a prepare that raced in through the old tunnel is known stale.
        stopTunnelAndInvalidate()
        // From here until the loop's own teardown, this assessment owns the
        // tunnel: a cancelled run may only stop it while this id is current.
        var myGen = warpAssessmentGen.get()
        dataSourceWith(cur.headers)
        // Once one resolver proves the stream is fast, WARP is ruled out:
        // stop measuring instead of probing the remaining resolvers too.
        val speeds = withContext(Dispatchers.IO) {
            dnsTuner.measureResolvers(
                cur.link,
                stopWhen = { it >= WARP_SLOW_KBPS },
                shouldStop = { !assessment.isActive },
            ) { client -> probePath(cur.link, client, WARP_DNS_PROBE_MS) }
        }
        val dnsText = formatDnsSpeeds(speeds)
        val bestDirect = speeds.maxOfOrNull { it.second }?.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
        if (!shouldTryWarp(speeds.map { it.second })) {
            warpUi = WarpUiState(WarpPhase.NOT_NEEDED, "direct is fast · $dnsText")
            Log.i("VegaWarp", "not needed: $dnsText")
            DiagLog.noteWarp(ctx, "not needed\ndns: $dnsText")
            warpForLink = cur.link
            reloadIfPathChanged(cur.link)
            return@LaunchedEffect
        }
        // Slow on every resolver: ask for VPN consent, bring WARP up, then
        // prove it end to end before trusting it.
        val intent = WarpSession.consentIntent(ctx)
        if (intent != null) {
            warpConsentFor = cur.link
            warpUi = WarpUiState(WarpPhase.CONNECTING, "waiting for VPN permission…")
            val deferred = CompletableDeferred<Boolean>()
            vpnResult = deferred
            val launched = runCatching { vpnConsent.launch(intent) }.isSuccess
            val granted = try {
                launched && withTimeoutOrNull(180_000L) { deferred.await() } == true
            } finally {
                vpnResult = null
                warpConsentFor = null
            }
            if (!granted) {
                warpUi = WarpUiState(WarpPhase.NOT_CONNECTED, "VPN permission not granted — tap / OK to retry")
                Log.i("VegaWarp", "consent not granted (launched=$launched)")
                DiagLog.noteWarp(ctx, "slow everywhere: $dnsText\nconsent not granted (launched=$launched)")
                warpForLink = cur.link
                reloadIfPathChanged(cur.link)
                return@LaunchedEffect
            }
        }
        warpUi = WarpUiState(WarpPhase.CONNECTING, "direct is slow · $dnsText")
        // One-line exception summary for the badge/diagnostics, e.g.
        // "ConnectException: Failed to connect ..." trimmed to 64 chars.
        fun brief(t: Throwable?): String {
            if (t == null) return ""
            val root = generateSequence(t) { it.cause }.last()
            val text = root.message?.takeIf { it.isNotBlank() }
            val name = root.javaClass.simpleName.ifBlank { root.javaClass.name.substringAfterLast('.') }
            return (if (text != null) "$name: $text" else name)
                .replace('\n', ' ').replace('\r', ' ').trim().take(64)
        }
        var keep = false
        var chosen: WarpEndpoint? = null
        var attempts = 0
        var verifiedCount = 0
        var probes = 0
        var trace: String? = null
        var traceError: String? = null
        var warpKbps = 0.0
        var probeError: String? = null
        var failureWhy: String? = null
        var startErrors = ""
        var triedLabels = ""
        val rejections = ArrayList<String>()
        try {
            val meta = WarpMeta.decode(warpMetaRaw)
            val keys = WarpSession.handshakeKeys(warpIni)
            val persisted = WarpSession.persistedEndpoint(warpIni)
            val plan = warpCandidatePlan(meta, persisted)
            // A WireGuard handshake preflight finds edges that are reachable
            // on this network right now. The registered hostname names one
            // fixed anycast edge; if that edge (or UDP 2408) is filtered, a
            // tunnel started against it comes "up" with no data path.
            val preflight = if (keys != null) {
                warpUi = WarpUiState(WarpPhase.CONNECTING, "finding a reachable WARP edge.")
                withContext(Dispatchers.IO) {
                    runCatching { WarpPreflight.findVerified(meta, persisted, keys) }
                        .getOrElse { err ->
                            Log.w("VegaWarp", "preflight failed", err)
                            WarpPreflight.Result(emptyList(), 0, brief(err))
                        }
                }
            } else {
                WarpPreflight.Result(emptyList(), 0, "profile keys unreadable")
            }
            verifiedCount = preflight.verified.size
            probes = preflight.attempts
            Log.i(
                "VegaWarp",
                "preflight: $verifiedCount verified of $probes: " +
                    preflight.verified.joinToString(", ") { it.label() } +
                    (preflight.failed?.let { " ($it)" } ?: ""),
            )
            val toTry = warpEndpointsToTry(plan, preflight.verified)
            // Each rejected or failed trial tears its tunnel down before
            // continuing (below), so the tunnel is never up between attempts;
            // reaching the next iteration means the previous one cleaned up.
            for ((index, ep) in toTry.withIndex()) {
                ensureActive()
                attempts = index + 1
                triedLabels = if (triedLabels.isBlank()) ep.label() else "$triedLabels, ${ep.label()}"
                warpUi = WarpUiState(
                    WarpPhase.CONNECTING,
                    "trying WARP edge ${ep.label()} ($attempts/${toTry.size}).",
                )
                val startError = withContext(Dispatchers.IO) {
                    runCatching { WarpSession.start(ctx, warpIni, ep.label()) }.exceptionOrNull()
                }
                if (startError != null) {
                    val why = brief(startError)
                    Log.i("VegaWarp", "start failed on ${ep.label()}: $why")
                    startErrors = if (startErrors.isBlank()) "${ep.label()}: $why" else "$startErrors; ${ep.label()}: $why"
                    failureWhy = "could not start $why"
                    // A start failure comes from VpnService consent/state or
                    // the profile itself; another edge would fail the same way.
                    // The finally block tears down whatever the attempt left.
                    break
                }
                // New sockets must be opened through the tunnel before we
                // judge it: pooled direct sockets would otherwise keep
                // carrying playback around the VPN while the probe measured
                // WARP.
                withContext(Dispatchers.IO) { evictPlayerPools.run() }
                // Prove the tunnel carries our traffic and beats the best
                // direct path.
                val traceRun = withContext(Dispatchers.IO) {
                    runCatching { fetchExitTrace() }
                }
                trace = traceRun.getOrNull()
                traceError = traceRun.exceptionOrNull()?.let { brief(it) }
                val warpOff = traceSaysWarpOff(trace)
                probeError = null
                warpKbps = if (warpOff) 0.0 else withContext(Dispatchers.IO) {
                    runCatching {
                        probePath(cur.link, probeClient, onError = { err -> probeError = brief(err) })
                    }.getOrElse { err ->
                        probeError = brief(err)
                        0.0
                    }
                }
                val warpUp = WarpSession.isUp
                val faster = shouldKeepWarp(bestDirect, warpKbps)
                keep = warpKbps > 0.0 && warpUp && !warpOff && faster
                if (keep) {
                    chosen = ep
                    break
                }
                failureWhy = when {
                    !warpUp -> "tunnel went down"
                    warpOff -> "exit node reports warp=off"
                    // Keep the badge short enough that the retry hint is
                    // never ellipsized; the exact exception goes to DiagLog.
                    warpKbps <= 0.0 -> "stream unreachable through WARP"
                    else -> "direct ${bestDirect.toInt()} vs WARP ${warpKbps.toInt()} KB/s"
                }
                Log.i("VegaWarp", "WARP edge ${ep.label()} rejected: $failureWhy")
                rejections.add(
                    "${ep.label()}: $failureWhy" +
                        if (warpKbps <= 0.0 && !warpOff) {
                            " [trace=${trace ?: traceError ?: "none"}; probe=${probeError ?: "none"}]"
                        } else {
                            ""
                        },
                )
                if (index < toTry.lastIndex) {
                    warpUi = WarpUiState(
                        WarpPhase.CONNECTING,
                        "WARP edge ${ep.label()} rejected; trying next.",
                    )
                }
                withContext(NonCancellable) { stopTunnelAndInvalidate() }
                // Still this assessment's tunnel to stop (until the next
                // trial starts or someone else tears it down).
                myGen = warpAssessmentGen.get()
            }
            val chosenEdge = chosen
            if (keep && chosenEdge != null) {
                // Remember the edge that actually worked so the next session
                // skips discovery unless it has stopped answering. The small
                // write is finished even if the effect is cancelled now so
                // the badge and the saved hint cannot disagree.
                withContext(NonCancellable) {
                    runCatching {
                        ServiceLocator.settings.setWarpMeta(meta.copy(lastGood = chosenEdge).encode())
                    }
                }
            }
            // No suspension after this check: a cancelled effect must not
            // publish a verdict or reload playback under a newer effect.
            ensureActive()
            if (toTry.isEmpty()) failureWhy = "no WARP edge candidates"
            if (keep && chosenEdge != null) {
                warpUi = WarpUiState(
                    WarpPhase.CONNECTED,
                    "direct ${bestDirect.toInt()} → WARP ${warpKbps.toInt()} KB/s · ${chosenEdge.label()}",
                )
            } else {
                val why = failureWhy ?: "WARP edge unreachable"
                warpUi = WarpUiState(
                    WarpPhase.NOT_CONNECTED,
                    "WARP not used: $why - tap / OK to retry",
                )
            }
            val verdict = if (keep) "keep ${chosenEdge?.label()}" else "stop ($failureWhy)"
            Log.i("VegaWarp", "slow everywhere: $dnsText; $verdict")
            DiagLog.noteWarp(
                ctx,
                "slow everywhere: $dnsText\n" +
                    "preflight: $verifiedCount verified of $probes candidates" +
                    (if (preflight.verified.isEmpty()) "" else
                        " [" + preflight.verified.joinToString(", ") { it.label() } + "]") +
                    (preflight.failed?.let { " ($it)" } ?: "") + "\n" +
                    "tried: ${triedLabels.ifBlank { "none" }} (attempts=$attempts)\n" +
                    "active endpoint: ${WarpSession.activeEndpoint ?: "none"}\n" +
                    "rejected: ${rejections.joinToString(" | ").ifBlank { "none" }}\n" +
                    "direct best: $bestDirect KB/s\n" +
                    "warp: $warpKbps KB/s\n" +
                    "trace: ${trace?.replace('\n', ' ')?.take(160) ?: ("unavailable" + (traceError?.let { " ($it)" } ?: ""))}\n" +
                    "probe error: ${probeError ?: "none"}\n" +
                    "start error: ${startErrors.ifBlank { "none" }}\n" +
                    "decision: $verdict",
            )
        } finally {
            // Cancelled or rejected: never leave a tunnel behind, and drop
            // sockets that were opened through it. A newer assessment (link
            // switch, WARP toggled) owns the tunnel by now: leave it alone.
            if (!keep) stopTunnelIfCurrent(myGen)
        }
        // Settled and, if rejected, already torn down: now it is safe to
        // rebuild playback on the chosen path without racing the VPN state.
        warpForLink = cur.link
        reloadIfPathChanged(cur.link)
    }
    // Do not reveal the chrome when a buffer crosses the slow-server
    // threshold: it used to pop up just as the stall ended (the tick
    // that noticed 6s often lands after READY), covering the resumed
    // picture. The spinner and the hint below stay visible on their
    // own, and MENU still opens the server panel directly.
    val skips = remember(sel) { sel?.let { collectSkips(it) } ?: emptyList() }
    val hasNext = PlaybackSession.startIndex + 1 < PlaybackSession.episodes.size
    val hasPrev = PlaybackSession.startIndex > 0

    PlayerChrome(
        player = player,
        trackSelector = trackSelector,
        playError = playError,
        nextError = nextError,
        nextErrorTitle = nextErrorTitle,
        switching = switching,
        fallbackLabel = failoverLabel,
        onRetryNext = { vm.retryAdvance() },
        onDismissNextError = vm::dismissNextError,
        streams = streams,
        selectedIndex = vm.selectedIndex,
        onServerSelect = {
            vm.selectedIndex = it
            mediaRev++
            playError = null
            rawPlayError = null
            failoverLabel = null
            failedLinks = emptySet()
            // A deliberate choice is not an "initial open" anymore.
            autoFailoverAllowed = false
            touch()
        },
        onQualityLink = {
            playError = null
            rawPlayError = null
            failoverLabel = null
            failedLinks = emptySet()
            autoFailoverAllowed = false
            vm.switchLink(it)
        },
        title = PlaybackSession.title.ifBlank { PlaybackSession.pendingTitle },
        // A movie has one item, and its title is a rendition label
        // ("4K HDR …"): "Episode 1 · …" would be nonsense. A direct
        // Continue Watching launch has no meta object, so fall back to
        // the saved type and the saved episode label.
        episodeLabel = if (
            PlaybackSession.info?.let { isMovieInfo(it) } == true ||
            (PlaybackSession.info == null &&
                PlaybackSession.pendingType.equals("movie", true))
        ) {
            ""
        } else {
            PlaybackSession.episodes
                .getOrNull(PlaybackSession.startIndex)
                ?.let { episodeSubtitle(it) }
                ?: PlaybackSession.pendingEpisodeTitle
        },
        serverLabel = sel?.let { streamLabel(it) }.orEmpty(),
        clock = clock,
        skips = skips,
        isBuffering = stalledSince != 0L,
        bufferingSlow = bufferingSlow,
        waitingForWarp = awaitVerdictLink != null && awaitVerdictLink == sel?.link,
        warpUi = warpUi ?: if (warpConfigured) {
            WarpUiState(WarpPhase.CHECKING, "checking DNS resolvers…")
        } else {
            // Opted out is a neutral state, not a failure: grey badge.
            WarpUiState(WarpPhase.NOT_NEEDED, "off in Settings")
        },
        onWarpTap = if (warpConfigured && warpUi?.phase == WarpPhase.NOT_CONNECTED) {
            // Tapping the badge is the manual retry once the automatic look
            // has settled without a tunnel (denied, failed, or not faster).
            {
                warpForLink = null
                warpRetry++
            }
        } else {
            null
        },
        isPlaying = isPlayingNow,
        speed = speedNow,
        statsOpen = statsOpen,
        stats = stats,
        onToggleStats = { statsOpen = !statsOpen; touch() },
        hasNext = hasNext,
        hasPrev = hasPrev,
        autoNextLeft = autoNextLeft,
        autoNextTitle = PlaybackSession.episodes
            .getOrNull(PlaybackSession.startIndex + 1)
            ?.let { episodeSubtitle(it) }
            .orEmpty(),
        onPlayPause = {
            if (player.isPlaying) player.pause() else player.play()
            isPlayingNow = !isPlayingNow
            touch()
        },
        onSpeedChange = {
            player.setPlaybackSpeed(it)
            touch()
        },
        onSeekBy = { ms ->
            if (player.isCurrentMediaItemSeekable) {
                val d = player.duration
                val target = (player.currentPosition + ms)
                    .coerceIn(0L, if (d > 0) d else Long.MAX_VALUE)
                player.seekTo(target)
                seekOsd = SeekOsd(if (ms < 0) -1 else 1, target, ms)
                touch()
            } else {
                showSeekBlocked()
                touch()
            }
        },
        onSeekOsd = seekOsd,
        onNext = { vm.next(); touch() },
        onPrev = { vm.prev(); touch() },
        onCancelAutoNext = {
            autoNextDismissed = true
            autoNextLeft = null
        },
        onExit = onBack,
        resizeMode = resizeMode,
        onResizeToggle = {
            resizeMode = when (resizeMode) {
                androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT ->
                    androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL
                androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL ->
                    androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                else -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
            }
            touch()
        },
        onRetryError = {
            playError = null
            rawPlayError = null
            failoverLabel = null
            failedLinks = emptySet()
            autoFailoverAllowed = false
            // Re-resolve the source: signed URLs and challenge
            // cookies commonly expire, so preparing the same URL
            // would repeat a 403 forever.
            vm.load()
        },
        onSwitchServer = {
            playError = null
            rawPlayError = null
            failoverLabel = null
            menuTab = 0
            menuOpen = true
            showUI = true
            lastInteraction = System.currentTimeMillis()
        },
        onSubAdded = { subsRev++; touch() },
        menuOpen = menuOpen,
        menuTab = menuTab,
        onMenuTab = { menuTab = it; touch() },
        onMenuOpenChange = { open ->
            menuOpen = open
            touch()
        },
        showUI = showUI,
        onTouch = { touch() },
        onControlFocus = { controlFocused = it },
        onScrubberFocus = { scrubberFocused = it },
        // The stage reports its own resolve state: the chrome draws the
        // "starting" pill or the failure card in place, over the surface,
        // instead of the screen being swapped out underneath it.
        resolving = resolving,
        resolveError = resolveError,
        wafUrl = wafUrl,
        onRetryResolve = vm::load,
        onSolveWaf = onSolveWaf,
        hasMedia = hasMedia,
        modifier = Modifier.fillMaxSize(),
    )

    // Auto-next: only when the episode really is finishing. Dismissal is
    // per-episode, so a rewind after "Next episode now" does not restart
    // the countdown the user just said no to.
    LaunchedEffect(sel?.link) {
        autoNextDismissed = false
        tailFailed = false
    }
    LaunchedEffect(hasNext, autoNextDismissed, menuOpen, switching, sel?.link) {
        val cur = sel ?: return@LaunchedEffect
        // While the next episode resolves, the outgoing player is still
        // ENDED. Counting against it queued a second countdown (for the
        // episode after next) that vanished when the real jump landed:
        // the "episode 2 … then episode 3 … then episode 2 plays" box.
        if (switching != null) {
            autoNextLeft = null
            return@LaunchedEffect
        }
        while (isActive) {
            delay(1000)
            val d = player.duration
            // `playWhenReady` rather than `isPlaying`: a video that has
            // just reached its end reports isPlaying == false, and that
            // is exactly the moment the next episode is wanted. A tail
            // failure skips the liveness check, because the error that
            // ended it has already put the player back into IDLE.
            val live = player.playWhenReady &&
                player.playbackState != androidx.media3.common.Player.STATE_IDLE
            // Only the real end of the stream starts the countdown.
            // Treating the last few percent as "finishing" cut the
            // final minute of every episode — the credits, in a show,
            // but also the payoff of a cliffhanger.
            // The ENDED state must also belong to the selected link:
            // between "next" and the new media being set, the outgoing
            // player still reports the old episode's end.
            val loaded = player.currentMediaItem?.mediaId == cur.link
            val ended = loaded && (
                tailFailed ||
                    player.playbackState == androidx.media3.common.Player.STATE_ENDED ||
                    player.currentPosition >= d - 1_500
                )
            val finishing = hasNext && !autoNextDismissed && !menuOpen && d > 0 &&
                (live || tailFailed) && ended
            if (finishing) {
                val left = autoNextLeft
                if (left == null) autoNextLeft = AUTO_NEXT_SECONDS
                else if (left <= 1) {
                    autoNextLeft = null
                    vm.next()
                } else autoNextLeft = left - 1
            } else if (autoNextLeft != null) {
                autoNextLeft = null
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Chrome
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Everything drawn on top of the video.
 *
 * The surface itself is always full-bleed: [PlayerView] is MATCH_PARENT with
 * the resize mode applied, so a 4:3 source letterboxes inside the *widget*
 * rather than inside a Compose box that would also black-bar the overlays.
 */
@Composable
private fun PlayerChrome(
    player: ExoPlayer,
    trackSelector: DefaultTrackSelector,
    playError: String?,
    nextError: String?,
    nextErrorTitle: String,
    switching: String?,
    fallbackLabel: String?,
    /** First resolve in flight: the stage is up, the source is not. */
    resolving: Boolean,
    /** Why the provider could not produce a source, if it could not. */
    resolveError: String?,
    wafUrl: String?,
    onRetryResolve: () -> Unit,
    onSolveWaf: (String) -> Unit,
    /** True once a stream is selected; before that there is nothing to drive. */
    hasMedia: Boolean,
    onRetryNext: () -> Unit,
    onDismissNextError: () -> Unit,
    streams: List<VegaStream>,
    selectedIndex: Int,
    onServerSelect: (Int) -> Unit,
    onQualityLink: (String) -> Unit,
    title: String,
    episodeLabel: String,
    serverLabel: String,
    /** Timeline holder; read only by the scrubber and stats panel. */
    clock: PlayerClock,
    skips: List<Skip>,
    isBuffering: Boolean,
    bufferingSlow: Boolean,
    /** The first prepare is waiting (bounded) for the WARP verdict. */
    waitingForWarp: Boolean,
    /** Always-present WARP state shown in the corner badge, never hidden. */
    warpUi: WarpUiState,
    /** Non-null only when tapping the badge retries WARP (attempt failed/denied). */
    onWarpTap: (() -> Unit)?,
    isPlaying: Boolean,
    speed: Float,
    statsOpen: Boolean,
    /** Stats panel values; read only inside [StatsOverlay]. */
    stats: PlayerStats,
    onToggleStats: () -> Unit,
    hasNext: Boolean,
    hasPrev: Boolean,
    autoNextLeft: Int?,
    autoNextTitle: String,
    onPlayPause: () -> Unit,
    onSpeedChange: (Float) -> Unit,
    onSeekBy: (Long) -> Unit,
    onSeekOsd: SeekOsd?,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onCancelAutoNext: () -> Unit,
    onExit: () -> Unit,
    resizeMode: Int,
    onResizeToggle: () -> Unit,
    onRetryError: () -> Unit,
    onSwitchServer: () -> Unit,
    onSubAdded: () -> Unit,
    menuOpen: Boolean,
    menuTab: Int,
    onMenuTab: (Int) -> Unit,
    onMenuOpenChange: (Boolean) -> Unit,
    showUI: Boolean,
    onTouch: () -> Unit,
    onControlFocus: (Boolean) -> Unit,
    onScrubberFocus: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val playFocus = remember { FocusRequester() }
    val menuFocus = remember { FocusRequester() }
    val subStyle by ServiceLocator.settings.subtitleStyle
        .collectAsStateWithLifecycle(initialValue = tv.vega.tv.data.settings.SubtitleStyle())
    // The frame-rate cap setting, actually applied to the surface below.
    val maxFps by ServiceLocator.settings.maxFps
        .collectAsStateWithLifecycle(initialValue = "auto")
    // A Continue Watching resume rebuilds no episode list, so the session's
    // current link lives in `pendingLink` instead. Without this fallback the
    // chip read "Auto" and the Quality tab ticked nothing, even though the
    // saved server and rendition were playing correctly.
    val currentEpLink = PlaybackSession.episodes
        .getOrNull(PlaybackSession.startIndex)?.link
        ?.takeIf { it.isNotBlank() }
        ?: PlaybackSession.pendingLink
    // Distinct qualities the provider offered, best first, each mapped to its
    // best stream: the quality dropdown is the server list minus server names.
    // Movie quality cards are whole alternate links and are appended.
    val choices = remember(streams) { qualityChoices(streams) }
    val currentQuality = PlaybackSession.qualityAlternates
        .firstOrNull { it.link == currentEpLink }?.label
        ?: (streams.getOrNull(selectedIndex)?.quality ?: "").trim().ifBlank { "Auto" }

    // How many control regions (top bar, center row, action row) hold focus.
    // A counter, not a boolean: while focus moves between regions, one fires
    // "lost" and another fires "gained", and only the running total is stable.
    var controlFocusCount by remember { mutableIntStateOf(0) }
    // The WARP badge is part of the chrome: it appears and hides with it and
    // yields to the menu, a server switch and the auto-next card. While it is
    // shown and holds focus, OK must reach its onClick instead of toggling
    // playback.
    val showWarpBadge = shouldShowWarpBadge(
        showUI = showUI,
        menuOpen = menuOpen,
        switching = switching != null,
        autoNext = autoNextLeft != null,
    )
    var warpFocused by remember { mutableStateOf(false) }
    LaunchedEffect(showWarpBadge, onWarpTap == null) {
        // A hidden or non-retryable badge must never keep OK routed to it.
        if (!showWarpBadge || onWarpTap == null) warpFocused = false
    }

    LaunchedEffect(showUI, menuOpen, switching, hasMedia) {
        if (showUI && !menuOpen && switching == null && hasMedia) {
            // Also restores focus after a jump: the chrome is withdrawn while
            // the next source resolves, taking the focused Next/Prev button
            // with it.
            runCatching { playFocus.requestFocus() }
        } else if (!showUI || menuOpen || !hasMedia) {
            // Controls leaving the screen must not leave a phantom focus count.
            controlFocusCount = 0
            warpFocused = false
            onControlFocus(false)
            onScrubberFocus(false)
        }
    }
    LaunchedEffect(controlFocusCount, warpFocused) {
        onControlFocus(controlFocusCount > 0 || warpFocused)
    }

    fun trackControlFocus(focused: Boolean) {
        if (focused) controlFocusCount++ else if (controlFocusCount > 0) controlFocusCount--
    }

    Box(modifier.background(Color.Black)) {
        AndroidView(
            factory = { c ->
                PlayerView(c).apply {
                    this.player = player
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    useController = false
                    setShowNextButton(false)
                    setShowPreviousButton(false)
                    // A quality/server switch must not flash a black surface
                    // while the new manifest resolves; the last frame stays up
                    // under the loading pill until the first new frame arrives.
                    setKeepContentOnPlayerReset(true)
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                }
            },
            update = {
                it.resizeMode = resizeMode
                it.useController = false
                // AFR: hand the display the requested frame rate (API 30+).
                runCatching { applyFrameRateCap(it, maxFps) }
                runCatching { applySubtitleStyle(it, subStyle) }
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (playError != null) {
            PlaybackError(
                title = "Playback stopped",
                message = playError,
                retryLabel = "Retry this server",
                serverLabel = "Choose another server",
                onRetry = onRetryError,
                onServer = onSwitchServer,
                onClose = onExit,
                modifier = Modifier.align(Alignment.Center),
            )
            return@Box
        }

        // Auto-next resolve failure: the finished episode stays up behind this
        // card, so the viewer can retry, pick another episode, or keep the
        // frame they already watched — never a dead-end error screen.
        if (nextError != null) {
            PlaybackError(
                title = nextErrorTitle,
                message = nextError,
                retryLabel = "Try again",
                onRetry = onRetryNext,
                serverLabel = "Choose episode",
                onServer = onExit,
                closeLabel = "Close",
                onClose = onDismissNextError,
                modifier = Modifier.align(Alignment.Center),
            )
            return@Box
        }

        // Resolve failure: the card sits on the stage that is already up, with
        // the only actions that can help (retry the provider, or solve a
        // challenge) plus the way out. It deliberately does not `return@Box`:
        // MENU still opens the panel on top, so a failure is never a dead end.
        if (resolveError != null) {
            PlaybackError(
                title = "Couldn't start this title",
                message = resolveError,
                retryLabel = "Try again",
                serverLabel = if (wafUrl != null) "Solve challenge" else null,
                onRetry = onRetryResolve,
                onServer = { wafUrl?.let(onSolveWaf) },
                onClose = onExit,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // Scrims only while the chrome is up — a permanent gradient dims the
        // picture for no reason once it auto-hides.
        if (showUI && !menuOpen) {
            Box(
                Modifier.fillMaxWidth().height(150.dp).align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(listOf(Color(0xB3000000), Color.Transparent)),
                    ),
            )
            Box(
                Modifier.fillMaxWidth().height(210.dp).align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000))),
                    ),
            )
        }

        // Buffering: a spinner is only honest for the first seconds; after that
        // the honest label is the stall, because a TV that buffers for a minute
        // while showing a spinner looks identical to one that is working.
        if (isBuffering && switching == null) {
            Column(
                Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                VegaSpinner()
                if (bufferingSlow) {
                    // Keep the choice visible even after the chrome auto-hides:
                    // a stalled server must never look like an idle spinner.
                    Text(
                        "This server is slow — press MENU ▸ Server to choose another",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xCCFFFFFF),
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }
        }

        // First resolve: the stage is up, the source is not yet. Outside the
        // `showUI` gate on purpose — a slow provider must never leave a black
        // screen that reads as a hang, and the hint is the only thing saying
        // the remote still does something.
        if (resolving && switching == null && resolveError == null) {
            Column(
                Modifier.align(Alignment.Center)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xB314100F))
                    .padding(horizontal = 32.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                VegaSpinner()
                Text(
                    "Starting stream…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                    modifier = Modifier.padding(top = 14.dp),
                )
                Text(
                    "MENU for settings · BACK to cancel",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xB3FFFFFF),
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }

        // Immediate acknowledgement of Prev/Next/quality: resolving the next
        // source can take seconds, and the old behaviour left the finished
        // frame (or the old stream) on screen with no sign anything happened.
        // This stays up through auto-hide; it is the only feedback until the
        // new media is ready.
        // Waiting for the WARP verdict before the first prepare used to be a
        // silent black stage; name what is happening instead.
        val busyLabel = switching ?: fallbackLabel ?: if (waitingForWarp) {
            if (warpUi.phase == WarpPhase.CONNECTED) "Connecting through WARP…" else "Checking connection…"
        } else {
            null
        }
        if (busyLabel != null) {
            Column(
                Modifier.align(Alignment.Center)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xE614100F))
                    .padding(horizontal = 32.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                VegaSpinner()
                Text(
                    busyLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                    modifier = Modifier.padding(top = 14.dp),
                )
            }
        }

        // Skip stays reachable while the chrome is hidden, so it carries its
        // own coarse clock — the chrome tick is parked when the UI is away.
        if (!menuOpen && skips.isNotEmpty()) {
            SkipChip(
                player = player,
                skips = skips,
                showUI = showUI,
                onTouch = onTouch,
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        }

        // Stats stays up through auto-hide: it is something you turned on *to*
        // watch, like VLC's info pane, not chrome to be hidden after 5s.
        if (statsOpen) {
            StatsOverlay(
                stats = stats,
                clock = clock,
                speed = speed,
                resizeMode = resizeMode,
                serverLabel = serverLabel,
                modifier = Modifier.align(Alignment.BottomStart)
                    .padding(start = 28.dp, bottom = if (showUI) 150.dp else 24.dp),
            )
        }

        if (autoNextLeft != null && !menuOpen && switching == null) {
            AutoNextOverlay(
                secondsLeft = autoNextLeft,
                title = autoNextTitle.ifBlank { "Next episode" },
                onPlayNow = { onNext() },
                onCancel = onCancelAutoNext,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // Live WARP state, shown with the chrome: the tunnel belongs to this
        // player, so whenever the controls are up the viewer can tell whether
        // it is on, being checked, or off - without opening a panel or waiting
        // for a stall. It hides with the auto-hidden chrome instead of
        // sitting over the picture for the whole film; the state itself keeps
        // updating behind it. Sits below the top bar so it never covers the
        // title or server tag.
        if (showWarpBadge) {
            WarpBadge(
                state = warpUi,
                onTap = onWarpTap?.let { retry ->
                    {
                        retry()
                        // Retrying removes the badge's focusability; hand focus
                        // back to play/pause so the remote is never left with no
                        // focus target until the chrome hides.
                        runCatching { playFocus.requestFocus() }
                    }
                },
                onFocusChanged = { warpFocused = it },
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 84.dp, end = 24.dp),
            )
        }

        if (showUI && !menuOpen && autoNextLeft == null && switching == null) {
            PlayerTopBar(
                onExit = onExit,
                title = title,
                episodeLabel = episodeLabel,
                serverLabel = serverLabel,
                modifier = Modifier.align(Alignment.TopCenter)
                    .onFocusEvent { trackControlFocus(it.hasFocus) },
            )
            // Transport is meaningless before a source exists: showing a pause
            // glyph over an empty stage would claim playback that is not there.
            if (hasMedia) {
                PlayerCenterControls(
                    isPlaying = isPlaying,
                    onPlayPause = onPlayPause,
                    onSeekBy = onSeekBy,
                    playFocus = playFocus,
                    modifier = Modifier.align(Alignment.Center)
                        .onFocusEvent { trackControlFocus(it.hasFocus) },
                )
                PlayerBottomControls(
                    clock = clock,
                    skips = skips,
                    speed = speed,
                    qualityLabel = currentQuality,
                    hasQualities = choices.size >= 2,
                    hasNext = hasNext,
                    hasPrev = hasPrev,
                    onPlayPause = onPlayPause,
                    onOpenMenu = { tab -> if (tab >= 0) onMenuTab(tab); onMenuOpenChange(true) },
                    resizeLabel = resizeLabel(resizeMode),
                    onResizeToggle = onResizeToggle,
                    statsOpen = statsOpen,
                    onToggleStats = onToggleStats,
                    onNext = onNext,
                    onPrev = onPrev,
                    onScrubberFocus = onScrubberFocus,
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .onFocusEvent { trackControlFocus(it.hasFocus) },
                )
            }
        }

        if (menuOpen) {
            MenuPanel(
                streams = streams,
                selected = selectedIndex,
                tab = menuTab,
                onTab = onMenuTab,
                onServer = onServerSelect,
                choices = choices,
                playingLink = currentEpLink,
                onQualityLink = onQualityLink,
                player = player,
                trackSelector = trackSelector,
                onSpeed = onSpeedChange,
                speed = speed,
                statsOpen = statsOpen,
                onToggleStats = onToggleStats,
                resizeMode = resizeMode,
                onResize = onResizeToggle,
                onNext = onNext,
                hasNext = hasNext,
                onPrev = onPrev,
                hasPrev = hasPrev,
                onSubAdded = onSubAdded,
                onClose = { onMenuOpenChange(false) },
                onExit = onExit,
                firstTabFocus = menuFocus,
                emptyHint = if (resolveError != null) {
                    "The provider returned no sources — close this panel and try again."
                } else {
                    "No sources yet — the stream is still resolving."
                },
                modifier = Modifier.align(Alignment.CenterEnd).padding(24.dp),
            )
        }

        // The seek overlay speaks for a jump the play head has not made yet.
        onSeekOsd?.let { osd ->
            SeekOsdBadge(osd = osd, modifier = Modifier.align(Alignment.Center).padding(top = 40.dp))
        }
    }
}

/**
 * "Skip intro" chip. Unlike the rest of the chrome it stays on screen while
 * the controls are hidden, so it polls its own position instead of riding the
 * chrome clock. The poll is fast enough that the chip appears the moment an
 * interval starts, but state changes only when the active interval changes, so
 * a four-times-a-second clock does not recompose anything.
 */
@Composable
private fun SkipChip(
    player: ExoPlayer,
    skips: List<Skip>,
    showUI: Boolean,
    onTouch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var active by remember(skips) { mutableStateOf<Skip?>(null) }
    LaunchedEffect(skips) {
        while (true) {
            val posMs = player.currentPosition.coerceAtLeast(0L)
            val next = skips.firstOrNull { posMs >= it.fromMs && posMs < it.toMs }
            if (next != active) active = next
            delay(250)
        }
    }
    val skip = active ?: return
    Button(
        onClick = {
            player.seekTo(skip.toMs)
            // Hide on the press itself; waiting for the next position tick
            // leaves a button that has already done its job on screen.
            active = null
            onTouch()
        },
        modifier = modifier.padding(end = 28.dp, bottom = if (showUI) 150.dp else 28.dp),
    ) { Text(skipLabel(skip.title)) }
}

/**
 * Official label rule: a provider that already sends "Skip Intro" must not
 * become "Skip Skip Intro", while a bare "Outro" becomes "Skip Outro".
 */
private fun skipLabel(title: String): String {
    val text = title.trim()
    return when {
        text.isEmpty() -> "Skip Intro"
        text.startsWith("skip", ignoreCase = true) -> text
        else -> "Skip $text"
    }
}

/** Top row: exit, what is playing, and which server is carrying it. */
/**
 * WARP state pill, shown as part of the player chrome (see
 * [shouldShowWarpBadge]): it is up whenever the controls are up and hides
 * with them. Focusable/clickable only when [onTap] retries a failed or denied
 * attempt, so touch and a TV remote's OK button both work.
 */
@Composable
private fun WarpBadge(
    state: WarpUiState,
    onTap: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onFocusChanged: (Boolean) -> Unit = {},
) {
    val accent = when (state.phase) {
        WarpPhase.CONNECTED -> Color(0xFF4ADE80)
        WarpPhase.CHECKING, WarpPhase.CONNECTING -> Color(0xFFFBBF24)
        WarpPhase.NOT_NEEDED -> Color(0xFF9CA3AF)
        WarpPhase.NOT_CONNECTED -> Color(0xFFF87171)
    }
    val shape = RoundedCornerShape(12.dp)
    var focused by remember { mutableStateOf(false) }
    // A retry takes focusability away; never leave a stale focus ring behind.
    LaunchedEffect(onTap == null) { if (onTap == null) focused = false }
    // Read by focusable()/clickable; onFocusEvent must sit before it to see
    // the focus target's state.
    val click = if (onTap != null) {
        Modifier
            .onFocusEvent {
                focused = it.isFocused
                onFocusChanged(it.isFocused)
            }
            .clickable(role = Role.Button, onClick = onTap)
    } else Modifier
    Column(
        modifier
            .widthIn(max = 380.dp)
            .clip(shape)
            .background(Color(0xCC14100F))
            .border(if (focused && onTap != null) 2.dp else 0.dp, accent, shape)
            .then(click)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.End,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
            Spacer(Modifier.width(8.dp))
            Text(
                state.label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (state.detail.isNotBlank()) {
            Text(
                state.detail,
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xCCFFFFFF),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 16.dp, top = 2.dp),
            )
        }
    }
}

@Composable
private fun PlayerTopBar(
    onExit: () -> Unit,
    title: String,
    episodeLabel: String,
    serverLabel: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerIconButton(
            onClick = onExit,
            containerColor = Color(0xCC14100F),
            contentColor = Color.White,
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Exit player")
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title.ifBlank { "Vega" },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (episodeLabel.isNotBlank()) {
                Text(
                    episodeLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xB3FFFFFF),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (serverLabel.isNotBlank()) {
            Spacer(Modifier.width(16.dp))
            PlayerTag(serverLabel)
        }
    }
}

/** Center row: ±10s and play/pause — the three buttons a remote user wants. */
@Composable
private fun PlayerCenterControls(
    isPlaying: Boolean,
    onPlayPause: () -> Unit,
    onSeekBy: (Long) -> Unit,
    playFocus: FocusRequester,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(28.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerRoundButton(onClick = { onSeekBy(-SEEK_STEP_MS) }, size = 56.dp) {
            Icon(
                Icons.Filled.Replay10,
                contentDescription = "Rewind 10 seconds",
                modifier = Modifier.size(28.dp),
            )
        }
        PlayerRoundButton(
            onClick = onPlayPause,
            size = 76.dp,
            containerColor = Color.White,
            contentColor = Color(0xFF14100F),
            focusRequester = playFocus,
        ) {
            Icon(
                if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (isPlaying) "Pause" else "Play",
                modifier = Modifier.size(40.dp),
            )
        }
        PlayerRoundButton(onClick = { onSeekBy(SEEK_STEP_MS) }, size = 56.dp) {
            Icon(
                Icons.Filled.Forward10,
                contentDescription = "Forward 10 seconds",
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

/**
 * Bottom row: the scrubber and the action buttons over it.
 *
 * The action row is deliberately single-line and always in the same order —
 * muscle memory is the whole point on a remote.
 */
@Composable
private fun PlayerBottomControls(
    clock: PlayerClock,
    skips: List<Skip>,
    speed: Float,
    qualityLabel: String,
    hasQualities: Boolean,
    hasNext: Boolean,
    hasPrev: Boolean,
    onPlayPause: () -> Unit,
    onOpenMenu: (Int) -> Unit,
    resizeLabel: String,
    onResizeToggle: () -> Unit,
    statsOpen: Boolean,
    onToggleStats: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onScrubberFocus: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = 28.dp).padding(bottom = 24.dp)) {
        PlayerScrubber(
            clock = clock,
            skips = skips,
            onScrubberFocus = onScrubberFocus,
        )
        Spacer(Modifier.height(14.dp))
        // Two fixed points: Prev/Next stay on the right, the rest scrolls left
        // to right under the remote. A plain Row overflowed once the quality
        // chip carried the full provider card title.
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LazyRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                item(key = "audio") {
                    PlayerActionButton(
                        icon = Icons.Filled.Audiotrack,
                        label = "Audio",
                        onClick = { onOpenMenu(2) },
                    )
                }
                item(key = "subs") {
                    PlayerActionButton(
                        icon = Icons.Filled.Subtitles,
                        label = "Subs",
                        onClick = { onOpenMenu(3) },
                    )
                }
                item(key = "speed") {
                    PlayerActionButton(
                        icon = Icons.Filled.Speed,
                        label = formatSpeed(speed),
                        onClick = { onOpenMenu(4) },
                    )
                }
                if (hasQualities) {
                    item(key = "quality") {
                        PlayerActionButton(
                            icon = Icons.Filled.HighQuality,
                            // The provider's whole card name, size included
                            // ("4K HDR REMUX HEVC H265 IMAX 80.2GB"): the chip
                            // grows instead of reducing it to "2160p".
                            label = qualityLabel,
                            onClick = { onOpenMenu(1) },
                            modifier = Modifier.widthIn(max = 480.dp),
                        )
                    }
                }
                item(key = "server") {
                    PlayerActionButton(
                        icon = Icons.Filled.Storage,
                        label = "Server",
                        onClick = { onOpenMenu(0) },
                    )
                }
                // The Video tab's own footer actions, where the Video chip
                // used to sit: one press instead of menu → tab → action.
                item(key = "resize") {
                    PlayerActionButton(
                        icon = Icons.Filled.AspectRatio,
                        label = resizeLabel,
                        onClick = onResizeToggle,
                    )
                }
                item(key = "stats") {
                    PlayerActionButton(
                        icon = Icons.Filled.Info,
                        label = if (statsOpen) "Stats ✓" else "Stats",
                        onClick = onToggleStats,
                    )
                }
            }
            if (hasPrev) {
                Button(
                    onClick = onPrev,
                    modifier = Modifier.padding(start = 8.dp),
                ) {
                    Icon(Icons.Filled.SkipPrevious, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Previous")
                }
            }
            if (hasNext) {
                Button(
                    onClick = onNext,
                    modifier = Modifier.padding(start = 8.dp),
                ) {
                    Icon(Icons.Filled.SkipNext, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Next")
                }
            }
        }
    }
}

/**
 * Timeline: played / buffered / total, skip ticks, times, and a focusable
 * thumb. The thumb takes focus so the arrows can seek while it is focused —
 * see the key handler in [PlayerScreen], which treats "scrubber focused" as
 * "arrows belong to playback".
 */
@Composable
private fun PlayerScrubber(
    clock: PlayerClock,
    skips: List<Skip>,
    onScrubberFocus: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Reading the clock here is deliberate: this subtree is the only part of
    // the chrome that must follow the play head, so the 200ms tick invalidates
    // it alone.
    val positionMs = clock.positionMs
    val durationMs = clock.durationMs
    val bufferedMs = clock.bufferedMs
    val hasDuration = durationMs > 0
    val playFraction = if (hasDuration) {
        (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
    } else 0f
    val bufferFraction = if (hasDuration) {
        (bufferedMs.toFloat() / durationMs).coerceIn(0f, 1f)
    } else 0f

    var focused by remember { mutableStateOf(false) }
    // The whole timeline row is the focus target. The thumb used to be the only
    // focusable thing and, at 16dp, was effectively unreachable with a D-pad —
    // so the seek keys could never be armed. One full-width row cannot be
    // missed; LEFT/RIGHT then step 10% (see the key handler in [PlayerScreen]).
    Column(modifier.fillMaxWidth()) {
        Box(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(30.dp)
                .clip(RoundedCornerShape(15.dp))
                .onFocusEvent {
                    focused = it.isFocused
                    onScrubberFocus(it.isFocused)
                }
                .focusable()
                .then(
                    if (focused) {
                        Modifier
                            .background(Color(0x1FFFFFFF))
                            .border(2.dp, VegaPrimary, RoundedCornerShape(15.dp))
                    } else {
                        Modifier
                    },
                ),
        ) {
            // Total track
            Box(
                Modifier.fillMaxWidth().height(4.dp).align(Alignment.Center)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.25f)),
            )
            // Buffered, then played, then the skip markers, then the thumb — each
            // positioned by its own fraction so nothing depends on knowing the
            // pixel width of the track. The floor keeps the thumb measurable at
            // position zero, where a 0%-width box would collapse it to nothing.
            if (bufferFraction > 0f) {
                Box(
                    Modifier.fillMaxWidth(bufferFraction.coerceAtLeast(MIN_TRACK))
                        .height(4.dp).align(Alignment.CenterStart)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White.copy(alpha = 0.35f)),
                )
            }
            Box(
                Modifier.fillMaxWidth(playFraction.coerceAtLeast(MIN_TRACK))
                    .height(4.dp).align(Alignment.CenterStart)
                    .clip(RoundedCornerShape(2.dp))
                    .background(VegaPrimary),
            )
            // Official skip rendering: two black boundary marks per interval,
            // at the start and the end, so the skipped section reads as a gap
            // in the track. A boundary at 0 or at the duration lies outside the
            // track and is skipped, exactly as in the mobile client.
            if (hasDuration) {
                skips.forEach { skip ->
                    listOf(skip.fromMs, skip.toMs).forEach { at ->
                        if (at > 0 && at < durationMs) {
                            val f = (at.toFloat() / durationMs).coerceIn(0f, 1f)
                            Box(
                                Modifier.fillMaxWidth(f.coerceAtLeast(MIN_TRACK)).fillMaxHeight()
                                    .wrapContentWidth(Alignment.End)
                                    .wrapContentHeight(Alignment.CenterVertically),
                            ) {
                                Box(
                                    Modifier.width(3.dp).height(4.dp)
                                        .background(Color.Black),
                                )
                            }
                        }
                    }
                }
            }
            Box(
                Modifier.fillMaxWidth(playFraction.coerceAtLeast(MIN_TRACK)).fillMaxHeight()
                    .wrapContentWidth(Alignment.End)
                    .wrapContentHeight(Alignment.CenterVertically),
            ) {
                // Decorative only: the row above owns focus, so seeking never
                // depends on hitting a 16dp circle with a D-pad.
                Box(
                    Modifier.size(16.dp)
                        .clip(CircleShape)
                        .background(VegaPrimary),
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            Text(
                fmtMs(positionMs),
                style = MaterialTheme.typography.labelMedium,
                color = Color(0xCCFFFFFF),
            )
            Spacer(Modifier.weight(1f))
            Text(
                if (hasDuration) "-${fmtMs((durationMs - positionMs).coerceAtLeast(0L))}" else "live",
                style = MaterialTheme.typography.labelMedium,
                color = Color(0xCCFFFFFF),
            )
        }
    }
}

@Composable
private fun PlayerTag(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = Color.White,
        maxLines = 1,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xCC14100F))
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

/** Text button used in the bottom action row. */
@Composable
private fun PlayerActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        colors = ButtonDefaults.colors(
            containerColor = Color(0xB314100F),
            contentColor = Color.White,
            focusedContainerColor = Color.White,
            focusedContentColor = Color(0xFF14100F),
        ),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, maxLines = 1)
    }
}

@Composable
private fun PlayerIconButton(
    onClick: () -> Unit,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = modifier,
        colors = IconButtonDefaults.colors(
            containerColor = containerColor,
            contentColor = contentColor,
            focusedContainerColor = Color.White,
            focusedContentColor = Color(0xFF14100F),
        ),
    ) { content() }
}

@Composable
private fun PlayerRoundButton(
    onClick: () -> Unit,
    size: androidx.compose.ui.unit.Dp,
    containerColor: Color = Color(0xB314100F),
    contentColor: Color = Color.White,
    focusRequester: FocusRequester? = null,
    content: @Composable () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = Modifier.size(size).then(
            if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier,
        ),
        shape = ButtonDefaults.shape(shape = CircleShape),
        colors = ButtonDefaults.colors(
            containerColor = containerColor,
            contentColor = contentColor,
            focusedContainerColor = VegaPrimary,
            focusedContentColor = Color.White,
        ),
        contentPadding = PaddingValues(0.dp),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
    }
}

/** "Up next" countdown: the web player's auto-next, as a TV overlay. */
@Composable
private fun AutoNextOverlay(
    secondsLeft: Int,
    title: String,
    onPlayNow: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column(
        modifier.fillMaxWidth(0.5f)
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xE614100F))
            .padding(28.dp),
    ) {
        Text(
            "Up next",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = VegaPrimary,
        )
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            "Playing in ${secondsLeft}s",
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xB3FFFFFF),
            modifier = Modifier.padding(top = 2.dp),
        )
        Row(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onPlayNow, modifier = Modifier.focusRequester(focus)) {
                Text("Play now")
            }
            Button(onClick = onCancel) { Text("Cancel") }
        }
    }
}

/** What a seek *is going to* land on: direction, step, target time. */
@Composable
private fun SeekOsdBadge(osd: SeekOsd, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xCC14100F))
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (osd.blocked) {
            Icon(
                Icons.Filled.Block,
                contentDescription = null,
                tint = VegaPrimary,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                if (osd.live) "Live stream — seeking is unavailable"
                else "Seeking is unavailable for this stream",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
        } else {
            Icon(
                if (osd.direction < 0) Icons.Filled.Replay10 else Icons.Filled.Forward10,
                contentDescription = null,
                tint = VegaPrimary,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                "${if (osd.direction < 0) "-" else "+"}${kotlin.math.abs(osd.stepMs) / 1000}s",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            Spacer(Modifier.width(14.dp))
            Text(
                fmtMs(osd.targetMs),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = VegaPrimary,
            )
        }
    }
}

/** "Stats for nerds": what is actually playing, in one small panel. */
@Composable
private fun StatsOverlay(
    stats: PlayerStats,
    clock: PlayerClock,
    speed: Float,
    resizeMode: Int,
    serverLabel: String,
    modifier: Modifier = Modifier,
) {
    // Read here, not at the player root: a dropped-frame burst must invalidate
    // this panel, never the video surface behind it.
    val video = stats.video
    val audio = stats.audio
    val dropped = stats.dropped
    val source = stats.source
    val positionMs = clock.positionMs
    val durationMs = clock.durationMs
    val bufferedMs = clock.bufferedMs
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xCC14100F))
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            "Stats",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = VegaPrimary,
        )
        val lines = listOf(
            "Video: " + video.ifBlank { "—" },
            "Audio: " + audio.ifBlank { "—" },
            "Buffer: ${fmtMs(bufferedMs)} / ${fmtMs(durationMs)}",
            "Position: ${fmtMs(positionMs)}",
            "Dropped frames: $dropped",
            "Speed: ${formatSpeed(speed)} · ${resizeLabel(resizeMode)}",
            "Server: " + serverLabel.ifBlank { "—" },
            "Source: " + source.ifBlank { "—" },
        )
        lines.forEach {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xE6FFFFFF),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/**
 * What a playback failure looks like on a TV.
 *
 * Three things, because "it didn't play" has three different causes that need
 * three different answers: the same server usually fails the same way twice, so
 * Retry is the first thing to reach for; a different rendition is the second;
 * and leaving is always available, so the screen is never a dead end. [message]
 * is the decoder's own error code, which is what turns "it didn't play" into
 * "the host refused the request" or "the codec is not supported on this box".
 */
@Composable
private fun PlaybackError(
    message: String,
    onRetry: () -> Unit,
    onServer: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = "Playback failed",
    retryLabel: String = "Retry",
    /** Null hides the second button (a failure with nothing else to offer). */
    serverLabel: String? = "Try another server",
    closeLabel: String = "Back",
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column(
        modifier
            .fillMaxWidth(0.62f)
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xE614100F))
            .padding(28.dp),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = Color.White,
        )
        Text(
            message,
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xB3FFFFFF),
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp),
        )
        Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onRetry, modifier = Modifier.focusRequester(focus)) { Text(retryLabel) }
            if (serverLabel != null) {
                Button(onClick = onServer) { Text(serverLabel) }
            }
            Button(onClick = onClose) { Text(closeLabel) }
        }
    }
}

/** Placeholder for a MENU tab whose list does not exist yet (first resolve). */
@Composable
private fun MenuEmpty(text: String) {
    Box(Modifier.height(280.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = Color(0xB3FFFFFF),
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    }
}

/**
 * MENU panel: servers, quality cards, audio, subtitles (plus online search), speed
 * search — the long tail of what a stream offers, kept off the bottom bar so
 * the frequently used controls stay one press away.
 */
@Composable
private fun MenuPanel(
    streams: List<VegaStream>,
    selected: Int,
    tab: Int,
    onTab: (Int) -> Unit,
    onServer: (Int) -> Unit,
    choices: List<QualityChoice>,
    playingLink: String,
    onQualityLink: (String) -> Unit,
    player: ExoPlayer,
    trackSelector: DefaultTrackSelector,
    onSpeed: (Float) -> Unit,
    speed: Float,
    statsOpen: Boolean,
    onToggleStats: () -> Unit,
    resizeMode: Int,
    onResize: () -> Unit,
    onNext: () -> Unit,
    hasNext: Boolean,
    onPrev: () -> Unit,
    hasPrev: Boolean,
    onSubAdded: () -> Unit,
    onClose: () -> Unit,
    onExit: () -> Unit,
    firstTabFocus: FocusRequester,
    /** What to say when a tab's list is empty (resolving vs. failed). */
    emptyHint: String,
    modifier: Modifier = Modifier,
) {
    // Find was a second, weaker episode picker; the bar now carries the panel's
    // own Video actions (Resize/Stats) instead of a tab-opening chip, so both
    // tabs are gone.
    val tabs = listOf("Server", "Quality", "Audio", "Subs", "Speed")
    // The panel replaced the control bar, so focus left the screen with it.
    // Start it back on the first tab rather than leaving the remote with
    // nothing to point at.
    LaunchedEffect(Unit) { runCatching { firstTabFocus.requestFocus() } }
    Column(
        modifier
            .fillMaxWidth(0.44f)
            .clip(RoundedCornerShape(20.dp))
            .background(ScrimHeavy)
            .padding(18.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            tabs.forEachIndexed { i, t ->
                // Equal widths rather than intrinsic ones: five labels at their
                // natural width overflow the panel and squeeze the last one —
                // "Speed" — into a column of single characters.
                Button(
                    onClick = { onTab(i) },
                    modifier = Modifier.weight(1f).then(
                        if (i == 0) Modifier.focusRequester(firstTabFocus) else Modifier,
                    ),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                ) {
                    Text(
                        (if (i == tab) "• " else "") + t,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        when (tab) {
            0 -> {
                if (streams.isEmpty()) MenuEmpty(emptyHint)
                else LazyColumn(Modifier.height(280.dp)) {
                    itemsIndexed(streams, key = { i, _ -> "srv-$i" }) { i, st ->
                        Button(
                            onClick = { onServer(i) },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        ) {
                            Text(
                                "${if (i == selected) "✓ " else ""}${st.server.ifBlank { "Server ${i + 1}" }} · ${(st.quality ?: "").ifBlank { "Auto" }}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            1 -> {
                // Quality dropdown: the same shape as the server list, but the
                // entries are only the renditions the provider actually named
                // (plus "Auto" when it named nothing) — no server or title.
                // A movie's quality cards are separate links, so selecting one
                // swaps the source link instead of an in-stream rendition.
                val playing = (streams.getOrNull(selected)?.quality ?: "")
                    .trim().ifBlank { "Auto" }.lowercase()
                if (choices.isEmpty()) MenuEmpty(emptyHint)
                else LazyColumn(Modifier.height(280.dp)) {
                    itemsIndexed(choices, key = { i, _ -> "q-$i" }) { _, choice ->
                        val active = if (choice.streamIndex >= 0) {
                            choice.label.lowercase() == playing
                        } else {
                            choice.link == playingLink
                        }
                        Button(
                            onClick = {
                                if (choice.streamIndex >= 0) onServer(choice.streamIndex)
                                else onQualityLink(choice.link)
                            },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        ) {
                            Text(
                                (if (active) "✓ " else "") + choice.label,
                                // A provider card title carries the whole
                                // rendition ("4K HDR REMUX HEVC H265 IMAX
                                // 80.2GB"); two lines show it without
                                // truncating the size away.
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            2 -> AudioList(player, trackSelector)
            3 -> SubList(player, trackSelector, onSubAdded)
            4 -> SpeedAndFps(speed = speed, onSpeed = onSpeed)
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = onResize) { Text("Resize: ${resizeLabel(resizeMode)}") }
            if (hasPrev) Button(onClick = onPrev) { Text("Prev") }
            if (hasNext) Button(onClick = onNext) { Text("Next") }
            Button(onClick = onToggleStats) { Text(if (statsOpen) "Stats ✓" else "Stats") }
            Button(onClick = onClose) { Text("Close") }
            Button(onClick = onExit) { Text("Exit") }
        }
    }
}

/**
 * Playback speed, plus the frame-rate ceiling.
 *
 * "Auto" is not a placeholder — it is the only correct answer for most content.
 * A 24fps film forced to 60fps judders visibly, and a 60fps source the hardware
 * cannot sustain drops frames either way; letting the source's own rate through
 * is what a TV does. The explicit numbers exist for the case where a source
 * advertises a rate the box cannot decode — capping it is a visible, deliberate
 * choice rather than a stutter.
 */
@Composable
private fun SpeedAndFps(speed: Float, onSpeed: (Float) -> Unit) {
    val scope = rememberCoroutineScope()
    val fps by ServiceLocator.settings.maxFps
        .collectAsStateWithLifecycle(initialValue = "auto")
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).forEach { sp ->
                Button(onClick = { onSpeed(sp) }) {
                    Text((if (kotlin.math.abs(speed - sp) < 0.01f) "▶ " else "") + "${sp}x")
                }
            }
        }
        Text(
            "Frame rate cap",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = 16.dp),
        )
        Row(
            Modifier.padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf("auto" to "Auto", "24" to "24", "30" to "30", "50" to "50", "60" to "60")
                .forEach { (v, label) ->
                    Button(
                        onClick = { scope.launch { ServiceLocator.settings.setMaxFps(v) } },
                    ) { Text((if (fps == v) "▶ " else "") + label) }
                }
        }
    }
}

/** Alternate audio tracks, when the provider offers more than one. */
@Composable
private fun AudioList(player: ExoPlayer, trackSelector: DefaultTrackSelector) {
    val groups = remember(player.currentTracks) {
        player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
    }
    if (groups.isEmpty()) {
        Text(
            "No alternate audio",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 12.dp),
        )
        return
    }
    groups.forEach { g ->
        for (i in 0 until g.length) {
            val f = g.getTrackFormat(i)
            val label = buildString {
                if (g.isSelected) append("✓ ")
                append(f.label ?: f.language?.uppercase() ?: "Track ${i + 1}")
                if (f.channelCount > 0) append(" · ${f.channelCount}ch")
                // Still selectable: some boxes report passthrough codecs as
                // unsupported yet play them. The label is the warning.
                if (!g.isTrackSupported(i)) append(" · unsupported")
            }
            Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                Button(
                    onClick = {
                        trackSelector.buildUponParameters()
                            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
                            .build().let { trackSelector.parameters = it }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

/** Embedded + external subtitle tracks, plus off, plus file delay. */
@Composable
private fun SubList(
    player: ExoPlayer,
    trackSelector: DefaultTrackSelector,
    onSubAdded: () -> Unit,
) {
    // Mirrored into local state so the label repaints; the parent may skip
    // recomposing this composable when only the shared counter changed.
    var delayMs by remember { mutableLongStateOf(PlaybackSession.subDelayMs) }
    var delayNote by remember { mutableStateOf<String?>(null) }
    // The Find tab is gone from the bar; searching/importing an online
    // subtitle still belongs next to the track list it feeds.
    var finding by remember { mutableStateOf(false) }
    fun shift(delta: Long) {
        val ok = applySubDelay(delta) { onSubAdded() }
        delayMs = PlaybackSession.subDelayMs
        delayNote = if (ok) null else "This subtitle format can't shift"
    }
    if (finding) {
        Column {
            SubFind(onSubAdded = onSubAdded)
            Button(onClick = { finding = false }, modifier = Modifier.padding(top = 10.dp)) {
                Text("Back to tracks")
            }
        }
        return
    }
    Column {
        Button(
            onClick = {
                trackSelector.buildUponParameters()
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build().let { trackSelector.parameters = it }
            },
        ) { Text("Disabled") }
        // VLC's subtitle delay. Files are rewritten in place (±0.1s / ±0.5s),
        // which is what a desynced downloaded subtitle actually needs.
        if (PlaybackSession.externalSubs.isNotEmpty()) {
            Row(
                Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(onClick = { shift(-500) }) { Text("-0.5s") }
                Button(onClick = { shift(-100) }) { Text("-0.1s") }
                Text(
                    "Delay ${"%+.1f".format(delayMs / 1000.0)}s",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Button(onClick = { shift(100) }) { Text("+0.1s") }
                Button(onClick = { shift(500) }) { Text("+0.5s") }
                if (delayMs != 0L) {
                    Button(onClick = { shift(-delayMs) }) { Text("Reset") }
                }
            }
            delayNote?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        val groups = remember(player.currentTracks) {
            player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
        }
        groups.forEach { g ->
            for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                val label = (if (g.isSelected) "✓ " else "") +
                    (f.label ?: f.language?.uppercase() ?: "Sub ${i + 1}")
                Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Button(
                        onClick = {
                            trackSelector.buildUponParameters()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
                                .build().let { trackSelector.parameters = it }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
        Button(
            onClick = { finding = true },
            modifier = Modifier.padding(top = 10.dp),
        ) { Text("Add subtitle…") }
    }
}

/** Web SearchSubtitles twin: online search + external file import. */
@Composable
private fun SubFind(onSubAdded: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf(PlaybackSession.title) }
    var status by remember { mutableStateOf<String?>(null) }
    var results by remember {
        mutableStateOf<List<tv.vega.tv.data.subtitles.SubResult>>(emptyList())
    }

    val filePicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                status = "Importing…"
                status = runCatching {
                    val name = uri.lastPathSegment.orEmpty()
                    val mime = when {
                        name.endsWith(".srt", true) -> "application/x-subrip"
                        name.endsWith(".ttml", true) || name.endsWith(".xml", true) -> "application/ttml+xml"
                        else -> "text/vtt"
                    }
                    val dest = java.io.File(ctx.cacheDir, "subs/import_${System.currentTimeMillis()}.vtt")
                        .apply { parentFile?.mkdirs() }
                    ctx.contentResolver.openInputStream(uri)?.use { ins ->
                        dest.outputStream().use { ins.copyTo(it) }
                    } ?: error("Cannot read file")
                    PlaybackSession.externalSubs = PlaybackSession.externalSubs +
                        tv.vega.tv.player.ExternalSub(android.net.Uri.fromFile(dest).toString(), mime, "ext", name)
                    // A freshly added file is unshifted; the running delay
                    // total describes the *old* files and must not leak onto it.
                    PlaybackSession.subDelayMs = 0L
                    PlaybackSession.subsRevision++
                    onSubAdded()
                    "Added ✓ (rebuilding)"
                }.getOrElse { "Failed" }
            }
        }
    }

    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Title or IMDb id") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                scope.launch {
                    status = "Searching…"
                    results = runCatching {
                        tv.vega.tv.data.subtitles.SubApi.search(query)
                    }.getOrDefault(emptyList())
                    status = if (results.isEmpty()) "No results" else null
                }
            }) { Text("Search") }
            Button(onClick = { filePicker.launch(arrayOf("*/*")) }) { Text("Open file") }
        }
        status?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        results.take(8).forEach { r ->
            Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                Button(onClick = {
                    scope.launch {
                        status = "Downloading…"
                        status = runCatching {
                            val uri = tv.vega.tv.data.subtitles.SubApi.fetchToCache(ctx, r)
                            PlaybackSession.externalSubs = PlaybackSession.externalSubs +
                                tv.vega.tv.player.ExternalSub(uri, "text/vtt", r.lang.ifBlank { "und" }, r.title)
                            PlaybackSession.subDelayMs = 0L
                            PlaybackSession.subsRevision++
                            onSubAdded()
                            "Added ✓ (rebuilding)"
                        }.getOrElse { "Failed" }
                    }
                }, modifier = Modifier.fillMaxWidth()) {
                    Text("${r.lang} · ${r.title}".take(48), maxLines = 1)
                }
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Helpers
// ─────────────────────────────────────────────────────────────────────────────

private fun fmtMs(ms: Long): String {
    if (ms <= 0) return "0:00"
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

private fun formatSpeed(speed: Float): String {
    val rounded = Math.round(speed * 100f) / 100f
    return if (rounded % 1f == 0f) "${rounded.toInt()}x" else "${rounded}x"
}

private fun resizeLabel(mode: Int): String = when (mode) {
    androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL -> "Fill"
    androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "Zoom"
    else -> "Fit"
}

/** Bounded read used to compare network paths before playback. */
private const val WARP_PROBE_BYTES = 512 * 1024L
private const val WARP_PROBE_MAX_MS = 6000L
/** Budget for one resolver's probe during the first WARP check. */
private const val WARP_DNS_PROBE_MS = 4500L
// HLS playlists are normally a few KB; cap the read so a mislabelled URL
// cannot pull a whole film into memory during the probe.
private const val WARP_PLAYLIST_MAX_BYTES = 512 * 1024L

private fun streamLabel(sel: VegaStream) = buildString {
    append(sel.server.ifBlank { "Server" })
    val q = sel.quality?.trim().orEmpty()
    if (q.isNotBlank()) append(" · $q")
}

/**
 * One entry of the Quality tab: either an in-stream rendition ([streamIndex])
 * or a whole alternate link from the provider's movie quality cards ([link]).
 */
private data class QualityChoice(
    val label: String,
    val streamIndex: Int = -1,
    val link: String = "",
)

/**
 * The player's quality list.
 *
 * A movie's provider hands over named quality cards ("4K HDR REMUX HEVC H265
 * IMAX 80.2GB"). Those are the renditions the viewer picked between on the
 * detail page, so they *are* the list — the streams behind any one of them
 * carry a resolution label ("2160p") that would replace the richer card title
 * and pretend the other cards do not exist. Best resolution, then largest file,
 * comes first. Shows have no alternates and keep their stream qualities.
 */
private fun qualityChoices(streams: List<VegaStream>): List<QualityChoice> {
    val alternates = PlaybackSession.qualityAlternates
    if (alternates.isNotEmpty()) {
        return alternates
            .distinctBy { it.link }
            .sortedByDescending { qualityScore(it.label) }
            .map { QualityChoice(it.label, link = it.link) }
    }
    return qualityOptions(streams).map { (label, i) ->
        QualityChoice(label, streamIndex = i)
    }
}

/**
 * Distinct quality labels the provider named, best first, each mapped to the
 * index of the best stream carrying it. Labels are deduplicated
 * case-insensitively; streams whose quality is blank collapse into one "Auto"
 * entry that points at the best-ranked of them.
 */
private fun qualityOptions(streams: List<VegaStream>): List<Pair<String, Int>> {
    val best = LinkedHashMap<String, Int>()
    streams.forEachIndexed { i, s ->
        val key = s.quality?.trim().orEmpty().lowercase()
        val cur = best[key]
        if (cur == null || streamHeight(s) >= streamHeight(streams[cur])) best[key] = i
    }
    return best.values
        .sortedByDescending { streamHeight(streams[it]) }
        .map { i -> streams[i].quality?.trim().orEmpty().ifBlank { "Auto" } to i }
}

/** "Episode 4" / "Episode 4 · The Heist" — never a provider file name. */
private fun episodeSubtitle(ep: tv.vega.tv.data.model.EpisodeItem): String {
    val label = tv.vega.tv.ui.common.episodeLabel(ep)
    if (label.startsWith("Episode")) return label
    val num = tv.vega.tv.ui.common.episodeNumber(ep)
    return if (num.isNotBlank()) "Episode $num · $label" else label
}

/**
 * Every skip interval the current episode can carry, merged the way the
 * official client merges them: the episode, the selected stream, and a direct
 * link card that names the playing link. Providers use `skip` and `skips`
 * interchangeably, so both are read.
 *
 * Malformed intervals are rejected rather than trusted: a negative start or an
 * empty range would draw a marker in the wrong place and seek backwards.
 */
private fun collectSkips(sel: VegaStream): List<Skip> {
    val out = mutableListOf<Skip>()
    fun add(list: List<SkipInterval>?) {
        if (list == null) return
        for (item in list) {
            if (item.from < 0.0 || item.to <= item.from) continue
            val fromMs = (item.from * 1000).toLong()
            val toMs = (item.to * 1000).toLong()
            if (fromMs < 0 || toMs <= fromMs) continue
            // The official client treats intervals within a second of each
            // other as the same one; providers repeat them across sources with
            // slightly different rounding.
            val exists = out.any { skip ->
                abs(skip.fromMs - fromMs) < 1_000 && abs(skip.toMs - toMs) < 1_000
            }
            if (!exists) {
                out.add(
                    Skip(
                        title = item.title?.trim().orEmpty().ifBlank { "Intro" },
                        fromMs = fromMs,
                        toMs = toMs,
                    ),
                )
            }
        }
    }

    val episode = PlaybackSession.episodes.getOrNull(PlaybackSession.startIndex)
    add(sel.skip)
    add(sel.skips)
    episode?.let {
        add(it.skip)
        add(it.skips)
    }

    // Direct links are playable episodes too, but providers attach their
    // intervals to the linkList card instead of the episode row. Match it by
    // URL, as the official client does.
    val episodeLink = episode?.link
    if (!episodeLink.isNullOrBlank()) {
        PlaybackSession.info?.linkList?.forEach { season ->
            season.directLinks.firstOrNull { it.link == episodeLink }?.let {
                add(it.skip)
                add(it.skips)
            }
        }
    }

    return out.sortedBy { it.fromMs }
}

private fun mimeOf(uri: String, declared: String): String {
    if (declared.isNotBlank()) {
        if (declared.contains("vtt")) return MimeTypes.TEXT_VTT
        if (declared.contains("ttml")) return MimeTypes.APPLICATION_TTML
        if (declared.contains("subrip") || declared.contains("srt")) return MimeTypes.APPLICATION_SUBRIP
    }
    return when {
        uri.endsWith(".vtt", true) -> MimeTypes.TEXT_VTT
        uri.endsWith(".srt", true) -> MimeTypes.APPLICATION_SUBRIP
        uri.endsWith(".ttml", true) || uri.endsWith(".xml", true) -> MimeTypes.APPLICATION_TTML
        else -> MimeTypes.TEXT_VTT
    }
}

/** Applies web SubtitleSettings (size/color/edge) to the native caption view. */
private fun applySubtitleStyle(
    view: PlayerView,
    style: tv.vega.tv.data.settings.SubtitleStyle,
) {
    runCatching {
        val sv = view.subtitleView ?: return
        val fg = runCatching { android.graphics.Color.parseColor(style.color) }
            .getOrDefault(android.graphics.Color.WHITE)
        val edgeType = when (style.edge) {
            "dropShadow" -> androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
            "raised" -> androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_RAISED
            "depressed" -> androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_DEPRESSED
            "none" -> androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_NONE
            else -> androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE
        }
        sv.setStyle(
            androidx.media3.ui.CaptionStyleCompat(
                fg,
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
                edgeType,
                android.graphics.Color.BLACK,
                null,
            ),
        )
        sv.setFractionalTextSize(0.0533f * style.scale.coerceIn(0.5f, 2.5f))
    }
}

/**
 * Applies the frame-rate cap setting to the player's own surface (API 30+).
 *
 * Without this the setting was a ghost: it is offered in Settings *and* in the
 * player's Speed tab, but nothing ever told the display about it. "auto" clears
 * the hint so the panel follows the source on its own.
 */
private fun applyFrameRateCap(view: PlayerView, cap: String) {
    if (android.os.Build.VERSION.SDK_INT < 30) return
    val sv = view.videoSurfaceView as? android.view.SurfaceView ?: return
    // SurfaceView does not carry the frame-rate API; the surface it holds does.
    val surface = sv.holder.surface ?: return
    if (!surface.isValid) return
    val fps = cap.toFloatOrNull()
    if (fps == null) {
        // clearFrameRate is API 34; below it there is no hint to clear.
        if (android.os.Build.VERSION.SDK_INT >= 34) surface.clearFrameRate()
    } else {
        surface.setFrameRate(fps, android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
    }
}

/**
 * Rewrites every external subtitle file shifted by [deltaMs] and asks the
 * player to rebuild.
 *
 * This is the VLC-style subtitle delay, scoped honestly: Media3 has no timing
 * offset for a `SubtitleConfiguration`, so the only place a delay can live is
 * the text itself. Files this app owns (imported / downloaded) are rewritten in
 * place; provider-hosted URLs are not touched and report false.
 *
 * The running total is tracked in [PlaybackSession.subDelayMs] because each
 * call shifts the file that is already shifted — the deltas are cumulative.
 */
private fun applySubDelay(deltaMs: Long, onChanged: () -> Unit): Boolean {
    var changed = false
    PlaybackSession.externalSubs = PlaybackSession.externalSubs.map { e ->
        if (shiftSubtitleFile(e.uri, deltaMs)) {
            changed = true
            e
        } else e
    }
    if (changed) {
        PlaybackSession.subDelayMs += deltaMs
        PlaybackSession.subsRevision++
        onChanged()
    }
    return changed
}

/** Shifts timestamps in a local subtitle file in place; false if not shiftable. */
private fun shiftSubtitleFile(uri: String, deltaMs: Long): Boolean {
    val u = android.net.Uri.parse(uri)
    if (u.scheme != "file") return false
    val path = u.path ?: return false
    val f = java.io.File(path)
    if (!f.isFile) return false
    return runCatching {
        val text = f.readText()
        val shifted = shiftSubtitleTimes(text, deltaMs)
        if (shifted == text) {
            false
        } else {
            f.writeText(shifted)
            true
        }
    }.getOrDefault(false)
}

// SRT "00:00:01,000", VTT "00:00:01.000" / "00:01.000", ASS "0:00:01.00".
// The fraction width is preserved so ASS centiseconds stay centiseconds.
private val SUB_TIME = Regex(
    """(?:(?<hh>\d{1,3}):)?(?<mm>\d{1,2}):(?<ss>\d{2})[,.](?<frac>\d{1,3})""",
)

private fun shiftSubtitleTimes(text: String, deltaMs: Long): String =
    SUB_TIME.replace(text) { m ->
        // Indexed groups, not m.groups["name"]: MatchGroupCollection#get(String)
        // is API 26. The pattern keeps its names for readability.
        val values = m.groupValues
        val hh = values[1].toLongOrNull() ?: 0L
        val mm = values[2].toLong()
        val ss = values[3].toLong()
        val fracRaw = values[4]
        val fracMs = when (fracRaw.length) {
            1 -> fracRaw.toLong() * 100
            2 -> fracRaw.toLong() * 10
            else -> fracRaw.toLong()
        }
        var total = hh * 3_600_000 + mm * 60_000 + ss * 1000 + fracMs + deltaMs
        if (total < 0) total = 0
        val sep = if (m.value.contains(',')) ',' else '.'
        val fracOut = when (fracRaw.length) {
            1 -> (total % 1000) / 100
            2 -> (total % 1000) / 10
            else -> total % 1000
        }.toString().padStart(fracRaw.length, '0')
        val mOut = "%02d".format((total / 60_000) % 60)
        val sOut = "%02d".format((total / 1000) % 60)
        if (values[1].isNotEmpty()) {
            "${total / 3_600_000}:$mOut:$sOut$sep$fracOut"
        } else {
            "${total / 60_000}:$sOut$sep$fracOut"
        }
    }

/**
 * Preferred-audio language codes. Both the 2-letter and 3-letter form are
 * supplied because providers label tracks inconsistently ("hi" vs "hin").
 * Media3 normalises them and falls back to the source's default if neither
 * exists.
 */
private fun preferredAudioCodes(value: String): Array<String> = when (value.lowercase()) {
    "hi", "hin", "hindi" -> arrayOf("hi", "hin")
    "en", "eng", "english" -> arrayOf("en", "eng")
    else -> emptyArray()
}

/**
 * Matches both real language tags and the label providers actually ship.
 * ExoPlayer leaves [Format.language] null/und when the container does not
 * declare it, even though the label says "Hindi" or "हिंदी".
 */
private fun audioTrackMatches(format: Format, preference: String): Boolean {
    val want = preference.lowercase()
    val hindi = want == "hi" || want == "hin" || want == "hindi"
    val english = want == "en" || want == "eng" || want == "english"
    if (!hindi && !english) return false
    val lang = format.language?.trim()?.lowercase().orEmpty()
    val label = format.label?.trim()?.lowercase().orEmpty()
    val labelMatch = if (hindi) {
        label.contains("hindi") || label.contains("हिंदी") || label.contains("हिन्दी")
    } else {
        label.contains("english") || label.contains("अंग्रेज़ी") || label.contains("अंग्रेजी")
    }
    if (labelMatch) return true
    return if (hindi) {
        lang == "hi" || lang == "hin" || lang.startsWith("hi-") || lang.startsWith("hi_")
    } else {
        lang == "en" || lang == "eng" || lang.startsWith("en-") || lang.startsWith("en_")
    }
}

private suspend fun saveProgress(pos: Long, dur: Long, sync: Boolean = false) {
    runCatching {
        val ep = PlaybackSession.episodes.getOrNull(PlaybackSession.startIndex)
        // Save the link playback actually used, not the post/detail page that
        // opened the title. Continue Watching calls getStream directly with
        // this value; the post link is only an input to getMeta. Storing the
        // post link here was why resuming failed with "Blocked private host"
        // while the same title played from its feed.
        val playable = ep?.link?.takeIf { it.isNotBlank() }
            ?: PlaybackSession.pendingLink
        val title = PlaybackSession.title.ifBlank { PlaybackSession.pendingTitle }
        val episodeTitle = ep?.title ?: PlaybackSession.pendingEpisodeTitle
        val provider = ServiceLocator.providers.active()?.ext?.value.orEmpty()
        val mediaType = PlaybackSession.info?.type
            ?.takeIf { it.isNotBlank() }
            ?: PlaybackSession.pendingType
        ServiceLocator.history.upsert(
            WatchEntry(
                mediaId = playable.ifBlank { return },
                title = title,
                episodeTitle = episodeTitle,
                posterUrl = PlaybackSession.posterUrl.ifBlank { PlaybackSession.pendingPoster },
                positionMs = pos, durationMs = dur, updatedAt = System.currentTimeMillis(),
                link = playable,
                provider = provider,
                episodeIndex = PlaybackSession.startIndex,
                mediaType = mediaType,
                // One row per title/episode across server, quality and URL
                // changes. The link is mutable playback state, not identity.
                historyKey = tv.vega.tv.data.history.WatchHistoryStore.keyOf(
                    provider, title, episodeTitle, PlaybackSession.startIndex,
                ),
                // Keep every known server/quality and the movie quality cards
                // so a resume offers the whole list, not only the last pick.
                streams = PlaybackSession.streams,
                qualityLinks = PlaybackSession.qualityAlternates,
                lastStreamKey = PlaybackSession.playingStreamKey,
            ),
        )
        // A periodic checkpoint is a local DataStore write only. Publishing a
        // sync manifest every five seconds made file I/O and shared-folder work
        // compete with the decoder; publish once, when playback ends.
        if (sync) ServiceLocator.syncSoon()
    }
}

private fun saveProgressSync(pos: Long, dur: Long) {
    // Fire-and-forget from onDispose (no scope): use a daemon thread.
    Thread {
        runCatching {
            kotlinx.coroutines.runBlocking { saveProgress(pos, dur, sync = true) }
        }
    }.apply { isDaemon = true }.start()
}

private fun openExternal(ctx: android.content.Context, sel: VegaStream) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndTypeAndNormalize(Uri.parse(sel.link), "video/*")
            putExtra("title", PlaybackSession.title)
            sel.headers.forEach { (k, v) -> putExtra(k, v) }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(Intent.createChooser(intent, "Play with"))
    }
}
