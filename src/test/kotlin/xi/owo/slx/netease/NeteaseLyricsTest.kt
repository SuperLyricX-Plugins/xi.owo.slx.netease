/*
 * Copyright (c) 2026 HChenX
 *
 * Licensed under the MIT License. See LICENSE in the project root for details.
 *
 * SPDX-License-Identifier: MIT
 */

package xi.owo.slx.netease

import com.hchen.superlyricx.plugin.api.LyricFormatHint
import com.hchen.superlyricx.plugin.api.PluginLyricDoc
import com.hchen.superlyricx.plugin.api.PluginLyricLine
import com.hchen.superlyricx.plugin.api.PluginLyricParser
import com.hchen.superlyricx.plugin.api.PluginLyricWord
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Synthetic, offline tests for [NeteaseLyrics].
 *
 * [FakeHostParser] mirrors the relevant behavior of SuperLyricX's host parser: it parses
 * LRC/YRC into [PluginLyricDoc] and merges translations by timestamp with a 400 ms tolerance.
 */
class NeteaseLyricsTest {

    // --- JSON channel handling -------------------------------------------------------------

    @Test
    fun parsesLrcObjectAndMergesTranslationAndRomanization() {
        val parser = FakeHostParser()
        val raw = JSONObject().apply {
            put("lrc", JSONObject().apply {
                put("version", 1)
                put("lyric", "[00:01.00]Hello\n[00:05.00]World")
            })
            put("tlyric", JSONObject().apply {
                put("version", 1)
                put("lyric", "[00:01.00]你好\n[00:05.00]世界")
            })
            put("romalrc", JSONObject().apply {
                put("version", 1)
                put("lyric", "[00:01.00]ni hao\n[00:05.00]shi jie")
            })
        }.toString()

        val doc = NeteaseLyrics.parse(raw, parser)

        assertNotNull(doc)
        doc!!
        assertEquals(2, doc.lines.size)
        assertEquals("Hello", doc.lines[0].text)
        assertEquals(1_000L, doc.lines[0].startMs)
        assertEquals("你好", doc.lines[0].translation)
        assertEquals("ni hao", doc.lines[0].phonetic)
        assertTrue(doc.lines[0].words.isEmpty())
        assertEquals("World", doc.lines[1].text)
        assertEquals("世界", doc.lines[1].translation)
        assertEquals("shi jie", doc.lines[1].phonetic)
        assertEquals(LyricFormatHint.LRC, parser.formats.first())
    }

    @Test
    fun prefersWordTimedYrcOverLrc() {
        val parser = FakeHostParser()
        val raw = JSONObject().apply {
            put("lrc", JSONObject().apply {
                put("lyric", "[00:01.00]Hello\n[00:03.00]World")
            })
            put("yrc", JSONObject().apply {
                put("lyric", "[1000,2500](1000,500,0)Hel(1500,1000,0)lo(2500,1000,0)World")
            })
        }.toString()

        val doc = NeteaseLyrics.parse(raw, parser)

        assertNotNull(doc)
        doc!!
        assertEquals(1, doc.lines.size)
        val line = doc.lines[0]
        assertEquals(LyricFormatHint.YRC, parser.formats.first())
        assertEquals(1_000L, line.startMs)
        assertEquals(3_500L, line.endMs)
        assertEquals("HelloWorld", line.text)
        assertEquals(3, line.words.size)
        assertEquals("Hel", line.words[0].text)
        assertEquals(1_000L, line.words[0].startMs)
        assertEquals(1_500L, line.words[0].endMs)
        assertEquals("lo", line.words[1].text)
        assertEquals(1_500L, line.words[1].startMs)
        assertEquals(2_500L, line.words[1].endMs)
        assertEquals("World", line.words[2].text)
        assertEquals(2_500L, line.words[2].startMs)
        assertEquals(3_500L, line.words[2].endMs)
    }

    @Test
    fun prefersYtlrcAndYromalrcVariants() {
        val parser = FakeHostParser()
        val raw = JSONObject().apply {
            put("yrc", "[1000,1500](1000,500,0)Hel(1500,1000,0)lo")
            put("ytlrc", "[00:01.00]ytlrc译")
            put("tlyric", "[00:01.00]tlyric译")
            put("yromalrc", "[00:01.00]yromalrc音")
            put("romalrc", "[00:01.00]romalrc音")
        }.toString()

        val doc = NeteaseLyrics.parse(raw, parser)

        assertNotNull(doc)
        doc!!
        assertEquals("ytlrc译", doc.lines[0].translation)
        assertEquals("yromalrc音", doc.lines[0].phonetic)
    }

    @Test
    fun fallsBackToTlyricAndRomalrcWhenWordTimedVariantsAreEmpty() {
        val parser = FakeHostParser()
        val raw = JSONObject().apply {
            put("lrc", "[00:02.00]Hello")
            put("ytlrc", JSONObject().apply { put("lyric", "") })
            put("tlyric", "[00:02.00]你好")
            put("yromalrc", "")
            put("romalrc", "[00:02.00]ni hao")
        }.toString()

        val doc = NeteaseLyrics.parse(raw, parser)

        assertNotNull(doc)
        doc!!
        assertEquals("你好", doc.lines[0].translation)
        assertEquals("ni hao", doc.lines[0].phonetic)
    }

    @Test
    fun acceptsChannelsAsDirectStrings() {
        val parser = FakeHostParser()
        val raw = JSONObject().apply {
            put("lrc", "[00:01.00]Hello")
            put("tlyric", "[00:01.00]你好")
            put("romalrc", "[00:01.00]ni hao")
        }.toString()

        val doc = NeteaseLyrics.parse(raw, parser)

        assertNotNull(doc)
        doc!!
        assertEquals(1, doc.lines.size)
        assertEquals("Hello", doc.lines[0].text)
        assertEquals("你好", doc.lines[0].translation)
        assertEquals("ni hao", doc.lines[0].phonetic)
    }

    @Test
    fun acceptsChannelsAsJsonEncodedStrings() {
        val parser = FakeHostParser()
        val raw = JSONObject().apply {
            put("lrc", JSONObject().apply {
                put("version", 1)
                put("lyric", "[00:01.00]Hello")
            }.toString())
            put("tlyric", JSONObject().apply {
                put("lyric", "[00:01.00]你好")
            }.toString())
        }.toString()

        val doc = NeteaseLyrics.parse(raw, parser)

        assertNotNull(doc)
        doc!!
        assertEquals("Hello", doc.lines[0].text)
        assertEquals("你好", doc.lines[0].translation)
    }

    @Test
    fun fallsBackToLrcWhenYrcMissingEmptyOrUnparseable() {
        val parser = FakeHostParser()
        val lrc = "[00:01.00]Hello\n[00:05.00]World"

        val missing = JSONObject().apply {
            put("lrc", lrc)
        }.toString()
        assertEquals(2, NeteaseLyrics.parse(missing, parser)!!.lines.size)

        val empty = JSONObject().apply {
            put("yrc", JSONObject().apply { put("lyric", "   ") })
            put("lrc", lrc)
        }.toString()
        assertEquals(2, NeteaseLyrics.parse(empty, parser)!!.lines.size)

        val garbage = JSONObject().apply {
            put("yrc", "not a lyric")
            put("lrc", lrc)
        }.toString()
        assertEquals(2, NeteaseLyrics.parse(garbage, parser)!!.lines.size)
    }

    @Test
    fun fallsBackToLrcWhenYrcOnlyHasMetadataHeader() {
        val parser = FakeHostParser()
        val raw = JSONObject().apply {
            put("yrc", """{"t":0,"c":[{"tx":"作词: "},{"tx":"某人"}]}""")
            put("lrc", "[00:01.00]Hello")
        }.toString()

        val doc = NeteaseLyrics.parse(raw, parser)

        assertNotNull(doc)
        doc!!
        assertEquals(1, doc.lines.size)
        assertEquals("Hello", doc.lines[0].text)
        assertTrue(doc.lines[0].words.isEmpty())
    }

    // --- bare text -------------------------------------------------------------------------

    @Test
    fun parsesBareLrcWithBomAndCrLf() {
        val parser = FakeHostParser()
        val raw = "\uFEFF[00:01.00]Hello\r\n[00:03.50]World\r\n"

        val doc = NeteaseLyrics.parse(raw, parser)

        assertNotNull(doc)
        doc!!
        assertEquals(2, doc.lines.size)
        assertEquals("Hello", doc.lines[0].text)
        assertEquals(1_000L, doc.lines[0].startMs)
        assertEquals("World", doc.lines[1].text)
        assertEquals(3_500L, doc.lines[1].startMs)
        assertEquals(LyricFormatHint.LRC, parser.formats.single())
    }

    @Test
    fun parsesBareYrc() {
        val parser = FakeHostParser()
        val raw = "[0,1000](0,500,0)Hi(500,500,0)!"

        val doc = NeteaseLyrics.parse(raw, parser)

        assertNotNull(doc)
        doc!!
        assertEquals(1, doc.lines.size)
        assertEquals("Hi!", doc.lines[0].text)
        assertEquals(2, doc.lines[0].words.size)
        assertEquals(500L, doc.lines[0].words[1].startMs)
        assertEquals(1_000L, doc.lines[0].words[1].endMs)
        assertEquals(LyricFormatHint.YRC, parser.formats.single())
    }

    // --- NetEase YRC metadata header -------------------------------------------------------

    @Test
    fun stripsYrcJsonMetadataLinesBeforePassingToHostParser() {
        val parser = FakeHostParser()
        val yrc = """
            {"t":0,"c":[{"tx":"作词: "},{"tx":"某人"}]}
            {"t":1000,"c":[{"tx":"作曲: "},{"tx":"某人"}]}
            [1000,1500](1000,500,0)Hel(1500,1000,0)lo
        """.trimIndent()
        val tlyric = """
            {"t":0,"c":[{"tx":"翻译: "}]}
            [00:01.00]你好
        """.trimIndent()
        val raw = JSONObject().apply {
            put("yrc", JSONObject().apply { put("lyric", yrc) })
            put("tlyric", JSONObject().apply { put("lyric", tlyric) })
        }.toString()

        val doc = NeteaseLyrics.parse(raw, parser)

        assertNotNull(doc)
        doc!!
        assertEquals(1, doc.lines.size)
        assertEquals("Hello", doc.lines[0].text)
        assertEquals("你好", doc.lines[0].translation)
        assertFalse(parser.receivedTexts.any { it.contains("\"tx\"") })
        assertFalse(parser.receivedTexts.any { it.contains("作词") })
        assertFalse(parser.receivedTexts.any { it.contains("翻译") })
    }

    @Test
    fun stripsLeadingMetadataFromBareYrc() {
        val parser = FakeHostParser()
        val raw = """
            {"t":0,"c":[{"tx":"作词: "},{"tx":"某人"}]}
            [0,1000](0,500,0)Hi(500,500,0)!
        """.trimIndent()

        val doc = NeteaseLyrics.parse(raw, parser)

        assertNotNull(doc)
        doc!!
        assertEquals(1, doc.lines.size)
        assertEquals("Hi!", doc.lines[0].text)
        assertFalse(parser.receivedTexts.any { it.contains("{") })
    }

    // --- sidecar alignment -----------------------------------------------------------------

    @Test
    fun attachesPartialTranslationOnlyToMatchingLines() {
        val parser = FakeHostParser()
        val raw = JSONObject().apply {
            put("lrc", "[00:01.00]Hello\n[00:05.00]World")
            put("tlyric", "[00:05.00]世界")
        }.toString()

        val doc = NeteaseLyrics.parse(raw, parser)

        assertNotNull(doc)
        doc!!
        assertEquals(2, doc.lines.size)
        assertNull(doc.lines[0].translation)
        assertEquals("世界", doc.lines[1].translation)
    }

    @Test
    fun attachesRomanizationWithinAlignmentToleranceOnly() {
        val parser = FakeHostParser()
        val raw = JSONObject().apply {
            put("lrc", "[00:01.00]Hello\n[00:05.00]World")
            put("romalrc", "[00:01.30]ni hao\n[00:05.50]shi jie")
        }.toString()

        val doc = NeteaseLyrics.parse(raw, parser)

        assertNotNull(doc)
        doc!!
        assertEquals(2, doc.lines.size)
        assertEquals("ni hao", doc.lines[0].phonetic)
        assertNull(doc.lines[1].phonetic)
    }

    @Test
    fun doesNotAttachTranslationWithMismatchedTimestamps() {
        val parser = FakeHostParser()
        val raw = JSONObject().apply {
            put("lrc", "[00:01.00]Hello")
            put("tlyric", "[00:10.00]你好")
        }.toString()

        val doc = NeteaseLyrics.parse(raw, parser)

        assertNotNull(doc)
        doc!!
        assertNull(doc.lines[0].translation)
        assertNull(doc.lines[0].phonetic)
    }

    // --- word-timed sidecar channels -------------------------------------------------------

    @Test
    fun mergesWordTimedTranslationAndRomanizationChannels() {
        val parser = FakeHostParser()
        val raw = JSONObject().apply {
            put("yrc", JSONObject().apply {
                put("lyric", "[1000,2000](1000,500,0)Hel(1500,1500,0)lo")
            })
            put("ytlrc", JSONObject().apply {
                put("lyric", "[1000,2000](1000,500,0)你(1500,1500,0)好")
            })
            put("yromalrc", JSONObject().apply {
                put("lyric", "[1000,2000](1000,500,0)ni (1500,1500,0)hao")
            })
        }.toString()

        val doc = NeteaseLyrics.parse(raw, parser)

        assertNotNull(doc)
        doc!!
        assertEquals(1, doc.lines.size)
        assertEquals("Hello", doc.lines[0].text)
        assertEquals("你好", doc.lines[0].translation)
        assertEquals("ni hao", doc.lines[0].phonetic)
        assertTrue(doc.lines[0].words.isNotEmpty())
    }

    @Test
    fun returnsNullWhenOnlyYrcMetadataHeaderExists() {
        val parser = FakeHostParser()
        val raw = JSONObject().apply {
            put("yrc", """{"t":0,"c":[{"tx":"作词: "}]}""" + "\n")
        }.toString()

        assertNull(NeteaseLyrics.parse(raw, parser))
    }

    // --- invalid input ---------------------------------------------------------------------

    @Test
    fun returnsNullForInvalidInputs() {
        val parser = FakeHostParser()
        val invalidInputs = listOf(
            "",
            "   \n\t ",
            "not a lyric at all",
            "\uFEFF",
            "{}",
            "[]",
            "null",
            """{"foo":"bar"}""",
            """{"lrc":123}""",
            """{"lrc":""}""",
            """{"lrc":{"version":1,"lyric":""}}""",
            """{"yrc":{"lyric":"   "},"lrc":null}""",
            """{"lrc":"{broken json"}""",
            """{"lrc":"[00:01.00]"}""",
            "{",
            "[00:01.00]",
        )

        for (raw in invalidInputs) {
            assertNull("expected null for input: $raw", NeteaseLyrics.parse(raw, parser))
        }
    }

    @Test
    fun returnsNullWhenHostParserRejectsEverything() {
        val parser = RejectingParser()
        assertNull(NeteaseLyrics.parse("[00:01.00]Hello", parser))
        assertNull(NeteaseLyrics.parse("""{"lrc":"[00:01.00]Hello"}""", parser))
    }

    @Test
    fun keepsMainLyricsWhenHostTranslationMergeFails() {
        val parser = ThrowingMergeParser()
        val raw = JSONObject().apply {
            put("lrc", "[00:01.00]Hello")
            put("tlyric", "[00:01.00]你好")
        }.toString()

        val doc = NeteaseLyrics.parse(raw, parser)

        // A failing translator must not break the primary lyrics.
        assertNotNull(doc)
        doc!!
        assertEquals(1, doc.lines.size)
        assertEquals("Hello", doc.lines[0].text)
        assertNull(doc.lines[0].translation)
    }

    // --- test doubles ----------------------------------------------------------------------

    private class RejectingParser : PluginLyricParser {
        override fun parse(
            rawText: String,
            format: LyricFormatHint,
            title: String,
            artist: String,
            album: String,
            durationMs: Long,
            lyricId: String?,
        ): PluginLyricDoc? = null

        override fun parseBytes(
            rawBytes: ByteArray,
            format: LyricFormatHint,
            title: String,
            artist: String,
            album: String,
            durationMs: Long,
            lyricId: String?,
        ): PluginLyricDoc? = null

        override fun mergeTranslation(primary: PluginLyricDoc, translation: PluginLyricDoc): PluginLyricDoc =
            primary
    }

    private class ThrowingMergeParser : FakeHostParser() {
        override fun mergeTranslation(primary: PluginLyricDoc, translation: PluginLyricDoc): PluginLyricDoc {
            throw IllegalStateException("merge failed")
        }
    }

    internal open class FakeHostParser : PluginLyricParser {
        val formats = ArrayList<LyricFormatHint>()
        val receivedTexts = ArrayList<String>()

        override fun parse(
            rawText: String,
            format: LyricFormatHint,
            title: String,
            artist: String,
            album: String,
            durationMs: Long,
            lyricId: String?,
        ): PluginLyricDoc? {
            formats += format
            receivedTexts += rawText
            if (rawText.isBlank()) return null
            val lines = ArrayList<PluginLyricLine>()
            for (rawLine in rawText.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty()) continue
                parseYrcLine(line)?.let { lines += it; continue }
                parseLrcLine(line)?.let { lines += it }
            }
            if (lines.isEmpty()) return null
            lines.sortBy { it.startMs }
            for (i in lines.indices) {
                val line = lines[i]
                if (line.endMs <= line.startMs) {
                    val end = if (i + 1 < lines.size) lines[i + 1].startMs else line.startMs + 3_000L
                    lines[i] = line.copy(endMs = end)
                }
            }
            return PluginLyricDoc(
                lines = lines,
                title = title,
                artist = artist,
                album = album,
                durationMs = durationMs,
                lyricId = lyricId,
            )
        }

        override fun parseBytes(
            rawBytes: ByteArray,
            format: LyricFormatHint,
            title: String,
            artist: String,
            album: String,
            durationMs: Long,
            lyricId: String?,
        ): PluginLyricDoc? {
            if (rawBytes.isEmpty()) return null
            return parse(String(rawBytes, Charsets.UTF_8), format, title, artist, album, durationMs, lyricId)
        }

        override fun mergeTranslation(primary: PluginLyricDoc, translation: PluginLyricDoc): PluginLyricDoc {
            if (primary.isEmpty || translation.isEmpty) return primary
            val sorted = translation.lines.sortedBy { it.startMs }
            val used = BooleanArray(sorted.size)
            val updated = primary.lines.map { line ->
                var bestIndex = -1
                var bestDiff = Long.MAX_VALUE
                for (i in sorted.indices) {
                    if (used[i]) continue
                    val diff = abs(sorted[i].startMs - line.startMs)
                    if (diff <= 400L && diff < bestDiff) {
                        bestDiff = diff
                        bestIndex = i
                    }
                }
                if (bestIndex < 0) {
                    line
                } else {
                    used[bestIndex] = true
                    if (line.translation.isNullOrBlank()) {
                        line.copy(translation = sorted[bestIndex].text)
                    } else {
                        line
                    }
                }
            }
            return primary.copy(lines = updated)
        }

        private fun parseYrcLine(line: String): PluginLyricLine? {
            val m = YRC_LINE.find(line) ?: return null
            val start = m.groupValues[1].toLong()
            val duration = m.groupValues[2].toLong()
            val body = m.groupValues[3]
            val tags = YRC_WORD.findAll(body).toList()
            if (tags.isEmpty()) {
                val text = body.trim()
                if (text.isEmpty()) return null
                return PluginLyricLine(startMs = start, endMs = start + duration, text = text)
            }
            val words = ArrayList<PluginLyricWord>(tags.size)
            for ((index, tag) in tags.withIndex()) {
                val segStart = tag.range.last + 1
                val segEnd = if (index + 1 < tags.size) tags[index + 1].range.first else body.length
                val wordText = body.substring(segStart, segEnd)
                if (wordText.isEmpty()) continue
                val wordStart = tag.groupValues[1].toLong()
                val wordDuration = tag.groupValues[2].toLong()
                words += PluginLyricWord(
                    text = wordText,
                    startMs = wordStart,
                    endMs = wordStart + wordDuration,
                )
            }
            if (words.isEmpty()) {
                val text = body.trim()
                if (text.isEmpty()) return null
                return PluginLyricLine(startMs = start, endMs = start + duration, text = text)
            }
            return PluginLyricLine(
                startMs = start,
                endMs = start + duration,
                text = words.joinToString("") { it.text },
                words = words,
            )
        }

        private fun parseLrcLine(line: String): PluginLyricLine? {
            val m = LRC_LINE.find(line) ?: return null
            val text = m.groupValues[4].trim()
            if (text.isEmpty()) return null
            val minutes = m.groupValues[1].toLong()
            val seconds = m.groupValues[2].toLong()
            val fraction = m.groupValues[3]
            val millis = when (fraction.length) {
                0 -> 0L
                1 -> fraction.toLong() * 100L
                2 -> fraction.toLong() * 10L
                else -> fraction.take(3).toLong()
            }
            val start = (minutes * 60L + seconds) * 1_000L + millis
            return PluginLyricLine(startMs = start, endMs = start, text = text)
        }

        private companion object {
            val YRC_LINE = Regex("""^\[(\d+),(\d+)](.*)$""")
            val YRC_WORD = Regex("""\((\d+),(\d+)(?:,-?\d+)?\)""")
            val LRC_LINE = Regex("""^\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?](.*)$""")
        }
    }
}
