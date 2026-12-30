/*
 * Copyright (c) 2026 HChenX
 *
 * Licensed under the MIT License. See LICENSE in the project root for details.
 *
 * SPDX-License-Identifier: MIT
 */

package xi.owo.slx.netease

import android.media.session.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PausedSeekTest {
    private val seek = PausedSeek(81, 100_000, 71_130, 2_000)

    @Test
    fun requiresTheSameActivePausedTrackOnBothSides() {
        assertTrue(seek.matches(2_200, 81, 81, true, false, true))
        assertFalse(seek.matches(2_200, 81, 82, true, false, true))
        assertFalse(seek.matches(2_200, 82, 81, true, false, true))
        assertFalse(seek.matches(2_200, null, 81, true, false, true))
        assertFalse(seek.matches(2_200, 81, null, true, false, true))
        assertFalse(seek.matches(2_200, 81, 81, false, false, true))
    }

    @Test
    fun aRealStopResumeOrExpiredSeekCannotBeRewritten() {
        assertFalse(seek.matches(2_050, 81, 81, true, true, true))
        assertFalse(seek.matches(2_050, 81, 81, true, false, false))
        assertFalse(seek.matches(3_001, 81, 81, true, false, true))
        assertFalse(seek.matches(1_999, 81, 81, true, false, true))
    }

    @Test
    fun correctsOnlyStopAtTheOldAnchorOrTheSeekTarget() {
        val stop = PlaybackState.STATE_STOPPED
        assertEquals(PlaybackState.STATE_PAUSED, seek.correctedState(stop, 100_000))
        assertEquals(PlaybackState.STATE_PAUSED, seek.correctedState(stop, 71_158))
        for (position in listOf(-1L, 0L, 25_000L)) {
            assertEquals(stop, seek.correctedState(stop, position))
        }
        for (signal in listOf(PlaybackState.STATE_ERROR, PlaybackState.STATE_BUFFERING,
            PlaybackState.STATE_PLAYING, PlaybackState.STATE_NONE)) {
            assertEquals(signal, seek.correctedState(signal, 71_130))
        }
    }

    @Test
    fun zeroIsValidButUnknownOrUnchangedPositionsAreNotSeeks() {
        val start = PausedSeek(81, 71_130, 0, 2_000)
        assertTrue(start.matches(2_050, 81, 81, true, false, true))
        assertEquals(PlaybackState.STATE_PAUSED, start.correctedState(PlaybackState.STATE_STOPPED, 0))
        for (target in listOf(-1L, 71_130L)) {
            assertFalse(PausedSeek(81, 71_130, target, 2_000).matches(2_050, 81, 81, true, false, true))
        }
    }

    @Test
    fun delayedPositionSyncRequiresTheDecoderToHaveMovedToTheTarget() {
        assertTrue(seek.atTarget(71_130))
        assertTrue(seek.atTarget(71_150))
        assertFalse(seek.atTarget(100_000))
        assertFalse(seek.atTarget(0))
        assertFalse(seek.atTarget(40_000))
        assertFalse(PausedSeek(81, 71_120, 71_130, 2_000).atTarget(71_120))
    }
}
