/*
 * Copyright (c) 2026 HChenX
 *
 * Licensed under the MIT License. See LICENSE in the project root for details.
 *
 * SPDX-License-Identifier: MIT
 */

package xi.owo.slx.netease

import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.SystemClock
import java.lang.ref.WeakReference
import java.lang.reflect.Method

/** A single, short-lived seek in an already paused Cloud Music media session. */
internal class PausedSeek(
    private val id: Long,
    val fromMs: Long,
    val targetMs: Long,
    private val startedMs: Long,
) {
    fun matches(
        nowMs: Long,
        mediaId: Long?,
        playerId: Long?,
        active: Boolean,
        stopped: Boolean,
        paused: Boolean,
    ): Boolean = nowMs - startedMs in 0..1_000L && active && !stopped && paused &&
        id > 0 && mediaId == id && playerId == id && fromMs >= 0 && targetMs >= 0 && fromMs != targetMs

    // A decoder may land a few frames either side of the requested millisecond.
    fun atTarget(positionMs: Long): Boolean = positionMs >= 0 && positionMs != fromMs &&
        (positionMs == targetMs || (positionMs > 0 && kotlin.math.abs(positionMs - targetMs) <= 250L))

    fun correctedState(reported: Int, positionMs: Long): Int {
        // A seek can be reported with the previous anchor until the decoder catches up.
        if (reported == PlaybackState.STATE_STOPPED && (positionMs == fromMs || atTarget(positionMs))) {
            return PlaybackState.STATE_PAUSED
        }
        return reported
    }
}

/** Cloud Music 9.4.25 maps both pause and stop to STOPPED in its seek callback.
 * SuperLyricX sees that event independently, so fix the report before MediaSession
 * sends it. Never send a play, pause or seek command to the audio player.
 */
internal class CloudMusicSeek(service: Class<*>) {
    val seek: Method = service.getDeclaredMethod("seek", Int::class.javaPrimitiveType)
    private val stopped = service.getMethod("isPlayingStopped")
    private val pausedOrStopped = service.getMethod("isPlayingPausedByUserOrStopped")
    private val music = service.getMethod("getPlayingMusicInfo")
    private val musicId = music.returnType.getMethod("getFilterMusicId")
    private val currentTime = service.getMethod("getCurrentTime")

    private class Request(source: MediaSession, val seek: PausedSeek) {
        val owner = WeakReference(source)
    }

    @Volatile private var request: Request? = null

    fun cancel() {
        request = null
    }

    fun begin(source: MediaSession, mediaId: Long, targetMs: Long): PausedSeek? {
        cancel()
        if (targetMs < 0 || !source.isActive) return null
        val state = source.controller.playbackState ?: return null
        if (state.state != PlaybackState.STATE_PAUSED) return null
        val seek = PausedSeek(mediaId, state.position, targetMs, SystemClock.elapsedRealtime())
        if (!valid(source, mediaId, seek)) return null
        request = Request(source, seek)
        return seek
    }

    fun correct(source: MediaSession, mediaId: Long?, state: PlaybackState): PlaybackState? {
        val pending = request ?: return null
        val seek = pending.seek
        if (pending.owner.get() !== source || state.state != PlaybackState.STATE_STOPPED) return null
        if (seek.correctedState(state.state, state.position) != PlaybackState.STATE_PAUSED) return null
        if (!valid(source, mediaId, seek) || request !== pending) return null
        return atPosition(state, if (state.position == seek.fromMs) seek.targetMs else state.position)
    }

    // In-app seeks may update the decoder without sending any MediaSession callback.
    fun syncIfMissing(source: MediaSession, mediaId: Long?, seek: PausedSeek) {
        val pending = request ?: return
        if (pending.seek !== seek || pending.owner.get() !== source) return
        val state = source.controller.playbackState ?: return
        if (state.state != PlaybackState.STATE_PAUSED || state.position != seek.fromMs) return
        val positionMs = (currentTime.invoke(null) as Number).toLong()
        if (!seek.atTarget(positionMs)) return
        if (!valid(source, mediaId, seek) || request !== pending) return
        source.setPlaybackState(atPosition(state, positionMs))
    }

    private fun valid(source: MediaSession, mediaId: Long?, seek: PausedSeek): Boolean {
        val song = music.invoke(null) ?: return false
        return seek.matches(
            SystemClock.elapsedRealtime(), mediaId, (musicId.invoke(song) as Number).toLong(),
            source.isActive, stopped.invoke(null) as Boolean, pausedOrStopped.invoke(null) as Boolean,
        )
    }

    private fun atPosition(state: PlaybackState, positionMs: Long): PlaybackState =
        PlaybackState.Builder(state).setState(PlaybackState.STATE_PAUSED, positionMs, 0f).build()
}
