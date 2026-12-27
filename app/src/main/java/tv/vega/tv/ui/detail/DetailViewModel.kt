package tv.vega.tv.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import tv.vega.tv.data.ServiceLocator
import tv.vega.tv.data.diag.DiagLog
import tv.vega.tv.data.model.EpisodeItem
import tv.vega.tv.data.model.VegaInfo
import tv.vega.tv.data.providers.isTimeoutFailure
import tv.vega.tv.data.providers.readableProviderError
import tv.vega.tv.player.PlaybackSession
import tv.vega.tv.player.qualityScore
import tv.vega.tv.ui.common.UiState
import tv.vega.tv.ui.common.episodeNumber
import tv.vega.tv.ui.common.seasonNumberFromTitle

data class ResolvedSeason(
    val title: String,
    val episodes: List<EpisodeItem>,
    val seasonKey: String = "",
    val seasonLabel: String = "",
    val seasonNumber: Int? = null,
    /** True until the per-season episode fetch for this row has landed. */
    val pending: Boolean = false,
)

/** One season tab ("S1", "S2", …) and the provider entries that belong to it. */
data class SeasonGroup(
    val key: String,
    val label: String,
    val number: Int?,
)

data class DetailData(
    val info: VegaInfo,
    val seasons: List<ResolvedSeason>,
    val seasonGroups: List<SeasonGroup> = emptyList(),
)

/**
 * Season number from the names providers actually publish: "Season 1", "S01",
 * "1st Season", or a bare "2". Returns null for specials/collections so they
 * stay distinct instead of being folded into an unrelated tab.
 */
private val SEASON_NUMBER = Regex(
    """(?i)(?:\bseason\s*0*(\d{1,3})\b|\bs\s*0*(\d{1,3})\b|\b0*(\d{1,3})\s*(?:st|nd|rd|th)?\s*season\b)""",
)
private val BARE_SEASON_NUMBER = Regex("""^\s*0*(\d{1,3})\s*$""")

internal fun seasonNumberOf(title: String): Int? {
    val fromPhrase = SEASON_NUMBER.find(title)
        ?.groupValues
        ?.drop(1)
        ?.firstOrNull { it.isNotBlank() }
        ?.toIntOrNull()
    if (fromPhrase != null) return fromPhrase
    return BARE_SEASON_NUMBER.find(title)?.groupValues?.get(1)?.toIntOrNull()
}

private data class SeasonIdentity(
    val key: String,
    val label: String,
    val number: Int?,
)

private fun identityOf(season: tv.vega.tv.data.model.SeasonEntry): SeasonIdentity {
    val title = season.title.trim()
    val number = seasonNumberOf(title)
    return if (number != null) {
        SeasonIdentity("season:$number", "S$number", number)
    } else {
        val label = title.ifBlank { "All" }
        SeasonIdentity("title:" + label.lowercase(), label, null)
    }
}

class DetailViewModel : ViewModel() {
    private val _state = MutableStateFlow<UiState<DetailData>>(UiState.Loading)
    val state: StateFlow<UiState<DetailData>> = _state
    private val _wafUrl = MutableStateFlow<String?>(null)
    val wafUrl: StateFlow<String?> = _wafUrl

    init { load() }

    /**
     * The in-flight load, so a second `load()` (the user pressed Retry, or
     * solved a challenge and the screen reloaded) cancels the first.
     *
     * Without this both coroutines run to completion and whichever finishes
     * *last* writes `_state` — so a slow first load can overwrite the result of
     * the retry the user is currently watching, and the screen shows stale data
     * with no way to tell.
     */
    private var loadJob: Job? = null

    /** Distinguishes the newest load from a superseded one still unwinding. */
    private var loadSeq = 0L

    /**
     * Stop a load the viewer has moved on from. Called right before playback:
     * a show's season resolution can take seconds after the detail page is
     * already on screen, and those provider calls would compete with the video
     * for the box's CPU and the network the moment Play is pressed.
     */
    fun cancelPending() {
        loadJob?.cancel()
    }

    fun load() {
        _wafUrl.value = null
        loadJob?.cancel()
        // Captured now, not inside the coroutine: a second card tapped while
        // this one is still resolving overwrites the global pending handoff,
        // and reading it later would load the other title's page.
        val link = PlaybackSession.pendingLink
        val providerRef = PlaybackSession.pendingProvider
        val seq = ++loadSeq
        loadJob = viewModelScope.launch {
            _state.value = UiState.Loading
            if (link.isBlank()) {
                _state.value = UiState.Error("Nothing selected")
                return@launch
            }
            // Snapshot before activating/resolving so a failure report shows the
            // persisted provider state the user actually had.
            val stateBefore = runCatching {
                val pm = ServiceLocator.providers
                Triple(
                    pm.store.activeRef(),
                    pm.installed().map { "${it.source.author}:${it.value}" },
                    pm.active()?.let { "${it.ext.source.author}:${it.ext.value}" },
                )
            }.getOrNull()
            runCatching {
                // The link belongs to the provider it was listed under. Single-
                // provider rows carry their ref too now, so this repairs a
                // missing/stale active record in addition to mixed views.
                if (providerRef.isNotBlank()) runCatching {
                    ServiceLocator.providers.activate(providerRef)
                }
                val info = ServiceLocator.repository.meta(link)
                // TMDB enrich when the user set a key (mirrors web
                // useEnhancedMetadata; provider data stands alone otherwise).
                val enriched = runCatching {
                    val key = ServiceLocator.settings.snapshotKey()
                    val imdb = info.imdbId.orEmpty()
                    if (key.isBlank() || imdb.isBlank() || info.populateMeta == false) info
                    else tv.vega.tv.data.tmdb.TmdbApi.enrich(imdb, info.type, key)?.let { m ->
                        info.copy(
                            title = info.title.ifBlank { m.title },
                            synopsis = info.synopsis.ifBlank { m.overview },
                            rating = info.rating?.ifBlank { m.rating } ?: m.rating.ifBlank { null },
                            image = info.image.ifBlank { m.backdrop.ifBlank { m.poster } },
                            poster = info.poster?.ifBlank { m.poster } ?: m.poster.ifBlank { null },
                            tags = (info.tags + m.genres).distinct().take(6),
                        )
                    } ?: info
                }.getOrDefault(info)
                // Same as web SeasonList: resolve episodesLink per season in
                // parallel, keep directLinks as-is. Failures keep the season
                // with whatever resolved (never drop the whole page).
                //
                // A show with ten seasons and `episodesLink` on every one of them
                // is ten separate sandboxed network calls, and `awaitAll` on the
                // lot means the page shows *nothing at all* — not the backdrop,
                // not the title, not the Play button — until the slowest season
                // finishes. Worse, every one of those calls takes the invoke
                // mutex, so they run one at a time: ten seasons could be a
                // several-minute blank screen on a weak box. The header is
                // published as soon as `meta` returns and each season fills in
                // when it lands, which is also what the mobile app does.
                // A movie's linkList entries are its quality renditions, not
                // seasons. Highest resolution/size first, so the page (and the
                // Play button, which takes the first card) starts on the best
                // copy the provider offers.
                val movie = tv.vega.tv.player.isMovieInfo(enriched)
                // Best rendition first, for shows too: a series commonly lists
                // the same season once per quality (16 rows of "S01 … 2160p /
                // 1080p / 720p" for one show) and the provider's own order put
                // 720p above 4K. Seasons keep their order; entries that share a
                // season number are ranked by quality, then file size.
                fun renditionScore(season: tv.vega.tv.data.model.SeasonEntry): Int =
                    qualityScore(
                        season.quality?.trim().orEmpty()
                            .ifBlank { season.title.trim() }
                            .ifBlank { season.directLinks.firstOrNull()?.title.orEmpty() },
                    )
                val ordered = if (movie) {
                    enriched.linkList.sortedByDescending { renditionScore(it) }
                } else {
                    enriched.linkList.sortedWith(
                        compareBy<tv.vega.tv.data.model.SeasonEntry>(
                            { identityOf(it).number ?: Int.MAX_VALUE },
                            { -renditionScore(it) },
                        ),
                    )
                }
                val emptyTitle = if (movie) "Qualities" else "Episodes"
                // Shape-2 movies name the rendition in `quality`, not `title`.
                val headerOf: (tv.vega.tv.data.model.SeasonEntry) -> String = { season ->
                    season.title.trim()
                        .ifBlank { season.quality?.trim().orEmpty() }
                        .ifBlank { emptyTitle }
                }
                // Providers commonly publish one linkList entry per
                // season+quality ("Season 1 · 1080p", "Season 1 · 720p", …).
                // Rendering every entry as its own row produced 25 rows for a
                // five-season show. Keep each entry (its links are distinct)
                // but tag it with the season tab it belongs to; the screen shows
                // only the selected tab.
                val identities = ordered.map { identityOf(it) }
                val groups = if (movie) {
                    emptyList()
                } else {
                    identities.distinctBy { it.key }
                        .sortedWith(
                            compareBy(
                                { it.number == null },
                                { it.number ?: Int.MAX_VALUE },
                                { it.label.lowercase() },
                            ),
                        )
                        .map { SeasonGroup(it.key, it.label, it.number) }
                }
                val showSeasonPicker = groups.size > 1
                fun rowTitle(index: Int, season: tv.vega.tv.data.model.SeasonEntry): String {
                    val base = headerOf(season)
                    if (!showSeasonPicker) return base
                    // Inside a season tab the quality is the useful row label;
                    // repeating "Season 1" on every row hides which copy is
                    // which. Entries without a quality keep their own title.
                    return season.quality?.trim().orEmpty().ifBlank { base }
                }
                val seasons = ordered.mapIndexed { index, season ->
                    val id = if (movie) SeasonIdentity("", "", null) else identities[index]
                    ResolvedSeason(
                        title = rowTitle(index, season),
                        episodes = emptyList(),
                        seasonKey = id.key,
                        seasonLabel = id.label,
                        seasonNumber = id.number,
                        pending = true,
                    )
                }
                _state.value = UiState.Success(DetailData(enriched, seasons, groups))
                val resolved = seasons.map { it }.toMutableList()
                val jobs = ordered.mapIndexed { index, season ->
                    async {
                        // A series can carry both an `episodesLink` and
                        // `directLinks`: the first is the episode list, the
                        // second a set of watch/download servers. The mobile app
                        // renders the episode list and only falls back to
                        // directLinks when it resolved nothing — using
                        // directLinks first turned four servers into "EP 1–4".
                        val raw = if (movie) {
                            season.directLinks.map { d ->
                                // The card label comes from the same function the
                                // player's Quality list uses, so the label the
                                // viewer picks is exactly the label the player
                                // shows. A card titled "Movie" or "Download"
                                // falls back to the release heading, never to a
                                // bare "2160p".
                                EpisodeItem(
                                    title = tv.vega.tv.player.movieCardLabel(season, d.title),
                                    link = d.link,
                                    image = d.image,
                                    // A movie's intro/outro can arrive on the
                                    // rendition card itself; dropping it here
                                    // is what left direct-link playback with no
                                    // skip button.
                                    skip = d.skip,
                                    skips = d.skips,
                                )
                            }.filter { it.link.isNotBlank() }
                        } else {
                            val listed = season.episodesLink
                                ?.takeIf { it.isNotBlank() }
                                ?.let { url ->
                                    runCatching {
                                        val pm = ServiceLocator.providers
                                        val a = pm.active()
                                            ?: return@runCatching emptyList<EpisodeItem>()
                                        pm.getEpisodes(a, url)
                                    }.getOrDefault(emptyList())
                                        .filter { it.link.isNotBlank() }
                                        .mapIndexed { i, e -> e.copy(number = i + 1) }
                                }
                                .orEmpty()
                            listed.ifEmpty {
                                // Provider link groups, in provider order. No
                                // position number: these entries are often
                                // server names ("HubCloud", "Mega"), and a card
                                // that invents "EP 1" for a server is lying.
                                // A real episode title still yields its number.
                                season.directLinks.mapNotNull { d ->
                                    val title = d.title.trim()
                                    if (title.isEmpty() || d.link.isBlank()) null
                                    else EpisodeItem(
                                        title = title,
                                        link = d.link,
                                        image = d.image,
                                        skip = d.skip,
                                        skips = d.skips,
                                    )
                                }
                            }
                        }
                        val eps = if (movie) {
                            // Quality cards: best-first, matching the player's
                            // Quality list.
                            raw.sortedByDescending { qualityScore(it.title) }
                        } else {
                            // Providers list newest-first often enough that the
                            // first card used to be the last episode. Titles
                            // that name a season and episode are sorted by that
                            // pair; titles without one keep the provider's order
                            // (the sort is stable, so equal keys never move).
                            //
                            // Season comes first because one detail can carry
                            // every season as a flat list ("S01E01…, S02E01…"):
                            // ordering by episode number alone interleaved them
                            // as S1E1, S2E1, S3E1, S1E2.
                            raw.sortedWith(
                                compareBy(
                                    { seasonNumberFromTitle(it.title) ?: 0 },
                                    { episodeNumber(it).toIntOrNull() ?: Int.MAX_VALUE },
                                ),
                            )
                        }
                        val id = if (movie) SeasonIdentity("", "", null) else identities[index]
                        resolved[index] = ResolvedSeason(
                            title = rowTitle(index, season),
                            episodes = eps,
                            seasonKey = id.key,
                            seasonLabel = id.label,
                            seasonNumber = id.number,
                        )
                        // Publish each season as it arrives. Guarded by the
                        // cancellation check below so a load the user has
                        // already walked away from does not write over the
                        // result of the retry they are now watching.
                        if (isActive) {
                            _state.value = UiState.Success(DetailData(enriched, resolved.toList(), groups))
                        }
                    }
                }
                jobs.awaitAll()
                DetailData(enriched, resolved.toList(), groups)
            }.onSuccess { st ->
                if (seq != loadSeq) return@launch
                // The progressive publish above already drew this; re-emitting is
                // harmless and covers the case where nothing was in flight.
                _state.value = UiState.Success(st)
            }
                .onFailure { e ->
                    // A cancelled load is the user having moved on, not a
                    // failure to report. A sandbox timeout is also a
                    // CancellationException, but it is a real provider failure:
                    // swallowing it left the screen on Loading forever.
                    if (e is CancellationException && !isTimeoutFailure(e)) return@launch
                    if (seq != loadSeq) return@launch
                    // Detail failures used to be invisible everywhere on the
                    // device. Record the provider state and exception chain so
                    // Settings > Diagnostics can show them.
                    runCatching {
                        DiagLog.noteDetail(
                            ServiceLocator.appContext,
                            failureReport(e, link, providerRef, stateBefore),
                        )
                    }
                    if (e is tv.vega.tv.data.providers.ProviderManager.WafRequired) {
                        _wafUrl.value = e.url.ifBlank { null }
                        _state.value = UiState.Error("Challenge required at ${e.host.ifBlank { "provider" }}")
                    } else {
                        _state.value = UiState.Error(
                            readableProviderError(e, fallback = "Could not load this title. Try again."),
                        )
                    }
                }
        }
    }

    /**
     * One-screen forensic summary for a failed detail load: what was asked,
     * which provider identity was stored/resolved before and after, and what
     * the sandbox last said. Written to [DiagLog.LAST_DETAIL].
     */
    private suspend fun failureReport(
        e: Throwable,
        link: String,
        providerRef: String,
        before: Triple<String?, List<String>, String?>?,
    ): String {
        val pm = ServiceLocator.providers
        val storedAfter = runCatching { pm.store.activeRef() }.getOrNull()
        val activeAfter = runCatching { pm.active() }.getOrNull()
            ?.let { "${it.ext.source.author}:${it.ext.value}" }
        val installedAfter = runCatching {
            pm.installed().map { "${it.source.author}:${it.value}" }
        }.getOrNull()
        val causes = generateSequence(e) { it.cause }.take(6).joinToString(" <- ") {
            "${it.javaClass.name}: ${(it.message ?: "").take(200)}"
        }
        val jsTrace = pm.js.traceSnapshot().takeLast(6).joinToString(" | ") { it.take(180) }
        return buildString {
            appendLine("stage=detail.load")
            appendLine("error=$causes")
            appendLine("link=${link.take(180)}")
            appendLine("pendingProvider=${providerRef.ifBlank { "(blank)" }}")
            appendLine(
                "persistedActiveRef(before)=" +
                    (before?.let { it.first ?: "(none)" } ?: "(unread)"),
            )
            appendLine("installed(before)=${before?.second?.joinToString().orEmpty().ifBlank { "(none)" }}")
            appendLine("resolvedActive(before)=${before?.let { it.third ?: "(none)" } ?: "(unread)"}")
            appendLine("persistedActiveRef(after)=${storedAfter ?: "(none)"}")
            appendLine("installed(after)=${installedAfter?.joinToString().orEmpty().ifBlank { "(none)" }}")
            appendLine("resolvedActive(after)=${activeAfter ?: "(none)"}")
            appendLine("js.lastError=${pm.js.lastError ?: "(none)"}")
            if (jsTrace.isNotBlank()) appendLine("js.trace=${jsTrace.take(600)}")
        }.trim().take(1_900)
    }
}
