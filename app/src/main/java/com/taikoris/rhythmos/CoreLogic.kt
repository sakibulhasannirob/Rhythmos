package com.taikoris.rhythmos

import kotlin.math.abs

/**
 * Pure decision logic for the v2.8.6 postmortem fixes. No Android imports,
 * so every rule here is covered by JVM unit tests (app/src/test).
 */
internal object CoreLogic {
    // Canvas visual budget (U1): two ribbon bundles of three strands and a
    // dozen embers at ~15 fps, behind the artwork only. The old drawing ran
    // two instances of 5x7 strands + 64 embers at 20 fps, one of them over
    // the artwork itself, and hung/lagged on the user's phone.
    const val CANVAS_RIBBON_BUNDLES = 2
    const val CANVAS_STRANDS_PER_BUNDLE = 3
    const val CANVAS_EMBERS = 12
    const val CANVAS_FRAME_MS = 67L // ~15 fps cap

    // Search auto-pagination (H4): hard page cap on top of the seen-cursor
    // set and the no-new-items stop, so a cycling continuation token can
    // never loop forever.
    const val MAX_SEARCH_PAGES = 20

    /** Next cursor key to fetch, or null when pagination must stop. */
    fun nextSearchCursor(
        seenCursorKeys: Set<String>,
        pagesFetched: Int,
        newItemCount: Int,
        nextCursorKey: String?,
    ): String? = when {
        nextCursorKey == null -> null
        newItemCount <= 0 -> null
        pagesFetched >= MAX_SEARCH_PAGES -> null
        nextCursorKey in seenCursorKeys -> null
        else -> nextCursorKey
    }

    // Lyrics timing (U3): LRCLIB timestamps are never stretched onto a
    // different duration. A duration difference is almost always intro or
    // outro silence, not a tempo change, so scaling made the highlight
    // drift further the longer the song played. A synced entry whose
    // duration is far from the track's is a different cut: drop its timing
    // (plain lyrics / captions win) instead of showing wrong sync.
    const val MAX_SYNCED_DURATION_DIFF_SECONDS = 12.0
    const val GOOD_SYNCED_DURATION_DIFF_SECONDS = 8.0

    fun syncedLyricsUsable(durationDiffSeconds: Double?): Boolean =
        durationDiffSeconds == null ||
            durationDiffSeconds <= MAX_SYNCED_DURATION_DIFF_SECONDS

    /** Match ranking bucket: exact-ish synced first, then any synced, then plain. */
    fun lyricsMatchBucket(isSynced: Boolean, durationDiffSeconds: Double): Int = when {
        isSynced && durationDiffSeconds <= GOOD_SYNCED_DURATION_DIFF_SECONDS -> 0
        isSynced -> 1
        else -> 2
    }

    /** Timing offset is per source and track: an LRCLIB offset must not
     *  shift YouTube captions for the same song, or vice versa. */
    fun lyricsOffsetKey(source: String, trackId: String): String =
        "offset_${source}_$trackId"

    // Resolve deadlines (H2/H3). A deadline of 0 means "no resolve in
    // progress on this thread" and must never constrain search/radio.
    fun remainingMs(deadlineMs: Long, nowMs: Long): Long =
        if (deadlineMs == 0L) Long.MAX_VALUE else deadlineMs - nowMs

    /** Stream probe timeout, capped by both budgets; <= 0 means do not probe. */
    fun probeTimeoutMs(remainingMs: Long, ladderRemainingMs: Long): Long =
        minOf(4_000L, remainingMs, ladderRemainingMs)

    /** JioSaavn is only entered with enough budget for its search, and it
     *  enforces the same deadline internally (see JioSaavnFallback). */
    const val MIN_JIOSAAVN_BUDGET_MS = 3_000L

    fun jioSaavnAllowed(remainingMs: Long): Boolean =
        remainingMs >= MIN_JIOSAAVN_BUDGET_MS

    // Sign-out (H5): after logout a tombstone blocks harvest from
    // resurrecting the session out of the not-yet-cleared cookie jar.
    // Only an explicit new sign-in flow clears it.
    fun harvestAllowed(signedOutTombstone: Boolean): Boolean = !signedOutTombstone

    // Lyrics position extrapolation (U3): never run more than 250 ms ahead
    // of (or behind) the player's own reported position, never past the
    // duration, and re-anchor when the anchor is stale or disagrees.
    // Returns null when the caller must re-anchor to [reportedMs].
    const val MAX_EXTRAPOLATION_DRIFT_MS = 250L
    const val MAX_ANCHOR_AGE_MS = 2_000L

    fun extrapolatedPosition(
        anchorPositionMs: Long,
        anchorTimeMs: Long,
        nowMs: Long,
        speed: Float,
        reportedMs: Long,
        durationMs: Long,
    ): Long? {
        if (anchorTimeMs == 0L || nowMs - anchorTimeMs > MAX_ANCHOR_AGE_MS) return null
        val extrapolated = anchorPositionMs + ((nowMs - anchorTimeMs) * speed).toLong()
        if (abs(reportedMs - extrapolated) > MAX_EXTRAPOLATION_DRIFT_MS) return null
        val capped = extrapolated.coerceIn(
            reportedMs - MAX_EXTRAPOLATION_DRIFT_MS,
            reportedMs + MAX_EXTRAPOLATION_DRIFT_MS,
        )
        return (if (durationMs > 0) capped.coerceAtMost(durationMs) else capped)
            .coerceAtLeast(0)
    }
}
