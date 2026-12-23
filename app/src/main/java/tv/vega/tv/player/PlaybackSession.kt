package tv.vega.tv.player

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import tv.vega.tv.data.model.EpisodeItem
import tv.vega.tv.data.model.SeasonEntry
import tv.vega.tv.data.model.VegaInfo
import tv.vega.tv.data.model.VegaStream

object PlaybackSession {
    private val _playerActive = MutableStateFlow(false)
    val playerActiveFlow: StateFlow<Boolean> = _playerActive

    /** True while the player screen is alive; background provider work checks it. */
    var playerActive: Boolean
        get() = _playerActive.value
        set(value) {
            _playerActive.value = value
        }

    private val _playbackRequested = MutableStateFlow(false)
    val playbackRequestedFlow: StateFlow<Boolean> = _playbackRequested

    /**
     * Set the instant a card or Continue Watching entry is opened, before the
     * route changes. Feed refreshes, provider updates and the hidden provider
     * WebView must stop as soon as the user commits to watching, not when the
     * player screen finally composes.
     */
    var playbackRequested: Boolean
        get() = _playbackRequested.value
        set(value) {
            _playbackRequested.value = value
        }

    // Cheap handoff without parcelables (weak devices, large episode lists).
    var pendingLink: String = ""
    var pendingTitle: String = ""
    var pendingPoster: String = ""
    var pendingType: String = ""
    var pendingEpisodeTitle: String = ""
    /**
     * Legacy Continue Watching fallback. Older builds saved the post/detail
     * page URL in [pendingLink]; this keeps that page so a failed getStream can
     * resolve it through getMeta once and retry with a real stream link.
     * Cleared as soon as [set] starts a normal detail playback.
     */
    var pendingFallbackLink: String = ""
    // "author:value" (or just the provider value) the pending link belongs to.
    // A mixed Home page can show rows from several providers; Detail must
    // activate this provider before resolving the link, or the same URL is
    // asked of the wrong site and a different title comes back.
    var pendingProvider: String = ""
    // External subtitles added mid-session (search/file). Player merges them
    // into the MediaItem and rebuilds on change (position preserved).
    var externalSubs: List<ExternalSub> = emptyList()
    var subsRevision: Int = 0
    // Cumulative subtitle delay applied to the external files (positive = the
    // subtitles were moved later in time). The files themselves carry the
    // shift; this is the running total shown in the UI and undone by Reset.
    var subDelayMs: Long = 0L

    var title: String = ""
    var posterUrl: String = ""
    var episodes: List<EpisodeItem> = emptyList()
    var startIndex: Int = 0
    var resumePositionMs: Long = 0L
    var info: VegaInfo? = null
    // For movies the provider often models each quality as its own "season"
    // entry instead of as a stream rendition. Those links are alternatives to
    // the currently playing item, so the player's Quality tab lists them.
    var qualityAlternates: List<QualityLink> = emptyList()
    /**
     * The server/quality list the player is actually showing. History saves
     * this whole list, not just the playing link, so a resume can offer every
     * server instead of only the last one.
     */
    var streams: List<VegaStream> = emptyList()
    /**
     * Streams restored from a Continue Watching row. They are merged with the
     * fresh provider resolve (fresh links win) and used as a fallback when the
     * provider call fails, so an expiring mirror URL never strands a resume.
     */
    var savedStreams: List<VegaStream> = emptyList()
    /** Server+quality that was playing; fresh URLs may differ. */
    var preferredStreamKey: String = ""
    /** Updated by the player for the stream actually on screen. */
    var playingStreamKey: String = ""
    /**
     * When Pixeldrain last throttled playback in this process. Its free quota
     * is per IP over a sliding 24 h window; once spent, downloads are throttled
     * instead of refused, so a stall is the only signal. While recent, the app
     * stops preferring Pixeldrain for automatic picks.
     */
    var pixeldrainThrottledAt: Long = 0L

    fun set(
        title: String,
        posterUrl: String,
        episodes: List<EpisodeItem>,
        index: Int,
        info: VegaInfo? = null,
        qualityAlternates: List<QualityLink> = emptyList(),
    ) {
        val chosen = if (episodes.isEmpty()) 0 else index.coerceIn(episodes.indices)
        // A movie's "episode cards" are quality renditions of the same film,
        // not a playlist. Keeping them as episodes made Prev/Next and auto-next
        // jump between 4K and 1080p copies; the rendition list belongs in
        // [qualityAlternates], which switches the one playing link in place.
        // The alternates are the caller's own determination that the page's
        // cards are renditions, so they collapse the deck even when the
        // provider's shape defeats [isMovieInfo].
        val qualityDeck = episodes.size > 1 &&
            (qualityAlternates.size > 1 || isMovieInfo(info))
        this.title = title
        this.posterUrl = posterUrl
        // A normal detail playback supersedes any legacy resume fallback.
        this.pendingFallbackLink = ""
        this.episodes = if (qualityDeck) listOf(episodes[chosen]) else episodes
        this.startIndex = if (qualityDeck) 0 else chosen
        this.resumePositionMs = 0L
        this.info = info
        this.pendingType = info?.type.orEmpty()
        this.pendingEpisodeTitle = ""
        this.qualityAlternates = qualityAlternates
        this.streams = emptyList()
        this.savedStreams = emptyList()
        this.preferredStreamKey = ""
        this.playingStreamKey = ""
    }
}

/**
 * Resolution tier of a provider quality card, coarse enough to rank mixed
 * wording ("4K", "2160p", "UHD") the same.
 */
fun qualityTier(label: String): Int {
    val l = label.lowercase()
    // No trailing word boundary: "1080p60" and "4k60" are resolutions too.
    // Highest tier wins, so "4K (upscaled from 1080p)" is still 4K.
    return when {
        Regex("""\b(?:8k|4320)""").containsMatchIn(l) -> 6
        Regex("""\b(?:4k|2160|uhd)""").containsMatchIn(l) -> 5
        Regex("""\b(?:1440|qhd|2k)""").containsMatchIn(l) -> 4
        Regex("""\b(?:1080|fhd|full ?hd)""").containsMatchIn(l) -> 3
        Regex("""\b720""").containsMatchIn(l) -> 2
        Regex("""\b(?:576|480|360)""").containsMatchIn(l) -> 1
        else -> 0
    }
}

/** Size in megabytes named by a card ("80.2GB", "1.4 GiB", "700MB"), or 0. */
fun qualitySizeMb(label: String): Int {
    val m = Regex("""(\d+(?:[.,]\d+)?)\s*(tb|tib|gb|gib|mb|mib)""", RegexOption.IGNORE_CASE)
        .find(label) ?: return 0
    val value = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return 0
    val unit = m.groupValues[2].lowercase()
    return when {
        unit.startsWith("t") -> (value * 1_000_000).toInt()
        unit.startsWith("g") -> (value * 1_000).toInt()
        else -> value.toInt()
    }
}

/** Bigger is better: resolution dominates, file size breaks ties. */
fun qualityScore(label: String): Int =
    qualityTier(label) * 1_000_000 + qualitySizeMb(label).coerceIn(0, 999_999)

/** One provider-named rendition of the same title, as a whole alternate link. */
@Serializable
data class QualityLink(val label: String, val link: String)

/** "S01E02" / "Episode 12" — a title that names an episode, not a rendition. */
private val EPISODE_TITLE =
    Regex("""(?i)\b(?:s\d{1,3}\s*[._\- ]?\s*e\d{1,3}|episode[\s._\-]*\d{1,4}|ep[\s._\-]*\d{1,4})\b""")

/** A label that names a rendition (a resolution or a file size). */
private fun namesRendition(label: String): Boolean =
    qualityTier(label) > 0 || qualitySizeMb(label) > 0

/**
 * The exact title the detail page prints on a movie's rendition card.
 *
 * The player's Quality list and the detail page both call this, so the label
 * the viewer chose is the label the player shows. The release heading is the
 * fullest name the provider gives ("Spider-Man (2021) 2160p HDR IMAX 82GB"), so
 * it wins whenever it names a rendition; a card title is used when it is the
 * richer one, and the bare `quality` field ("2160p") is the last resort.
 */
fun movieCardLabel(season: SeasonEntry, cardTitle: String): String {
    val card = cardTitle.trim()
    val heading = season.title.trim()
    val quality = season.quality?.trim().orEmpty()
    // The heading wins when it names a rendition and the card either names
    // none ("Movie", "Download") or is contained in the fuller heading
    // ("1080p" → "Spider-Man (2021) 1080p HDR 20GB").
    if (heading.isNotBlank() && namesRendition(heading) &&
        (card.isBlank() || !namesRendition(card) || heading.contains(card, true))
    ) {
        return heading
    }
    if (card.isNotBlank()) return card
    if (heading.isNotBlank()) return heading
    return quality
}

/**
 * Whether a title is a movie, including the providers that leave `type` blank.
 *
 * The structural signal is the episode list: a show names one (`episodesLink`)
 * for the seasons it publishes, while a movie's linkList is a deck of
 * renditions. Counting the cards instead of requiring exactly one link per
 * entry is what keeps a provider that lists two servers per quality a movie.
 * A deck whose titles name episodes ("S01E02") is a show, never a movie.
 */
fun isMovieInfo(info: VegaInfo?): Boolean {
    if (info == null) return false
    if (info.type.equals("movie", true)) return true
    if (info.type.isNotBlank()) return false
    val list = info.linkList
    if (list.isEmpty()) return false
    if (list.any { !it.episodesLink.isNullOrBlank() }) return false
    if (list.any { season -> season.directLinks.any { EPISODE_TITLE.containsMatchIn(it.title) } }) {
        return false
    }
    return list.sumOf { season -> season.directLinks.count { it.link.isNotBlank() } } >= 2
}

/**
 * Movie quality cards → player Quality entries.
 *
 * Every label comes from [movieCardLabel], the same function the detail page
 * uses for its cards, so the player shows the whole card title ("4K HDR REMUX
 * HEVC IMAX 80.2GB") rather than the stream's bare `quality` ("2160p"). A show
 * is excluded by its episode lists (or by card titles that name episodes); an
 * explicit `type = movie` always qualifies. The result is ordered best-first:
 * resolution tier, then file size.
 */
fun qualityLinksOf(info: VegaInfo?): List<QualityLink> {
    if (info == null) return emptyList()
    // A show's link list is episodes, never renditions of one title. Without
    // this guard a series whose episode cards were named "Episode-01 4.08 GB"
    // (no SxxEyy) had every episode listed in the player's Quality tab.
    if (info.type.isNotBlank() && !info.type.equals("movie", true)) return emptyList()
    val list = info.linkList
    if (list.isEmpty()) return emptyList()
    val explicitMovie = info.type.equals("movie", true)
    if (!explicitMovie) {
        if (list.any { !it.episodesLink.isNullOrBlank() }) return emptyList()
        if (list.any { season ->
                season.directLinks.any { EPISODE_TITLE.containsMatchIn(it.title) }
            }
        ) {
            return emptyList()
        }
    }
    return list.flatMap { season ->
        season.directLinks.mapNotNull { d ->
            val link = d.link.trim()
            if (link.isBlank()) return@mapNotNull null
            val label = movieCardLabel(season, d.title)
            if (label.isBlank()) null else QualityLink(label, link)
        }
    }.distinctBy { it.link }
        .sortedWith(
            compareByDescending<QualityLink> { qualityTier(it.label) }
                .thenByDescending { qualitySizeMb(it.label) },
        )
}
