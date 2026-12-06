package eu.kanade.domain.source.model

/**
 * How much adult content the app is allowed to show, mirroring Mihon's content preferences.
 *
 * Replaces the old boolean NSFW flag: a single tri-state value drives every source and extension
 * list, so the app can no longer end up with one screen showing adult sources and another hiding
 * them.
 */
enum class ContentRating {
    /** Hides every source and extension flagged as adult. */
    SAFE,

    /** Shows everything; the default, matching the previous behaviour. */
    MIXED,

    /** Same visibility as [MIXED], but makes the intent explicit for users who want it. */
    EIGHTEEN_PLUS,
    ;

    val allowsNsfw: Boolean get() = this != SAFE
}
