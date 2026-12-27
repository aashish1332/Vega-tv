package tv.vega.tv.data.providers

/**
 * Decide which installed provider a request should resolve against.
 *
 * The persisted `active_provider_ref` is the user's explicit choice, but it can
 * outlive the thing it names:
 *
 *  - it can be absent (`null`/blank) - a fresh DataStore, a restore that copied
 *    `installed_json` without the active key, or an interrupted first install
 *    whose metadata landed before the key did;
 *  - it can be stale - the provider was uninstalled, renamed, blocked by
 *    [ProviderPolicy], or its source was removed while another provider stayed
 *    installed;
 *  - it can hold a bare provider value from older history/watchlist rows.
 *
 * Returning null in those cases made `ProviderManager.active()` null while
 * Home still rendered every installed provider's feed. Tapping any card then
 * failed before the provider JS ever ran (`error("No provider")`), so the
 * Providers screen showed no runtime error and Settings had no log. Recovery
 * here keeps the stored choice when it is valid and otherwise falls back
 * deterministically to the first installed provider (the same order the
 * Providers list shows), never to "nothing".
 *
 * Pure and deterministic so the fallback rules are unit-testable without
 * Android.
 */
internal object ActiveProviderResolver {
    /**
     * Resolve [persistedRef] against [installedRefs] ("author:value" strings,
     * already filtered by [ProviderPolicy] and in installed order).
     *
     * Returns the ref that should be stored and used, or null only when
     * nothing is installed at all.
     */
    fun resolve(persistedRef: String?, installedRefs: List<String>): String? {
        if (installedRefs.isEmpty()) return null
        val ref = persistedRef?.trim().orEmpty()
        if (ref.isNotEmpty()) {
            if (installedRefs.any { it == ref }) return ref
            // Bare provider value ("4khdhub"): accept it only when it names one
            // installed provider, so a value shared by two sources is not
            // guessed at.
            val byValue = installedRefs.filter { it.substringAfter(':', missingDelimiterValue = "") == ref }
            if (byValue.size == 1) return byValue.first()
        }
        return installedRefs.first()
    }

    /** True when [persistedRef] had to be replaced, filled in or canonicalised. */
    fun needsRepair(persistedRef: String?, resolvedRef: String): Boolean =
        persistedRef != resolvedRef
}
