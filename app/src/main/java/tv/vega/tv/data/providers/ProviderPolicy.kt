package tv.vega.tv.data.providers

import java.text.Normalizer
import java.util.Locale

/**
 * Provider-list policy: adult sources are not offered, installed, activated or
 * updated.
 *
 * This is deliberately narrower than [tv.vega.tv.data.repo.FamilyFilter], which
 * also removes adult *titles* from a mixed feed. A provider name is a brand,
 * not a synopsis, so only the identity fields are inspected:
 * `value`, `display_name`, `path` and `icon`.
 *
 * Matching is token/phrase based after normalisation ("xHamster", "x-hamster"
 * and "X Hamster" all become "x hamster"). The brand list covers the sites
 * providers are actually built from; the generic tokens cover a custom source
 * that names itself plainly. Broad regional words that can belong to a
 * legitimate catalog ("desi", "mallu", "bold") are intentionally absent: a
 * false positive would hide a working provider.
 */
internal object ProviderPolicy {
    /** Adult site brands, including the default manifest's three entries. */
    private val BLOCKED_BRANDS = setOf(
        "pornhub", "xhamster", "xvideos", "xnxx", "redtube", "youporn",
        "spankbang", "brazzers", "bangbros", "realitykings", "mofos",
        "naughtyamerica", "onlyfans", "missav", "javhd", "javbus", "javdb",
        "javmost", "sexvid", "porntrex", "hqporner", "eporner", "beeg",
        "tube8", "txxx", "thumbzilla", "youjizz", "drtuber", "motherless",
        "nhentai", "hanime", "hentaihaven", "rule34", "e621",
        "adultflix", "sexflix", "pornflix",
    )

    /** Unambiguous adult words. Matched as whole tokens, never substrings. */
    private val BLOCKED_TOKENS = setOf(
        "porn", "porno", "pornography", "pornstar", "pornstars",
        "xxx", "nsfw", "hentai", "erotic", "erotica", "fetish", "bdsm",
        "milf", "dilf", "camgirl", "camsex", "sexcam", "onlyfans",
        "nudes", "naked", "adult", "sex", "sexual",
        "orgy", "orgasm", "orgasms", "threesome", "creampie", "gangbang",
        "blowjob", "handjob", "masturbation", "escort", "brothel",
        "striptease", "voyeur", "swinger", "swingers", "cuckold",
        "dominatrix", "prostitute", "prostitution", "xrated",
        "anal", "cumshot", "deepthroat", "pussy", "tits", "boobs",
        "nipple", "nipples", "vagina", "penis", "busty", "sensual",
        "seduction", "lingerie", "kamasutra", "paraphilia",
    )

    /** Multi-word forms whose individual tokens are not adult words. */
    private val BLOCKED_PHRASES = setOf(
        "porn hub", "x hamster", "x videos", "x n x x", "red tube",
        "you porn", "spank bang", "bang bros", "reality kings",
        "naughty america", "only fans", "miss av", "jav hd", "jav bus",
        "jav db", "jav most", "sex vid", "porn trex", "hq porner",
        "e porner", "tube 8", "t xxx", "you jizz", "dr tuber",
        "n hentai", "h anime", "hentai haven", "rule 34", "e 621",
        "adult movies", "adult videos", "adult content", "adult films",
        "adult channel", "adult tv", "live sex", "sex videos", "sex movies",
        "sex tube", "sex cam", "cam sex", "x rated", "18 plus", "21 plus",
    )

    /**
     * "Adult Swim" is a mainstream animation brand. Only the generic "adult"
     * token is suppressed by this phrase; a stronger adult token in the same
     * name still blocks it.
     */
    private val SAFE_PHRASES = setOf("adult swim")

    private val AGE_RATING = Regex("""(?i)(?<!\d)(?:18|19|21)\s*\+""")
    private val MARKS = Regex("\\p{M}+")
    private val NON_ALNUM = Regex("[^a-z0-9]+")
    private val SPACES = Regex(" +")

    fun isBlocked(ext: ProviderExtension): Boolean =
        isBlocked(ext.value, ext.display_name, ext.path, ext.icon)

    fun isBlocked(value: String, displayName: String, path: String?, icon: String?): Boolean =
        sequenceOf(value, displayName, path.orEmpty(), icon.orEmpty()).any(::isBlockedText)

    /** Stable, allocation-light list filter for every provider boundary. */
    fun filter(list: List<ProviderExtension>): List<ProviderExtension> =
        if (list.isEmpty()) list else list.filterNot { isBlocked(it) }

    private fun isBlockedText(raw: String): Boolean {
        if (raw.isBlank()) return false
        if (AGE_RATING.containsMatchIn(raw)) return true
        var normalized = normalize(raw)
        if (normalized.isBlank()) return false
        // Remove the one known safe brand before looking for adult words. If
        // the rest still carries an adult token, the provider stays blocked.
        for (safe in SAFE_PHRASES) {
            normalized = normalized.replace(safe, " ")
        }
        normalized = normalized.replace(SPACES, " ").trim()
        if (normalized.isBlank()) return false
        val padded = " $normalized "
        if (BLOCKED_PHRASES.any { padded.contains(" $it ") }) return true
        return normalized.split(' ').any { it in BLOCKED_BRANDS || it in BLOCKED_TOKENS }
    }

    private fun normalize(raw: String): String =
        Normalizer.normalize(raw, Normalizer.Form.NFD)
            .replace(MARKS, "")
            .lowercase(Locale.ROOT)
            .replace(NON_ALNUM, " ")
            .trim()
}
