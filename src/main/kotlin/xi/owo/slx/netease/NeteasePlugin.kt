/*
 * Copyright (c) 2026 HChenX
 *
 * Licensed under the MIT License. See LICENSE in the project root for details.
 *
 * SPDX-License-Identifier: MIT
 */

package xi.owo.slx.netease

import android.app.Application
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Environment
import com.hchen.hooktool.kt.hook
import com.hchen.superlyricx.plugin.api.AppHookContext
import com.hchen.superlyricx.plugin.api.AppHookPlugin
import com.hchen.superlyricx.plugin.api.TimeoutPolicy
import java.lang.ref.WeakReference
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

class NeteasePlugin : AppHookPlugin {
    override fun onHookPackage(context: AppHookContext) {
        if (context.packageName != PACKAGE) return
        val process = Application.getProcessName() ?: context.processName
        if (process != PACKAGE && process != "$PACKAGE:play") return
        CloudMusicHooks(context).install()
    }
}

// Buffering, seeking, skipping, STATE_NONE and a null PlaybackState do not end
// playback. The host treats them the same way (NONE is neutral, null is ignored),
// so reacting to them here would withdraw lyrics the host intentionally kept.
internal fun playbackSignal(state: Int?): PlaybackSignal? = when (state) {
    PlaybackState.STATE_PLAYING -> PlaybackSignal.PLAYING
    PlaybackState.STATE_PAUSED -> PlaybackSignal.PAUSED
    PlaybackState.STATE_STOPPED, PlaybackState.STATE_ERROR -> PlaybackSignal.STOPPED
    else -> null
}

private class CloudMusicHooks(private val context: AppHookContext) {
    private val loader = context.appClassLoader
    private val worker = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "SLX-NetEase").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }

    @Volatile private var session = WeakReference<MediaSession>(null)
    @Volatile private var sessionMediaId: Long? = null
    @Volatile private var seekHandler: CloudMusicSeek? = null
    private val pending = mutableMapOf<Long?, ScheduledFuture<*>>()
    private var pauseRetry: ScheduledFuture<*>? = null
    private val retryDelays = longArrayOf(120, 300, 700, 1_600)
    private val cache by lazy {
        val app = loader.loadClass("$PACKAGE.common.ApplicationWrapper")
            .getMethod("getInstance").invoke(null) as Context
        @Suppress("DEPRECATION")
        val dir = app.externalCacheDir ?: Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_DOWNLOADS,
        ).resolve("netease/cloudmusic/$PACKAGE/cache")
        LyricCache(app.getExternalFilesDir(null), dir)
    }
    private val playback = Playback(
        context.bridge,
        ::currentSong,
        { cache.read(it, context.parser) },
        { context.config.getBoolean("enable_core_calibration", false) },
    )

    fun install() {
        // Each hook can operate independently when a Cloud Music update changes the other.
        val loaded = guarded("LyricInfo") {
            val type = loader.loadClass("$PACKAGE.meta.LyricData")
            val reader = LyricDataReader(type)
            val factory = loader.loadClass("$PACKAGE.meta.LyricInfo")
                .getDeclaredMethod("getLyricInfo", type)
            val group = hook(factory) {
                after {
                    if (throwable == null) arg(0)?.let { capture(reader, it) }
                }
            }
            check(group.report().installed.isNotEmpty())
        }
        val metadata = guarded("MediaSession") {
            val method = MediaSession::class.java.getDeclaredMethod("setMetadata", MediaMetadata::class.java)
            val group = hook(method) {
                after {
                    if (throwable != null) return@after
                    val source = thisObject as? MediaSession ?: return@after
                    val meta = arg(0) as? MediaMetadata
                    if (meta == null && session.get() !== source) return@after
                    if (meta != null && session.get() !== source) {
                        seekHandler?.cancel()
                        session = WeakReference(source)
                    }
                    metadataChanged(meta)
                }
            }
            check(group.report().installed.isNotEmpty())
        }
        val state = guarded("PlaybackState") {
            val method = MediaSession::class.java.getDeclaredMethod("setPlaybackState", PlaybackState::class.java)
            val group = hook(method) {
                before {
                    val snapshot = arg(0) as? PlaybackState ?: return@before
                    if (snapshot.state != PlaybackState.STATE_STOPPED) return@before
                    val source = thisObject as? MediaSession ?: return@before
                    if (session.get() !== source) return@before
                    guarded("paused seek state") {
                        seekHandler?.correct(source, sessionMediaId, snapshot)?.let { setArg(0, it) }
                    }
                }
                after {
                    if (throwable != null) return@after
                    val source = thisObject as? MediaSession ?: return@after
                    val snapshot = arg(0) as? PlaybackState
                    val signal = playbackSignal(snapshot?.state) ?: return@after
                    val positionMs = snapshot?.position ?: PlaybackState.PLAYBACK_POSITION_UNKNOWN
                    val owner = session.get()
                    if (signal != PlaybackSignal.PLAYING && owner != null && owner !== source) return@after
                    if (signal != PlaybackSignal.PAUSED) seekHandler?.cancel()
                    if (signal == PlaybackSignal.PLAYING && owner !== source) {
                        sessionMediaId = null
                        session = WeakReference(source)
                    }
                    worker.execute {
                        guarded("playback state") { playbackChanged(signal, positionMs) }
                    }
                }
            }
            check(group.report().installed.isNotEmpty())
        }
        val seek = state && metadata && guarded("PlayService.seek") {
            val handler = CloudMusicSeek(loader.loadClass("$PACKAGE.service.PlayService"))
            val group = hook(handler.seek) {
                before {
                    val source = session.get() ?: return@before
                    val id = sessionMediaId ?: return@before
                    val target = (arg(0) as? Int)?.toLong() ?: return@before
                    guarded("paused seek") { data = handler.begin(source, id, target) }
                }
                after {
                    val pending = data as? PausedSeek ?: return@after
                    if (throwable != null) {
                        handler.cancel()
                        return@after
                    }
                    worker.schedule({
                        guarded("paused seek progress") {
                            session.get()?.let { handler.syncIfMissing(it, sessionMediaId, pending) }
                        }
                    }, 160L, TimeUnit.MILLISECONDS)
                }
            }
            check(group.report().installed.isNotEmpty())
            seekHandler = handler
        }
        guarded("MediaSession.release") {
            hook(MediaSession::class.java.getDeclaredMethod("release")) {
                after {
                    if (throwable == null && session.get() === thisObject) {
                        seekHandler?.cancel()
                        session.clear()
                        metadataChanged(null)
                    }
                }
            }
        }
        guarded("auto hold") {
            val fallback = context.config.getBoolean("allow_fallback", false)
            context.bridge.setAutoHoldPolicy(
                PACKAGE, loaded || metadata || state, 3_500L,
                if (fallback) TimeoutPolicy.FALLBACK_TO_CORE else TimeoutPolicy.STAY_SILENT,
            )
        }
        context.logger.i("Cloud Music hooks installed (LyricInfo=$loaded, MediaSession=$metadata, PlaybackState=$state, Seek=$seek)")
    }

    private fun capture(reader: LyricDataReader, data: Any) {
        guarded("LyricData") {
            val snapshot = reader.capture(data) ?: return
            worker.execute {
                guarded("parse") {
                    LocalLyrics.fromJson(snapshot, context.parser)?.let { lyrics ->
                        playback.remember(lyrics)
                        request(lyrics.id)
                    }
                }
            }
        }
    }

    private fun metadataChanged(meta: MediaMetadata?) {
        guarded("metadata") {
            // Avoid keeping MediaMetadata (which may include album artwork) in the queue.
            val mediaId = meta?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)
                ?.trim()?.toLongOrNull()?.takeIf { it > 0 }
            if (sessionMediaId != mediaId) seekHandler?.cancel()
            sessionMediaId = mediaId
            val hasTrack = meta != null
            worker.execute {
                guarded("current song") {
                    val changed = playback.onMetadata(mediaId, hasTrack)
                    if (changed) cancelRetries()
                    if (hasTrack && mediaId !in pending) request(mediaId)
                }
            }
        }
    }

    private fun currentSong(): PlayingSong? = runCatching {
        val music = loader.loadClass("$PACKAGE.service.PlayService")
            .getMethod("getPlayingMusicInfo").invoke(null) ?: return null
        fun get(name: String) = music.javaClass.getMethod(name).invoke(music)
        val id = (get("getFilterMusicId") as Number).toLong()
        if (id <= 0) return null
        PlayingSong(
            id,
            get("getMusicName")?.toString().orEmpty(),
            get("getSingerName")?.toString().orEmpty(),
            (get("getDuration") as Number).toLong(),
        )
    }.getOrNull()

    private fun playbackChanged(signal: PlaybackSignal, positionMs: Long) {
        if (!playback.onPlaybackState(signal, positionMs)) return
        if (signal == PlaybackSignal.PLAYING) {
            pauseRetry?.cancel(false)
            pauseRetry = null
            request(null)
        } else {
            cancelRetries()
            if (playback.hasPendingPause) schedulePauseRefresh()
        }
    }

    // The host receives the MediaSession callback asynchronously. Let it settle before
    // requesting a full frame, and coalesce rapid drags into the final paused position.
    private fun schedulePauseRefresh(attempt: Int = 0) {
        val delayMs = if (attempt == 0) 80L else retryDelays[attempt - 1]
        pauseRetry = worker.schedule({
            guarded("pause refresh") {
                pauseRetry = null
                if (playback.tryRefreshPaused()) return@guarded
                if (attempt < retryDelays.size) schedulePauseRefresh(attempt + 1)
                else context.logger.d("Cloud Music pause refresh timed out")
            }
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun cancelRetries() {
        pauseRetry?.cancel(false)
        pauseRetry = null
        pending.values.forEach { it.cancel(false) }
        pending.clear()
    }

    // Retry only while the host catches up or the file is still being written. A later
    // LyricData event replaces the retry for its own song without cancelling other songs.
    private fun request(id: Long?, attempt: Int = 0) {
        pending.remove(id)?.cancel(false)
        if (!playback.canRequest) return
        if (playback.trySubmit(id) || attempt == retryDelays.size) return
        pending[id] = worker.schedule(
            { guarded("retry") { request(id, attempt + 1) } },
            retryDelays[attempt],
            TimeUnit.MILLISECONDS,
        )
    }

    private inline fun guarded(stage: String, block: () -> Unit): Boolean =
        runCatching(block).onFailure {
            context.logger.w("Cloud Music $stage failed (${it.javaClass.simpleName})")
        }.isSuccess
}
