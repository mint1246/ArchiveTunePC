/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.playback.api

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CrossfadeHandoffPolicyTest {
    @Test
    fun correctiveSeek_isSkipped_whenDriftIsWithinTolerance() {
        assertFalse(
            needsCorrectiveCrossfadeSeek(
                primaryPositionMs = 10_040L,
                secondaryPositionMs = 10_000L,
                maximumDriftMs = 75L,
            ),
        )
        assertFalse(needsCorrectiveCrossfadeSeek(10_075L, 10_000L, maximumDriftMs = 75L))
    }

    @Test
    fun correctiveSeek_isRequired_whenDriftExceedsTolerance_inEitherDirection() {
        assertTrue(needsCorrectiveCrossfadeSeek(9_900L, 10_000L, maximumDriftMs = 75L))
        assertTrue(needsCorrectiveCrossfadeSeek(10_100L, 10_000L, maximumDriftMs = 75L))
    }

    @Test
    fun playbackPositionMustMoveForward_afterSeek() {
        assertFalse(
            hasPlaybackPositionAdvanced(positionAfterSeekMs = 10_000L, currentPositionMs = 10_000L),
        )
        assertFalse(
            hasPlaybackPositionAdvanced(positionAfterSeekMs = 10_000L, currentPositionMs = 9_999L),
        )
        assertTrue(
            hasPlaybackPositionAdvanced(positionAfterSeekMs = 10_000L, currentPositionMs = 10_001L),
        )
    }

    @Test
    fun crossfadeSecondary_reusesValidPrimaryAudioSession_forContinuousEffects() {
        assertEquals(42, sharedCrossfadeAudioSessionId(42))
        assertEquals(null, sharedCrossfadeAudioSessionId(0))
        assertEquals(null, sharedCrossfadeAudioSessionId(-1))
    }

    @Test
    fun equalPowerHandoff_preservesPowerAtEndpointsAndMidpoint() {
        val start = equalPowerGains(0f)
        val midpoint = equalPowerGains(0.5f)
        val end = equalPowerGains(1f)

        assertFloatEquals(1f, start.outgoing, 0.0001f)
        assertFloatEquals(0f, start.incoming, 0.0001f)
        assertFloatEquals(1f, end.incoming, 0.0001f)
        assertFloatEquals(0f, end.outgoing, 0.0001f)
        assertFloatEquals(
            1f,
            midpoint.outgoing * midpoint.outgoing + midpoint.incoming * midpoint.incoming,
            0.0001f,
        )
    }

    @Test
    fun skipNextDuringAudibleCrossfade_doubleSkipsOnlyForDistinctIncomingTrackBeforeHandoff() {
        assertTrue(
            shouldDoubleSkipDuringCrossfade(
                isAudibleCrossfadeActive = true,
                isHandoffCompletedOrMovedToIncoming = false,
                isRepeatingSameTrack = false,
            ),
        )
        assertFalse(
            shouldDoubleSkipDuringCrossfade(
                isAudibleCrossfadeActive = false,
                isHandoffCompletedOrMovedToIncoming = false,
                isRepeatingSameTrack = false,
            ),
        )
        assertFalse(
            shouldDoubleSkipDuringCrossfade(
                isAudibleCrossfadeActive = true,
                isHandoffCompletedOrMovedToIncoming = true,
                isRepeatingSameTrack = false,
            ),
        )
        assertFalse(
            shouldDoubleSkipDuringCrossfade(
                isAudibleCrossfadeActive = true,
                isHandoffCompletedOrMovedToIncoming = false,
                isRepeatingSameTrack = true,
            ),
        )
    }

    @Test
    fun rendezvousPosition_leadsIncomingAndRespectsTrackEndGuard() {
        assertEquals(
            5_350L,
            computeCrossfadeRendezvousPositionMs(
                incomingPositionMs = 5_000L,
                leadMs = 350L,
                trackDurationMs = 180_000L,
            ),
        )
        assertEquals(
            null,
            computeCrossfadeRendezvousPositionMs(
                incomingPositionMs = 179_300L,
                leadMs = 350L,
                trackDurationMs = 180_000L,
                endGuardMs = 500L,
            ),
        )
    }

    @Test
    fun parkedPrimaryRelease_triggersAtAudioStartLeadBoundary() {
        assertFalse(
            shouldReleaseParkedCrossfadePrimary(
                incomingPositionMs = 5_319L,
                parkedPrimaryPositionMs = 5_350L,
                audioStartLeadMs = 30L,
            ),
        )
        assertTrue(
            shouldReleaseParkedCrossfadePrimary(
                incomingPositionMs = 5_320L,
                parkedPrimaryPositionMs = 5_350L,
                audioStartLeadMs = 30L,
            ),
        )
    }

    private fun assertFloatEquals(
        expected: Float,
        actual: Float,
        tolerance: Float,
    ) {
        assertTrue(
            abs(expected - actual) <= tolerance,
            "Expected $expected but was $actual (tolerance $tolerance)",
        )
    }
}
