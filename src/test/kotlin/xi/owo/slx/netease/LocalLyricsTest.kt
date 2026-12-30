/*
 * Copyright (c) 2026 HChenX
 *
 * Licensed under the MIT License. See LICENSE in the project root for details.
 *
 * SPDX-License-Identifier: MIT
 */

package xi.owo.slx.netease

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalLyricsTest {
    @get:Rule val temp = TemporaryFolder()
    private val parser = NeteaseLyricsTest.FakeHostParser()

    class LyricData(
        val musicId: Long = 81L,
        val lrc: String = "[00:01.00]fallback",
        val yrc: String = "[1000,500](1000,500,0)A",
        val yrcTranslateLyric: String = "[00:01.00]字符",
        val yrcRomeLyric: String = "[00:01.00]zi fu",
        val isPureMusic: Boolean = false,
    )

    @Test
    fun readsCloudMusicGettersAndAllowsMissingOptionalFields() {
        val reader = LyricDataReader(LyricData::class.java)
        val lyrics = LocalLyrics.fromJson(reader.capture(LyricData())!!, parser)!!
        assertEquals(81L, lyrics.id)
        val line = lyrics.doc!!.lines.single()
        assertEquals("A", line.words.single().text)
        assertEquals("字符", line.translation)
        assertEquals("zi fu", line.phonetic)
        assertNull(reader.capture(LyricData(musicId = 0)))
    }

    @Test
    fun fillsMissingTranslationsAndPhoneticsFromLineTimedChannels() {
        val data = JSONObject()
            .put("musicId", 88)
            .put("yrc", "[1000,500](1000,500,0)A\n[2000,500](2000,500,0)B")
            .put("yrcTranslateLyric", "[00:01.00]甲")
            .put("lrcTranslateLyric", "[00:01.00]一\n[00:02.00]乙")
            .put("yrcRomeLyric", "[00:01.00]jia")
            .put("lrcRomeLyric", "[00:01.00]yi\n[00:02.00]second")
        val lines = LocalLyrics.fromJson(data, parser)!!.doc!!.lines
        assertEquals(listOf("甲", "乙"), lines.map { it.translation })
        assertEquals(listOf("jia", "second"), lines.map { it.phonetic })
    }

    @Test
    fun placeholdersLeaveRoomForARealTranslationOrPhonetic() {
        val data = JSONObject().put("musicId", 81)
            .put("yrc", "[1000,500](1000,500,0)A")
            .put("yrcTranslateLyric", "[00:01.00]//")
            .put("yrcRomeLyric", "[00:01.00]//")
            .put("lrcTranslateLyric", "[00:01.00]甲")
            .put("lrcRomeLyric", "[00:01.00]jia")
        val line = LocalLyrics.fromJson(data, parser)!!.doc!!.lines.single()
        assertEquals("甲", line.translation)
        assertEquals("jia", line.phonetic)
    }

    @Test
    fun skipsCacheWithTrailingGarbageAndReadsTheNextValidCopy() {
        val files = temp.newFolder("files")
        val cache = temp.newFolder("cache")
        entry(files, "LrcDownload/81", 81, "stale").appendText("partial write")
        entry(cache, "Cache/Lyric/81", 81, "current")
        val result = LyricCache(files, cache).read(81, parser)!!
        assertEquals("current", result.doc!!.lines.single().text)
    }

    @Test
    fun pureMusicRequiresAnExplicitFlag() {
        val reader = LyricDataReader(LyricData::class.java)
        val data = reader.capture(LyricData(isPureMusic = true))!!
        assertEquals(LocalLyrics(81, null), LocalLyrics.fromJson(data, parser))
        assertNull(LocalLyrics.fromJson(JSONObject().put("musicId", 81), parser))
    }

    @Test
    fun readsOnlyTheRequestedSongAndPrefersDownloads() {
        val files = temp.newFolder("files")
        val cache = temp.newFolder("cache")
        val source = LyricCache(files, cache)
        entry(cache, "Cache/Lyric/81", 81, "cached")
        entry(files, "LrcDownload/81", 81, "downloaded")
        assertNull(source.read(82, parser))
        val line = source.read(81, parser)!!.doc!!.lines.single()
        assertEquals("downloaded", line.text)
        assertEquals("译", line.translation)
        assertEquals("yi", line.phonetic)
    }

    @Test
    fun rejectsWrongIdOversizeAndBrokenJsonThenTriesRemainingPaths() {
        val files = temp.newFolder("files")
        val cache = temp.newFolder("cache")
        val source = LyricCache(files, cache)
        entry(files, "LrcDownload/81", 82, "wrong")
        entry(cache, "Download/Lyric/81", 81, "huge").appendText(" ".repeat(1024 * 1024))
        entry(cache, "lrcDownload/81", 81, "broken").writeText("{")
        assertNull(source.read(81, parser))
        entry(cache, "Cache/Lyric/81", 81, "valid")
        assertEquals("valid", source.read(81, parser)!!.doc!!.lines.single().text)
    }

    private fun entry(root: File, path: String, id: Long, label: String): File = root.resolve(path).apply {
        parentFile!!.mkdirs()
        writeText(JSONObject().apply {
            put("musicId", id)
            put("lrc", "[00:03.00]$label")
            put("lrcTranslateLyric", "[00:03.00]译")
            put("lrcRomeLyric", "[00:03.00]yi")
        }.toString())
    }
}
