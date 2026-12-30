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
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Parses NetEase Cloud Music lyric payloads (API `lyric/new` response or app cache) into
 * SuperLyricX's [PluginLyricDoc].
 *
 * Supported inputs:
 * - NetEase lyric JSON containing `lrc`, `yrc`, `tlyric`, `romalrc`, `ytlrc` or `yromalrc`
 *   channels, where each channel is either a string or an object with a `lyric` field.
 * - Bare LRC / YRC text.
 *
 * Word-by-word `yrc` is preferred over line-by-line `lrc`; translation and romanization are
 * attached as sidecar channels. All actual format parsing and translation alignment is done by
 * the host-supplied [PluginLyricParser]. Track metadata (title/artist/duration) is left for the
 * caller to copy onto the returned document.
 */
internal object NeteaseLyrics {
    private const val ALIGN_TOLERANCE_MS = 400L

    private const val KEY_YRC = "yrc"
    private const val KEY_LRC = "lrc"
    private const val KEY_TLYRIC = "tlyric"
    private const val KEY_YTLRC = "ytlrc"
    private const val KEY_ROMALRC = "romalrc"
    private const val KEY_YROMALRC = "yromalrc"
    private const val KEY_LYRIC = "lyric"

    /** Word-timed translation is preferred when available, matching NetEase's yrc channel. */
    private val TRANSLATION_KEYS = listOf("yrcTranslateLyric", KEY_YTLRC, "lrcTranslateLyric", KEY_TLYRIC)

    /** Word-timed romanization is preferred when available. */
    private val ROMANIZATION_KEYS = listOf("yrcRomeLyric", KEY_YROMALRC, "lrcRomeLyric", KEY_ROMALRC)

    /** All channel keys, used to unwrap stringified channel objects. */
    private val CHANNEL_KEYS = listOf(
        KEY_YRC,
        KEY_LRC,
        KEY_TLYRIC,
        KEY_YTLRC,
        KEY_ROMALRC,
        KEY_YROMALRC,
    )

    private val YRC_LINE = Regex("""^\[\d{1,12},\d{1,12}]""")
    private val LRC_LINE = Regex("""^\[\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?]""")

    /**
     * Parses [raw] and returns a non-empty lyric document, or `null` when no usable lyric data
     * is present. Never throws on malformed input.
     */
    fun parse(raw: String, parser: PluginLyricParser): PluginLyricDoc? {
        val text = raw.trim().removePrefix("\uFEFF").trim()
        if (text.isEmpty()) return null

        if (text.startsWith("{")) {
            val obj = parseJsonObjectStrict(text)
            if (obj != null) return parseChannels(obj, parser)
            // Not a JSON object: might be bare YRC whose first line is a JSON metadata header.
        }

        return parseMain(text, parser)
    }

    fun parseChannels(obj: JSONObject, parser: PluginLyricParser): PluginLyricDoc? {
        var doc = parseMain(channelText(obj, KEY_YRC), parser)
            ?: parseMain(channelText(obj, KEY_LRC), parser)
            ?: return null

        // The host preserves existing translations. Fill any remaining gaps from LRC.
        for (key in TRANSLATION_KEYS) {
            val translationText = channelText(obj, key) ?: continue
            val translationDoc = parseSidecar(translationText, parser) ?: continue
            val merged = runCatching { parser.mergeTranslation(doc, translationDoc) }.getOrNull()
                ?: continue
            if (merged.lines.isEmpty()) continue
            doc = merged
            if (doc.lines.all { !it.translation.isNullOrBlank() }) break
        }

        // Romanization: the host API has no phonetic merge entry point, so align the parsed
        // lines by timestamp (same tolerance/first-wins rules as the host translation merger).
        for (key in ROMANIZATION_KEYS) {
            val romalrcText = channelText(obj, key) ?: continue
            val romalrcDoc = parseSidecar(romalrcText, parser) ?: continue
            doc = attachPhonetic(doc, romalrcDoc)
            if (doc.lines.all { !it.phonetic.isNullOrBlank() }) break
        }

        return doc.takeIf { it.lines.isNotEmpty() }
    }

    private fun parseMain(text: String?, parser: PluginLyricParser): PluginLyricDoc? {
        if (text == null) return null
        return parseDoc(text, parser)
    }

    // NetEase uses // to mark lines without a translation or romanization.
    // These entries must not occupy a timestamp and block the alternate channel.
    private fun parseSidecar(text: String, parser: PluginLyricParser): PluginLyricDoc? {
        val doc = parseDoc(text, parser) ?: return null
        val lines = doc.lines.filterNot { it.text.isBlank() || it.text.trim() == "//" }
        return if (lines.isEmpty()) null else doc.copy(lines = lines)
    }

    private fun parseDoc(text: String, parser: PluginLyricParser): PluginLyricDoc? {
        val cleaned = sanitize(text)
        if (cleaned.isEmpty()) return null
        val hint = formatHintFor(cleaned) ?: return null
        // Pass every argument explicitly so the call never depends on Kotlin default-argument
        // helpers of the host interface.
        val doc = runCatching {
            parser.parse(cleaned, hint, "", "", "", 0L, null)
        }.getOrNull() ?: return null
        return doc.takeIf { it.lines.isNotEmpty() }
    }

    /**
     * Extracts the lyric body of a channel. Supports a raw string, an object with a `lyric`
     * field, and a string containing either of those JSON shapes.
     */
    private fun channelText(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return extractChannelText(obj.opt(key), 0)
    }

    private fun extractChannelText(value: Any?, depth: Int): String? {
        if (value == null || value == JSONObject.NULL || depth > 3) return null
        return when (value) {
            is JSONObject -> {
                val lyric = if (value.has(KEY_LYRIC) && !value.isNull(KEY_LYRIC)) {
                    value.opt(KEY_LYRIC)
                } else {
                    null
                }
                when (lyric) {
                    is String -> lyric.trim().takeIf { it.isNotEmpty() }
                    is JSONObject -> extractChannelText(lyric, depth + 1)
                    else -> unwrapChannelObject(value, depth)
                }
            }

            is String -> {
                val trimmed = value.trim()
                if (trimmed.isEmpty()) {
                    null
                } else if (trimmed.startsWith("{")) {
                    // A stringified channel object, e.g. {"version":1,"lyric":"..."} or a
                    // nested {"lrc":...}; if it is not a complete JSON object treat it as raw
                    // lyric text (YRC headers are JSON lines but not a single JSON value).
                    val nested = parseJsonObjectStrict(trimmed)
                    if (nested == null) trimmed else extractChannelText(nested, depth + 1)
                } else {
                    trimmed
                }
            }

            else -> null
        }
    }

    private fun unwrapChannelObject(obj: JSONObject, depth: Int): String? {
        for (key in CHANNEL_KEYS) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val nested = extractChannelText(obj.opt(key), depth + 1)
            if (nested != null) return nested
        }
        return null
    }

    /**
     * Removes NetEase YRC JSON credit header lines (e.g. `{"t":0,"c":[{"tx":"作词: "}]}`) so
     * they never reach the host parser; they have no lyric timeline and are not lyric text.
     */
    private fun sanitize(text: String): String {
        val normalized = text.replace("\uFEFF", "")
        if (normalized.indexOf('{') < 0) return normalized.trim()
        val out = StringBuilder(normalized.length)
        for (line in normalized.lineSequence()) {
            val trimmed = line.trim()
            if (isMetadataJsonLine(trimmed)) continue
            out.append(line).append('\n')
        }
        return out.toString().trim()
    }

    private fun isMetadataJsonLine(trimmed: String): Boolean {
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return false
        val obj = parseJsonObjectStrict(trimmed) ?: return false
        return obj.has("c") || obj.has("t")
    }

    /**
     * Parses [text] as a complete JSON object, rejecting JSON values followed by trailing
     * content (org.json accepts that, which would misread bare YRC starting with a metadata
     * JSON line as a JSON payload).
     */
    fun parseJsonObjectStrict(text: String): JSONObject? {
        return try {
            val tokener = JSONTokener(text)
            val value = tokener.nextValue()
            if (value !is JSONObject) return null
            if (tokener.nextClean() != '\u0000') return null
            value
        } catch (_: Throwable) {
            null
        }
    }

    private fun formatHintFor(text: String): LyricFormatHint? {
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (YRC_LINE.containsMatchIn(line)) return LyricFormatHint.YRC
            if (LRC_LINE.containsMatchIn(line)) return LyricFormatHint.LRC
        }
        return null
    }

    /**
     * Attaches romanization as [PluginLyricLine.phonetic] by matching line start timestamps,
     * using the same 400 ms tolerance and first-wins rule as the host translation merger.
     * Returns the same instance when nothing was attached.
     */
    private fun attachPhonetic(doc: PluginLyricDoc, roman: PluginLyricDoc): PluginLyricDoc {
        val entries = roman.lines
            .filter { it.text.isNotBlank() }
            .map { it.startMs to it.text.trim() }
            .sortedBy { it.first }
        if (entries.isEmpty()) return doc

        val used = BooleanArray(entries.size)
        var changed = false
        val updated = doc.lines.map { line ->
            var bestIndex = -1
            var bestDiff = Long.MAX_VALUE
            for (i in entries.indices) {
                if (used[i]) continue
                val diff = kotlin.math.abs(entries[i].first - line.startMs)
                if (diff <= ALIGN_TOLERANCE_MS && diff < bestDiff) {
                    bestDiff = diff
                    bestIndex = i
                }
            }
            if (bestIndex < 0) {
                line
            } else {
                used[bestIndex] = true
                if (!line.phonetic.isNullOrBlank()) return@map line
                changed = true
                line.copy(phonetic = entries[bestIndex].second)
            }
        }
        return if (changed) doc.copy(lines = updated) else doc
    }
}
