/*
 * Copyright (c) 2026 HChenX
 *
 * Licensed under the MIT License. See LICENSE in the project root for details.
 *
 * SPDX-License-Identifier: MIT
 */

package xi.owo.slx.netease

import android.media.session.PlaybackState
import com.hchen.superlyricx.plugin.api.AppPluginBridge
import com.hchen.superlyricx.plugin.api.PluginLyricDoc
import com.hchen.superlyricx.plugin.api.PluginLyricLine
import com.hchen.superlyricx.plugin.api.PluginLyricWord
import com.hchen.superlyricx.plugin.api.SubmitOptions
import com.hchen.superlyricx.plugin.api.TrackSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.reflect.Proxy

class PlaybackTest {
    @get:Rule val temp = TemporaryFolder()
    private val song = PlayingSong(81, "Demo", "Test", 120_000)
    private var track: TrackSnapshot? = TrackSnapshot(PACKAGE, "81", "Demo", "Test", "Album", 120_000, isPlaying = true)
    private val submissions = mutableListOf<PluginLyricDoc>()
    private val displayed = mutableListOf<String?>()
    private var instrumentals = 0
    private var withdrawals = 0
    private var accept = true
    private var cache: (Long) -> LocalLyrics? = { null }

    private val bridge = Proxy.newProxyInstance(
        javaClass.classLoader,
        arrayOf(AppPluginBridge::class.java),
    ) { _, method, args ->
        when (method.name) {
            "currentTrack" -> track
            "submitLyric" -> {
                assertEquals(PACKAGE, args[0])
                assertEquals(track!!.isPlaying, (args[2] as SubmitOptions).enableCoreOffsetCalibration)
                val doc = args[1] as PluginLyricDoc
                if (doc.toJsonString().length > 512 * 1024) {
                    false
                } else {
                    submissions.add(doc)
                    displayed.add(doc.lines.lastOrNull { it.startMs <= track!!.positionMs }?.text)
                    accept
                }
            }
            "withdrawLyric" -> {
                assertEquals(PACKAGE, args[0])
                withdrawals++
                Unit
            }
            "submitPureMusic" -> {
                instrumentals++
                accept
            }
            else -> error("Unexpected call: " + method.name)
        }
    } as AppPluginBridge
    private val playback = Playback(bridge, { song }, { cache(it) }, { true })

    @Test
    fun rejectsOtherPlayersEvenWithIdenticalMediaId() {
        track = track!!.copy(packageName = "another.app")
        playback.remember(lyrics(81))
        assertFalse(playback.trySubmit(81))
        assertTrue(submissions.isEmpty())
    }

    @Test
    fun rejectsPreloadThenUsesItOnSwitchAndRejectsLateOldData() {
        playback.remember(lyrics(82))
        assertFalse(playback.trySubmit(82))
        playback.onMetadata(82)
        track = track!!.copy(mediaId = "82")
        assertTrue(playback.trySubmit(82))
        playback.remember(lyrics(81))
        assertFalse(playback.trySubmit(81))
        val doc = submissions.single()
        assertEquals("netease:82", doc.lyricId)
        assertEquals("Album", doc.album)
        assertEquals(120_000L, doc.durationMs)
    }

    @Test
    fun requiresPlayerIdentityAndMatchingMetadataWhenMediaIdMissing() {
        track = track!!.copy(mediaId = null)
        assertTrue(track!!.matches(81) { song })
        assertFalse(track!!.matches(81) { null })
        assertFalse(track!!.matches(81) { song.copy(id = 82) })
        assertFalse(track!!.matches(81) { song.copy(artist = "Different") })
        assertFalse(track!!.matches(81) { song.copy(durationMs = 130_000) })
    }

    @Test
    fun ignoresOldHostSnapshotAfterLocalSwitch() {
        playback.onMetadata(82)
        playback.remember(lyrics(81))
        assertFalse(playback.trySubmit(81))
        assertFalse(playback.trySubmit(82))
        assertTrue(submissions.isEmpty())
        track = track!!.copy(mediaId = "82")
        playback.remember(lyrics(82))
        assertTrue(playback.trySubmit(82))
    }

    @Test
    fun checksTheTrackAgainAfterCacheRead() {
        cache = {
            track = track!!.copy(mediaId = "82")
            lyrics(it)
        }
        assertFalse(playback.trySubmit(81))
        assertTrue(submissions.isEmpty())
    }

    @Test
    fun loadedLyricsReplaceCacheAndDuplicateCallbacksAreIgnored() {
        cache = { lyrics(it, "cache") }
        playback.onMetadata(81)
        assertTrue(playback.trySubmit(81))
        playback.remember(lyrics(81, "loaded"))
        assertTrue(playback.trySubmit(81))
        playback.onMetadata(81)
        playback.remember(lyrics(81, "loaded"))
        assertTrue(playback.trySubmit(81))
        assertEquals(listOf("cache", "loaded"), submissions.map { it.lines.single().text })
    }

    @Test
    fun retryAfterRejectedSubmitAndReplayAfterSwitch() {
        playback.onMetadata(81)
        playback.remember(lyrics(81))
        accept = false
        assertFalse(playback.trySubmit(81))
        accept = true
        assertTrue(playback.trySubmit(81))
        playback.onMetadata(82)
        playback.onMetadata(81)
        assertTrue(playback.trySubmit(81))
        assertEquals(3, submissions.size)
    }

    @Test
    fun resubmitsAfterAnotherAppWasActiveButNotOnProgressUpdates() {
        assertTrue(playback.onMetadata(81))
        playback.remember(lyrics(81))
        assertTrue(playback.trySubmit(81))
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        assertFalse(playback.onPlaybackState(PlaybackSignal.PLAYING, 35_000))
        assertTrue(playback.onPlaybackState(PlaybackSignal.PAUSED, 7_000))
        assertFalse(playback.onMetadata(81))
        assertTrue(playback.onPlaybackState(PlaybackSignal.PLAYING))
        assertTrue(playback.trySubmit(81))
        assertTrue(playback.trySubmit(81))
        assertEquals(2, submissions.size)
    }

    @Test
    fun playbackSignalsDistinguishPauseFromSeekingBufferingAndSkipping() {
        assertEquals(PlaybackSignal.PLAYING, playbackSignal(PlaybackState.STATE_PLAYING))
        assertEquals(PlaybackSignal.PAUSED, playbackSignal(PlaybackState.STATE_PAUSED))
        for (signal in listOf(PlaybackState.STATE_STOPPED, PlaybackState.STATE_ERROR)) {
            assertEquals(PlaybackSignal.STOPPED, playbackSignal(signal))
        }
        for (signal in listOf(null, PlaybackState.STATE_NONE, PlaybackState.STATE_REWINDING,
            PlaybackState.STATE_FAST_FORWARDING, PlaybackState.STATE_BUFFERING,
            PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
            PlaybackState.STATE_SKIPPING_TO_NEXT, PlaybackState.STATE_CONNECTING)) {
            assertEquals(null, playbackSignal(signal))
        }
    }

    @Test
    fun noneOrNullStateWhilePausedDoesNotWithdrawAndPausedSeekStillRefreshes() {
        val lines = listOf(
            PluginLyricLine(5_000, 40_000, "early"),
            PluginLyricLine(40_000, 55_000, "late"),
        )
        track = track!!.copy(positionMs = 42_000)
        playback.onMetadata(81)
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        playback.remember(LocalLyrics(81, PluginLyricDoc(lines)))
        assertTrue(playback.trySubmit(81))
        assertEquals(1, submissions.size)

        // Paused at 42 s, then the app emits a neutral state while the user drags
        // the progress bar back. The hook ignores both before reaching Playback.
        assertEquals(null, playbackSignal(null))
        assertEquals(null, playbackSignal(PlaybackState.STATE_NONE))
        assertTrue(playback.onPlaybackState(PlaybackSignal.PAUSED, 42_000))
        track = track!!.copy(isPlaying = false, positionMs = 42_000)
        assertTrue(playback.tryRefreshPaused())
        assertEquals(2, submissions.size)
        assertEquals(0, withdrawals)

        // Paused seek to the earlier position: refresh the same timeline once the
        // host clock has settled on the new paused position.
        assertTrue(playback.onPlaybackState(PlaybackSignal.PAUSED, 7_000))
        track = track!!.copy(positionMs = 7_000)
        assertTrue(playback.tryRefreshPaused())
        assertEquals(listOf("late", "late", "early"), displayed)
        assertEquals(0, withdrawals)
    }

    @Test
    fun pausedAfterTransientStopRestoresTheLyricAtThePausedPosition() {
        playback.onMetadata(81)
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        playback.remember(lyrics(81))
        assertTrue(playback.trySubmit(81))
        playback.onPlaybackState(PlaybackSignal.STOPPED)
        assertEquals(1, withdrawals)

        assertTrue(playback.onPlaybackState(PlaybackSignal.PAUSED, 7_000))
        assertTrue(playback.hasPendingPause)
        track = track!!.copy(isPlaying = false, positionMs = 7_000)
        assertTrue(playback.tryRefreshPaused())
        assertEquals(2, submissions.size)
        assertEquals(1, withdrawals)
    }

    @Test
    fun seekingBackThenPausingRefreshesTheLineAtTheNewPosition() {
        val lines = listOf(
            PluginLyricLine(5_000, 40_000, "early"),
            PluginLyricLine(40_000, 55_000, "late"),
        )
        track = track!!.copy(positionMs = 42_000)
        playback.onMetadata(81)
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        playback.remember(LocalLyrics(81, PluginLyricDoc(lines)))
        assertTrue(playback.trySubmit(81))
        assertEquals("late", displayed.single())

        assertTrue(playback.onPlaybackState(playbackSignal(PlaybackState.STATE_PAUSED)!!, 7_000))
        assertFalse(playback.tryRefreshPaused()) // Host still playing.
        track = track!!.copy(isPlaying = false)
        assertFalse(playback.tryRefreshPaused()) // Paused, but still at 42 s.
        assertEquals(listOf("late"), displayed)
        track = track!!.copy(positionMs = 7_000)
        assertTrue(playback.tryRefreshPaused())
        assertFalse(playback.hasPendingPause)
        assertFalse(playback.onPlaybackState(PlaybackSignal.PAUSED, 7_000))
        assertTrue(playback.tryRefreshPaused())
        assertEquals(listOf("late", "early"), displayed)
        assertEquals(0, withdrawals)
        assertEquals(lines, submissions.last().lines)
    }

    @Test
    fun pausedCloudMusicSeekReportedAsStopKeepsTheDocumentAndRewinds() {
        val lines = listOf(
            PluginLyricLine(65_000, 90_000, "early"),
            PluginLyricLine(90_000, 115_000, "late"),
        )
        track = track!!.copy(positionMs = 100_000)
        playback.onMetadata(81)
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        playback.remember(LocalLyrics(81, PluginLyricDoc(lines)))
        assertTrue(playback.trySubmit(81))
        track = track!!.copy(isPlaying = false)
        playback.onPlaybackState(PlaybackSignal.PAUSED, 100_000)
        assertTrue(playback.tryRefreshPaused())

        val reported = PlaybackState.STATE_STOPPED
        val seek = PausedSeek(81, 100_000, 71_130, 1_000)
        assertTrue(seek.matches(1_100, 81, 81, active = true, stopped = false, paused = true))
        val effective = seek.correctedState(reported, 71_130)
        playback.onPlaybackState(playbackSignal(effective)!!, 71_130)
        assertEquals(0, withdrawals)
        track = track!!.copy(positionMs = 71_130)
        assertTrue(playback.tryRefreshPaused())
        assertEquals(listOf("late", "late", "early"), displayed)
        assertEquals(lines, submissions.last().lines)
    }

    @Test
    fun successivePausedSeeksKeepOnlyTheLatestTargetIncludingZero() {
        playback.onMetadata(81)
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        playback.remember(lyrics(81))
        playback.onPlaybackState(PlaybackSignal.PAUSED, 25_000)
        playback.onPlaybackState(PlaybackSignal.PAUSED, 1_300)
        track = track!!.copy(isPlaying = false, positionMs = 25_000)
        assertFalse(playback.tryRefreshPaused())
        track = track!!.copy(positionMs = 1_300)
        assertTrue(playback.tryRefreshPaused())
        assertTrue(playback.onPlaybackState(PlaybackSignal.PAUSED, 0))
        track = track!!.copy(positionMs = 0)
        assertTrue(playback.tryRefreshPaused())
        assertEquals(listOf("test", null), displayed)
        assertEquals(0, withdrawals)
    }

    @Test
    fun resumeAndStopCancelTheQueuedPauseRefresh() {
        playback.onMetadata(81)
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        playback.remember(lyrics(81))
        playback.onPlaybackState(PlaybackSignal.PAUSED, 1_200)
        track = track!!.copy(isPlaying = false, positionMs = 1_200)
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        assertFalse(playback.hasPendingPause)
        playback.tryRefreshPaused()
        playback.onPlaybackState(PlaybackSignal.PAUSED, 1_200)
        playback.onPlaybackState(PlaybackSignal.STOPPED)
        assertFalse(playback.hasPendingPause)
        playback.tryRefreshPaused()
        assertTrue(submissions.isEmpty())
        assertEquals(1, withdrawals)
    }

    @Test
    fun pauseCannotPublishOverAnotherSongOrPlayer() {
        playback.onMetadata(81)
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        playback.remember(lyrics(81))
        playback.onPlaybackState(PlaybackSignal.PAUSED, 1_200)
        track = track!!.copy(isPlaying = false, positionMs = 1_200, mediaId = "82")
        assertFalse(playback.tryRefreshPaused())
        track = track!!.copy(mediaId = "81", packageName = "other.app")
        assertFalse(playback.tryRefreshPaused())
        assertTrue(submissions.isEmpty())
        assertEquals(0, withdrawals)
    }

    @Test
    fun trackSwitchOrSessionReleaseCancelsPauseEvenIfHostIsBehind() {
        playback.onMetadata(81)
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        playback.remember(lyrics(81))
        playback.onPlaybackState(PlaybackSignal.PAUSED, 1_200)
        track = track!!.copy(isPlaying = false, positionMs = 1_200)
        playback.onMetadata(82)
        assertFalse(playback.hasPendingPause)
        playback.tryRefreshPaused()
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        playback.onPlaybackState(PlaybackSignal.PAUSED, 1_300)
        assertTrue(playback.hasPendingPause)
        playback.onMetadata(null)
        assertFalse(playback.hasPendingPause)
        assertTrue(submissions.isEmpty())
    }

    @Test
    fun pauseInPlaybackProcessCanUseCacheAndRechecksPositionAfterRead() {
        playback.onMetadata(81)
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        playback.onPlaybackState(PlaybackSignal.PAUSED, 1_200)
        track = track!!.copy(isPlaying = false, positionMs = 1_200)
        cache = {
            track = track!!.copy(positionMs = 1_400)
            lyrics(it)
        }
        assertFalse(playback.tryRefreshPaused())
        assertTrue(submissions.isEmpty())
        playback.onPlaybackState(PlaybackSignal.PAUSED, 1_400)
        assertTrue(playback.tryRefreshPaused())
        assertEquals("netease:81", submissions.single().lyricId)
    }

    @Test
    fun pauseReusesPublishedCacheEvenIfTheFileWasDeleted() {
        playback.onMetadata(81)
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        cache = { lyrics(it, "cache") }
        assertTrue(playback.trySubmit(null))
        cache = { error("already published") }
        playback.onPlaybackState(PlaybackSignal.PAUSED, 1_200)
        track = track!!.copy(isPlaying = false, positionMs = 1_200)
        assertTrue(playback.tryRefreshPaused())
        assertEquals(submissions.first(), submissions.last())
        assertEquals(2, submissions.size)
    }

    @Test
    fun unknownPositionAndInstrumentalsDoNotTriggerAPauseSubmission() {
        playback.onMetadata(81)
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        playback.remember(LocalLyrics(81, null))
        assertTrue(playback.trySubmit(null))
        playback.onPlaybackState(PlaybackSignal.PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN)
        assertFalse(playback.hasPendingPause)
        playback.onPlaybackState(PlaybackSignal.PAUSED, 1_200)
        track = track!!.copy(isPlaying = false, positionMs = 1_200)
        assertTrue(playback.tryRefreshPaused())
        assertEquals(1, instrumentals)
        assertTrue(submissions.isEmpty())
        assertEquals(0, withdrawals)
    }

    @Test
    fun pauseKeepsPublishedLyricsAndRejectsLateUpdatesUntilResume() {
        playback.onMetadata(81)
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        playback.remember(lyrics(81, "first"))
        assertTrue(playback.trySubmit(81))
        playback.onPlaybackState(PlaybackSignal.PAUSED, 7_000)
        assertEquals(0, withdrawals)

        playback.onMetadata(81)
        playback.remember(lyrics(81, "late"))
        assertFalse(playback.trySubmit(81))
        assertEquals(1, submissions.size)
        track = track!!.copy(isPlaying = false, positionMs = 7_000)
        assertTrue(playback.tryRefreshPaused())
        assertTrue(playback.onPlaybackState(PlaybackSignal.PLAYING))
        assertFalse(playback.trySubmit(81))
        track = track!!.copy(isPlaying = true)
        assertTrue(playback.trySubmit(81))
        assertEquals(listOf("first", "first", "late"), submissions.map { it.lines.single().text })
    }

    @Test
    fun pausedCacheRetryCannotRepublishOrReadTheFile() {
        var reads = 0
        cache = { reads++; if (reads == 1) null else lyrics(it) }
        playback.onMetadata(81)
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        assertFalse(playback.trySubmit(81))
        playback.onPlaybackState(PlaybackSignal.PAUSED, 7_000)
        assertFalse(playback.trySubmit(81))
        assertEquals(1, reads)
        assertTrue(submissions.isEmpty())
    }

    @Test
    fun mainProcessWithoutStateCallbacksRespectsHostPause() {
        track = track!!.copy(isPlaying = false)
        playback.remember(lyrics(81))
        assertFalse(playback.trySubmit(81))
        playback.remember(LocalLyrics(81, null))
        assertFalse(playback.trySubmit(81))
        assertTrue(submissions.isEmpty())
        assertEquals(0, instrumentals)
    }

    @Test
    fun stopsSubmissionWhenHostPausesDuringCacheRead() {
        playback.onMetadata(81)
        cache = {
            track = track!!.copy(isPlaying = false)
            lyrics(it)
        }
        assertFalse(playback.trySubmit(81))
        assertTrue(submissions.isEmpty())
    }

    @Test
    fun stopInPlaybackProcessCanClearLyricsFromMainProcessOnce() {
        playback.onMetadata(81)
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        track = track!!.copy(isPlaying = false)
        playback.onPlaybackState(PlaybackSignal.STOPPED)
        playback.onPlaybackState(PlaybackSignal.STOPPED)
        playback.onMetadata(null)
        assertEquals(1, withdrawals)
    }

    @Test
    fun previousTrackThenImmediatePauseClearsTheOldHostSnapshot() {
        playback.onMetadata(81)
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        playback.remember(lyrics(81))
        assertTrue(playback.trySubmit(81))
        playback.onMetadata(80)
        playback.onPlaybackState(PlaybackSignal.PAUSED, 7_000)
        assertEquals(1, withdrawals)
        playback.remember(lyrics(80))
        track = track!!.copy(mediaId = "80", isPlaying = false)
        assertFalse(playback.trySubmit(80))
        assertEquals(1, submissions.size)
    }

    @Test
    fun goingBackWhilePausedSubmitsOnlyTheNewSongOnResume() {
        playback.onMetadata(81)
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        playback.remember(lyrics(81))
        assertTrue(playback.trySubmit(81))
        playback.onPlaybackState(PlaybackSignal.PAUSED, 7_000)
        playback.onMetadata(80)
        track = track!!.copy(mediaId = "80", isPlaying = false)
        playback.remember(lyrics(80))
        assertFalse(playback.trySubmit(80))
        track = track!!.copy(isPlaying = true)
        assertTrue(playback.onPlaybackState(PlaybackSignal.PLAYING))
        assertTrue(playback.trySubmit(null))
        assertEquals(1, withdrawals)
        assertEquals(listOf("netease:81", "netease:80"), submissions.map { it.lyricId })
    }

    @Test
    fun oldStopCannotWithdrawADifferentTrackOrPlayer() {
        playback.onMetadata(81)
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        playback.remember(lyrics(81))
        assertTrue(playback.trySubmit(81))
        track = track!!.copy(mediaId = "82")
        playback.onPlaybackState(PlaybackSignal.STOPPED)
        playback.onPlaybackState(PlaybackSignal.PLAYING)
        track = track!!.copy(packageName = "another.app", mediaId = "81")
        playback.onPlaybackState(PlaybackSignal.STOPPED)
        assertEquals(0, withdrawals)
    }

    @Test
    fun clearingMetadataWithdrawsEvenWithoutPauseNotification() {
        playback.onMetadata(81)
        playback.remember(lyrics(81))
        assertTrue(playback.trySubmit(81))
        playback.onMetadata(null)
        playback.onMetadata(null)
        assertEquals(1, withdrawals)
    }

    @Test
    fun clearedMediaSessionRejectsOutstandingRetryEvenIfHostIsBehind() {
        playback.onMetadata(81)
        cache = { lyrics(it) }
        playback.onMetadata(null)
        assertFalse(playback.trySubmit(81))
        assertTrue(submissions.isEmpty())
    }

    @Test
    fun stalePlayerIdCannotSuppressTheNextRetryAfterPublishingThePreviousTrack() {
        var player = song
        val delayed = Playback(bridge, { player }, { lyrics(it) }, { true })
        delayed.onMetadata(81)
        assertTrue(delayed.trySubmit(81))
        track = track!!.copy(mediaId = null, title = "Next")
        delayed.onMetadata(null, hasTrack = true)
        assertFalse(delayed.trySubmit(null))
        player = song.copy(id = 82, title = "Next")
        assertTrue(delayed.trySubmit(null))
        assertEquals(listOf("netease:81", "netease:82"), submissions.map { it.lyricId })
    }

    @Test
    fun retainsLineTimingWhenWordDataExceedsTheHostBridgeLimit() {
        val lines = List(400) { row ->
            val start = row * 4000L
            val words = List(40) { i ->
                val time = start + i * 100L
                PluginLyricWord("A", time, time + 100L)
            }
            PluginLyricLine(start, start + 4000L, "A".repeat(40), "译", "yi", words)
        }
        val doc = PluginLyricDoc(lines)
        assertTrue(doc.toJsonString().length > 512 * 1024)
        playback.remember(LocalLyrics(81, doc))
        assertTrue(playback.trySubmit(81))
        val sent = submissions.single()
        assertEquals(400, sent.lines.size)
        assertTrue(sent.lines.all { it.words.isEmpty() })
        assertEquals(lines.last().copy(words = emptyList()), sent.lines.last())
        playback.onPlaybackState(PlaybackSignal.PAUSED, 4_200)
        track = track!!.copy(isPlaying = false, positionMs = 4_200)
        assertTrue(playback.tryRefreshPaused())
        assertEquals(listOf(sent, sent), submissions)
    }

    @Test
    fun rechecksMissingMediaIdWhenPlayerDataArrivesLate() {
        var player: PlayingSong? = null
        track = track!!.copy(mediaId = null)
        val delayed = Playback(bridge, { player }, { lyrics(it) }, { true })
        delayed.onMetadata(null, hasTrack = true)
        assertFalse(delayed.trySubmit(null))
        player = song.copy(id = 80, title = "Old")
        assertFalse(delayed.trySubmit(null))
        player = song
        assertTrue(delayed.trySubmit(null))
        assertEquals("netease:81", submissions.single().lyricId)
    }

    @Test
    fun aCacheHitIsUpgradedByCapturedWordTimingThenStopsOnSessionEnd() {
        val root = temp.newFolder("cache")
        root.resolve("Cache/Lyric").mkdirs()
        root.resolve("Cache/Lyric/81").writeText("""{"musicId":81,"lrc":"[00:01.00]cache"}""")
        val parser = NeteaseLyricsTest.FakeHostParser()
        val source = LyricCache(null, root)
        cache = { source.read(it, parser) }
        playback.onMetadata(81)
        assertTrue(playback.trySubmit(81))
        assertEquals("cache", submissions.single().lines.single().text)

        val reader = LyricDataReader(LocalLyricsTest.LyricData::class.java)
        val snapshot = reader.capture(LocalLyricsTest.LyricData())!!
        val loaded = LocalLyrics.fromJson(snapshot, parser)!!
        playback.remember(loaded)
        assertTrue(playback.trySubmit(loaded.id))
        val line = submissions.last().lines.single()
        assertEquals("A", line.words.single().text)
        assertEquals("字符", line.translation)
        assertEquals("zi fu", line.phonetic)

        playback.onMetadata(null)
        assertFalse(playback.trySubmit(81))
        playback.onMetadata(81)
        assertTrue(playback.trySubmit(81))
        assertEquals(3, submissions.size)
    }

    @Test
    fun aCacheMissNeverMarksASongAsInstrumental() {
        assertFalse(playback.trySubmit(81))
        assertEquals(0, instrumentals)
        playback.remember(LocalLyrics(81, null))
        assertTrue(playback.trySubmit(81))
        assertEquals(1, instrumentals)
    }

    private fun lyrics(id: Long, label: String = "test") =
        LocalLyrics(id, PluginLyricDoc(listOf(PluginLyricLine(1000, 1500, label))))
}
