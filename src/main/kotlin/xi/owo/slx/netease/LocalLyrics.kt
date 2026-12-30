/*
 * Copyright (c) 2026 HChenX
 *
 * Licensed under the MIT License. See LICENSE in the project root for details.
 *
 * SPDX-License-Identifier: MIT
 */

package xi.owo.slx.netease

import com.hchen.superlyricx.plugin.api.PluginLyricDoc
import com.hchen.superlyricx.plugin.api.PluginLyricParser
import org.json.JSONObject
import java.io.File

/** A null document is reserved for an explicit pureMusic flag, never a cache miss. */
internal data class LocalLyrics(val id: Long, val doc: PluginLyricDoc?) {
    companion object {
        fun fromJson(data: JSONObject, parser: PluginLyricParser): LocalLyrics? {
            val id = data.optString("musicId").toLongOrNull()?.takeIf { it > 0 } ?: return null
            if (data.optBoolean("pureMusic") || data.optBoolean("isPureMusic")) {
                return LocalLyrics(id, null)
            }
            val doc = NeteaseLyrics.parseChannels(data, parser) ?: return null
            return LocalLyrics(id, doc)
        }
    }
}

/** Capture just the immutable fields, without retaining a player, view or LyricData instance. */
internal class LyricDataReader(type: Class<*>) {
    private val getId = type.getMethod("getMusicId")
    private val getters = mapOf(
        "lrc" to "getLrc",
        "yrc" to "getYrc",
        "lrcTranslateLyric" to "getLrcTranslateLyric",
        "yrcTranslateLyric" to "getYrcTranslateLyric",
        "lrcRomeLyric" to "getLrcRomeLyric",
        "yrcRomeLyric" to "getYrcRomeLyric",
        "pureMusic" to "isPureMusic",
    ).mapNotNull { (key, name) ->
        runCatching { key to type.getMethod(name) }.getOrNull()
    }

    fun capture(data: Any): JSONObject? {
        val id = (getId.invoke(data) as? Number)?.toLong() ?: return null
        if (id <= 0) return null
        return JSONObject().apply {
            put("musicId", id)
            for ((key, method) in getters) {
                when (val value = runCatching { method.invoke(data) }.getOrNull()) {
                    is String -> if (value.isNotBlank()) put(key, value)
                    is Boolean -> put(key, value)
                }
            }
        }
    }
}

internal class LyricCache(files: File?, cache: File?) {
    // Paths relative to getExternalFilesDir(null) and getExternalCacheDir() in Cloud Music.
    private val roots = listOfNotNull(
        files?.resolve("LrcDownload"),
        cache?.resolve("Download/Lyric"),
        cache?.resolve("lrcDownload"),
        cache?.resolve("Cache/Lyric"),
        cache?.resolve("lrcCache"),
    )

    fun read(id: Long, parser: PluginLyricParser): LocalLyrics? {
        if (id <= 0) return null
        for (root in roots) {
            val result = runCatching {
                val path = root.resolve(id.toString())
                val size = path.length()
                if (size !in 1..MAX_BYTES || !path.isFile) return@runCatching null
                // Bound the actual read even if Cloud Music is replacing the file concurrently.
                val bytes = ByteArray(size.toInt())
                path.inputStream().use { input ->
                    java.io.DataInputStream(input).readFully(bytes)
                    if (input.read() != -1) return@runCatching null
                }
                val raw = bytes.decodeToString(throwOnInvalidSequence = true).trim().removePrefix("\uFEFF")
                val data = NeteaseLyrics.parseJsonObjectStrict(raw) ?: return@runCatching null
                if (data.optString("musicId").toLongOrNull() != id) return@runCatching null
                LocalLyrics.fromJson(data, parser)
            }.getOrNull()
            if (result != null) return result
        }
        return null
    }

    private companion object {
        const val MAX_BYTES = 1024L * 1024L
    }
}
