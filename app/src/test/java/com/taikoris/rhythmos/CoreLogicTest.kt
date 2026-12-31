package com.taikoris.rhythmos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the v2.8.6 postmortem fixes (pure logic in CoreLogic). */
class CoreLogicTest {
    // H4: pagination must terminate on a cycling cursor, on a page with no
    // new items, and at the page cap.
    @Test fun paginationStopsOnSeenCursor() {
        assertNull(CoreLogic.nextSearchCursor(setOf("a|b"), 3, 10, "a|b"))
    }
    @Test fun paginationStopsOnNoNewItems() {
        assertNull(CoreLogic.nextSearchCursor(emptySet(), 3, 0, "next"))
    }
    @Test fun paginationStopsAtPageCap() {
        assertNull(CoreLogic.nextSearchCursor(emptySet(), CoreLogic.MAX_SEARCH_PAGES, 10, "next"))
    }
    @Test fun paginationContinuesWhenFresh() {
        assertEquals("next", CoreLogic.nextSearchCursor(setOf("old"), 3, 10, "next"))
        assertNull(CoreLogic.nextSearchCursor(emptySet(), 3, 10, null))
    }

    // U3: synced lyrics from a far-off duration are unusable (never
    // stretched); exact-duration synced matches rank first.
    @Test fun syncedLyricsDurationGate() {
        assertTrue(CoreLogic.syncedLyricsUsable(0.0))
        assertTrue(CoreLogic.syncedLyricsUsable(3.0))
        assertTrue(CoreLogic.syncedLyricsUsable(null))
        assertFalse(CoreLogic.syncedLyricsUsable(20.0))
    }
    @Test fun lyricsRankingPrefersExactSynced() {
        assertEquals(0, CoreLogic.lyricsMatchBucket(true, 1.0))
        assertEquals(1, CoreLogic.lyricsMatchBucket(true, 11.0))
        assertEquals(2, CoreLogic.lyricsMatchBucket(false, 0.0))
    }
    @Test fun offsetKeyedBySourceAndTrack() {
        assertTrue(CoreLogic.lyricsOffsetKey("lrclib", "abc") !=
            CoreLogic.lyricsOffsetKey("captions", "abc"))
        assertTrue(CoreLogic.lyricsOffsetKey("lrclib", "abc") !=
            CoreLogic.lyricsOffsetKey("lrclib", "xyz"))
    }

    // H2/H3: deadline arithmetic; no deadline means unconstrained, probe
    // timeout is capped by the tighter budget, JioSaavn needs real budget.
    @Test fun remainingMsArithmetic() {
        assertEquals(Long.MAX_VALUE, CoreLogic.remainingMs(0L, 1_000L))
        assertEquals(4_000L, CoreLogic.remainingMs(5_000L, 1_000L))
        assertEquals(-500L, CoreLogic.remainingMs(500L, 1_000L))
    }
    @Test fun probeTimeoutCappedByBudget() {
        assertEquals(4_000L, CoreLogic.probeTimeoutMs(50_000L, 14_000L))
        assertEquals(1_200L, CoreLogic.probeTimeoutMs(50_000L, 1_200L))
        assertTrue(CoreLogic.probeTimeoutMs(0L, 14_000L) <= 0)
        assertTrue(CoreLogic.probeTimeoutMs(-1L, -1L) <= 0)
    }
    @Test fun jioSaavnNeedsBudget() {
        assertFalse(CoreLogic.jioSaavnAllowed(1_500L))
        assertTrue(CoreLogic.jioSaavnAllowed(8_000L))
    }

    // H5: harvest is blocked while the signed-out tombstone stands.
    @Test fun harvestBlockedAfterLogout() {
        assertFalse(CoreLogic.harvestAllowed(signedOutTombstone = true))
        assertTrue(CoreLogic.harvestAllowed(signedOutTombstone = false))
    }

    // U3: extrapolation never overshoots the reported position by more
    // than the drift cap, never passes the duration, and re-anchors when
    // stale or disagreeing.
    @Test fun extrapolationCapsOvershoot() {
        // Anchor 10.0s at t=1000, now t=1200 at 1x, player reports 10.05s:
        // raw extrapolation is 10.2s, capped to reported + 250ms is not
        // binding here, but disagreement > 250ms forces re-anchor below.
        assertEquals(10_200L, CoreLogic.extrapolatedPosition(10_000, 1_000, 1_200, 1f, 10_050, 200_000))
        assertNull(CoreLogic.extrapolatedPosition(10_000, 1_000, 1_900, 1f, 10_050, 200_000))
    }
    @Test fun extrapolationReanchorsWhenStale() {
        assertNull(CoreLogic.extrapolatedPosition(10_000, 1_000, 5_000, 1f, 14_000, 200_000))
        assertNull(CoreLogic.extrapolatedPosition(10_000, 0, 1_200, 1f, 10_200, 200_000))
    }
    @Test fun extrapolationNeverPastDuration() {
        assertEquals(200_000L, CoreLogic.extrapolatedPosition(199_900, 1_000, 1_200, 1f, 199_950, 200_000))
    }

    // U1: canvas budget stays light.
    @Test fun canvasBudgetIsLight() {
        assertTrue(CoreLogic.CANVAS_RIBBON_BUNDLES <= 2)
        assertTrue(CoreLogic.CANVAS_EMBERS <= 12)
        assertTrue(CoreLogic.CANVAS_FRAME_MS >= 67L) // <= ~15 fps
    }
}
