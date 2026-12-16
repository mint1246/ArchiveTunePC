/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.playback.api

import kotlin.math.abs

/** Whether the two crossfade players have drifted far enough to require a corrective seek. */
fun needsCorrectiveCrossfadeSeek(
    primaryPositionMs: Long,
    secondaryPositionMs: Long,
    maximumDriftMs: Long,
): Boolean {
    require(maximumDriftMs >= 0L)
    return abs(primaryPositionMs - secondaryPositionMs) > maximumDriftMs
}

/** Whether playback actually moved forward after a seek was issued. */
fun hasPlaybackPositionAdvanced(
    positionAfterSeekMs: Long,
    currentPositionMs: Long,
): Boolean = currentPositionMs > positionAfterSeekMs

/** The primary audio session id to reuse for continuous effects, or null when unusable. */
fun sharedCrossfadeAudioSessionId(primaryAudioSessionId: Int): Int? =
    primaryAudioSessionId.takeIf { it > 0 }

/**
 * Whether a user-initiated skip-next during an active crossfade should advance twice
 * (skipping past the incoming track that is already fading in) instead of once.
 */
fun shouldDoubleSkipDuringCrossfade(
    isAudibleCrossfadeActive: Boolean,
    isHandoffCompletedOrMovedToIncoming: Boolean,
    isRepeatingSameTrack: Boolean,
): Boolean = isAudibleCrossfadeActive && !isHandoffCompletedOrMovedToIncoming && !isRepeatingSameTrack

/**
 * Computes a future rendezvous timestamp ahead of [incomingPositionMs] so the primary player
 * can finish seeking and park at that frame before the incoming player catches up.
 * Returns null if the track is too close to its end to seek ahead safely.
 */
fun computeCrossfadeRendezvousPositionMs(
    incomingPositionMs: Long,
    leadMs: Long,
    trackDurationMs: Long?,
    endGuardMs: Long = 500L,
): Long? {
    val safeIncoming = incomingPositionMs.coerceAtLeast(0L)
    val target = safeIncoming + leadMs.coerceAtLeast(0L)
    if (trackDurationMs != null && trackDurationMs > 0L) {
        val maxTarget = trackDurationMs - endGuardMs.coerceAtLeast(0L)
        if (target > maxTarget) return null
    }
    return target
}

/**
 * Whether [incomingPositionMs] has caught up to [parkedPrimaryPositionMs] minus
 * [audioStartLeadMs] so the parked primary player should be released to start playing in phase.
 */
fun shouldReleaseParkedCrossfadePrimary(
    incomingPositionMs: Long,
    parkedPrimaryPositionMs: Long,
    audioStartLeadMs: Long,
): Boolean = incomingPositionMs >= (parkedPrimaryPositionMs - audioStartLeadMs.coerceAtLeast(0L)).coerceAtLeast(0L)
