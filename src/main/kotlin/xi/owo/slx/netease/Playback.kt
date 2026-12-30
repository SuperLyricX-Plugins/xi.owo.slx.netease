/*
 * Copyright (c) 2026 HChenX
 *
 * Licensed under the MIT License. See LICENSE in the project root for details.
 *
 * SPDX-License-Identifier: MIT
 */

package xi.owo.slx.netease

import com.hchen.superlyricx.plugin.api.AppPluginBridge
import com.hchen.superlyricx.plugin.api.PluginLyricDoc
import com.hchen.superlyricx.plugin.api.SubmitOptions
import com.hchen.superlyricx.plugin.api.TrackSnapshot
import kotlin.math.abs

internal const val PACKAGE = "com.netease.cloudmusic"
// AppHookPluginLoader compares the serialized String length against this limit.
private const val HOST_JSON_LIMIT = 512 * 1024

internal enum class PlaybackSignal { PLAYING, PAUSED, STOPPED }

internal data class PlayingSong(val id: Long, val title: String, val artist: String, val durationMs: Long)

internal fun TrackSnapshot.matches(id: Long, currentSong: () -> PlayingSong?): Boolean {
    if (packageName != PACKAGE || id <= 0) return false
    // Cloud Music normally publishes getFilterMusicId() in METADATA_KEY_MEDIA_ID.
    val media = mediaId?.trim()?.toLongOrNull()
    if (media != null && media > 0) return media == id

    // Some sessions omit the id. A lyric callback alone may be a preload.
    val song = currentSong() ?: return false
    if (song.id != id || title.isBlank() || artist.isBlank()) return false
    if (durationMs > 0 && song.durationMs > 0 && abs(durationMs - song.durationMs) > 2_000) return false
    return title.trim().equals(song.title.trim(), ignoreCase = true) &&
        artist.trim().equals(song.artist.trim(), ignoreCase = true)
}

/** All state lives on one worker. Playing a different song never discards a pending preload. */
internal class Playback(
    private val bridge: AppPluginBridge,
    private val currentSong: () -> PlayingSong?,
    private val readCache: (Long) -> LocalLyrics?,
    private val calibration: () -> Boolean,
) {
    private val loaded = LinkedHashMap<Long, LocalLyrics>()
    private var published: LocalLyrics? = null
    private var sessionId: Long? = null
    // An active session may have no numeric id. Clearing its metadata or
    // releasing the session is different from receiving metadata without an id.
    private var sessionCleared = false
    private var state: PlaybackSignal? = null
    private var pausedPositionMs = -1L
    private var pendingPauseId: Long? = null
    val hasPendingPause: Boolean get() = pendingPauseId != null

    // The playback process sees MediaSession events. The main process may see only
    // LyricInfo, so we also verify the host state before every publication.
    val canRequest: Boolean get() = !sessionCleared && (state == null || state == PlaybackSignal.PLAYING)

    fun onMetadata(id: Long?, hasTrack: Boolean = id != null): Boolean {
        val cleared = !hasTrack
        val changed = sessionId != id || sessionCleared != cleared
        if (changed) pendingPauseId = null
        if (cleared && !sessionCleared) {
            if (state != PlaybackSignal.STOPPED) withdraw()
            state = null
        } else if (id != null && id != (published?.id ?: sessionId)) {
            // Previous/next may be followed immediately by pause, before the host
            // sees the switch. Clear only if it still reports the outgoing id.
            val wasActive = state == PlaybackSignal.PLAYING || state == PlaybackSignal.PAUSED
            if (published != null || (sessionId != null && wasActive)) {
                withdraw(requireExactId = true)
            }
        }
        sessionCleared = cleared
        sessionId = id
        return changed
    }

    /** A paused seek can change position without changing playback state. */
    fun onPlaybackState(signal: PlaybackSignal, positionMs: Long = -1L): Boolean {
        val previous = state
        if (previous == signal && (signal != PlaybackSignal.PAUSED || positionMs == pausedPositionMs)) {
            return false
        }
        state = signal
        pendingPauseId = null
        if (sessionCleared) return false
        when (signal) {
            PlaybackSignal.PLAYING -> {
                // Another player may have taken over while Cloud Music was paused.
                if (previous == PlaybackSignal.PAUSED) published = null
            }
            PlaybackSignal.PAUSED -> {
                pausedPositionMs = positionMs
                val wasActive = previous == PlaybackSignal.PLAYING || previous == PlaybackSignal.PAUSED
                // A transient STOPPED (for example while dragging the progress bar
                // of a paused song) may clear the publication; PAUSED afterwards
                // must still be able to restore the lyric at the paused position.
                if (positionMs >= 0 && (wasActive || published != null || sessionId != null)) {
                    pendingPauseId = sessionId ?: published?.id ?: currentSong()?.id
                }
            }
            PlaybackSignal.STOPPED -> {
                if (previous == PlaybackSignal.PLAYING || published != null || sessionId != null) withdraw()
            }
        }
        return true
    }

    /** Only a MediaSession pause can trigger this one-shot refresh. Normal callbacks stay gated. */
    fun tryRefreshPaused(): Boolean {
        val id = pendingPauseId ?: return true
        if (!submit(id, pausedPositionMs)) return false
        pendingPauseId = null
        return true
    }

    private fun withdraw(requireExactId: Boolean = false) {
        // A stop in :play may have to clear a document sent by the main process.
        // SuperLyricX withdraws by package, so never clear a newer track's result.
        val id = published?.id ?: sessionId
        published = null
        val active = bridge.currentTrack() ?: return
        if (active.packageName != PACKAGE) return
        val mediaId = active.mediaId?.trim()?.toLongOrNull()?.takeIf { it > 0 }
        if (requireExactId && (id == null || mediaId != id)) return
        if (id != null && mediaId != null && mediaId != id) return
        if (active.isPlaying && (id == null || !active.matches(id, currentSong))) return
        bridge.withdrawLyric(PACKAGE)
    }

    private fun matchingTrack(id: Long, pausedAt: Long?): TrackSnapshot? {
        val active = bridge.currentTrack() ?: return null
        if (!active.matches(id, currentSong)) return null
        if (pausedAt != null) {
            // The host clock uses the raw MediaSession anchor without extrapolating
            // while paused. Never publish against the pre-seek position.
            return active.takeIf { !it.isPlaying && it.positionMs == pausedAt }
        }
        if (!active.isPlaying) {
            // The main process may never see MediaSession callbacks.
            published = null
            return null
        }
        return active
    }

    fun remember(lyrics: LocalLyrics) {
        loaded.remove(lyrics.id)
        loaded[lyrics.id] = lyrics
        if (loaded.size > 4) loaded.remove(loaded.keys.first())
    }

    /** False means the media session, bridge or cache might not be ready yet. */
    fun trySubmit(requestedId: Long?): Boolean {
        if (!canRequest) return false
        // Resolve a missing media ID again on every retry. The app's player can still
        // point at the previous track when the metadata notification first arrives.
        val id = requestedId ?: sessionId ?: currentSong()?.id ?: return false
        return submit(id, pausedAt = null)
    }

    private fun submit(id: Long, pausedAt: Long?): Boolean {
        if (sessionId != null && sessionId != id) return false
        if (matchingTrack(id, pausedAt) == null) return false
        val known = loaded[id]
        val current = published?.takeIf { it.id == id }
        if (pausedAt == null && current != null && (known == null || known == current)) return true
        // A full submission makes SuperLyricX re-evaluate the current line for both
        // legacy and v4 receivers. Prefer the exact timeline shown before the seek.
        val lyrics = current?.takeIf { pausedAt != null } ?: known ?: readCache(id) ?: return false
        if (lyrics.id != id) return false
        if (pausedAt != null && lyrics.doc == null) return true
        val options = SubmitOptions(
            // A paused refresh must not restart the host's audio calibration.
            enableCoreOffsetCalibration = pausedAt == null && calibration(),
            sourceLabel = if (lyrics == known) "网易云音乐 · 已加载" else "网易云音乐 · 缓存",
        )
        // I/O and parsing can outlast a track switch. The bridge checks package ownership
        // but does not validate the song id on behalf of an APP_HOOK plugin.
        val latest = matchingTrack(id, pausedAt) ?: return false
        val doc = lyrics.doc
        val accepted = if (doc == null) {
            bridge.submitPureMusic(PACKAGE, latest.title, latest.artist, latest.durationMs, null)
        } else {
            submitDocument(
                id,
                pausedAt,
                doc.copy(
                    title = latest.title,
                    artist = latest.artist,
                    album = latest.album,
                    durationMs = latest.durationMs,
                    lyricId = "netease:$id",
                ),
                options,
            )
        }
        if (accepted) published = lyrics
        return accepted
    }

    private fun submitDocument(
        id: Long,
        pausedAt: Long?,
        doc: PluginLyricDoc,
        options: SubmitOptions,
    ): Boolean {
        if (bridge.submitLyric(PACKAGE, doc, options)) return true
        // Only retry a confirmed oversize submission. Keep complete line timings,
        // translations and phonetics instead of truncating the song.
        if (doc.lines.none { it.words.isNotEmpty() } || doc.toJsonString().length <= HOST_JSON_LIMIT) {
            return false
        }
        val compact = doc.copy(lines = doc.lines.map { it.copy(words = emptyList()) })
        return matchingTrack(id, pausedAt) != null && bridge.submitLyric(PACKAGE, compact, options)
    }
}
