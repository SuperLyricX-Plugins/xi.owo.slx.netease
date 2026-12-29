/*
 * Copyright (c) 2026 HChenX
 *
 * Licensed under the MIT License. See LICENSE in the project root for details.
 *
 * SPDX-License-Identifier: MIT
 */

package com.example.slx.sample

import com.hchen.superlyricx.plugin.api.CoreFetchQuery
import com.hchen.superlyricx.plugin.api.CoreFetchResult
import com.hchen.superlyricx.plugin.api.LyricFormatHint
import com.hchen.superlyricx.plugin.api.LyricResolverPlugin
import com.hchen.superlyricx.plugin.api.ResolveResult
import com.hchen.superlyricx.plugin.api.ResolverPluginContext
import com.hchen.superlyricx.plugin.api.SubmitOptions
import com.hchen.superlyricx.plugin.api.TrackResolveContext

/**
 * Sample [LyricResolverPlugin] running inside SuperLyricX's isolated `:plugin` process.
 *
 * Demonstrates organic interaction:
 * - Fetches lyrics using host-provided [com.hchen.superlyricx.plugin.api.PluginHttpClient] & parser.
 * - Optionally calls `context.core.fetchOnlineLyrics(...)` to merge translations.
 * - Freely chooses to fall back to SuperLyricX's core pipeline (`ResolveResult.Proceed`) or
 *   handle exclusively (`ResolveResult.Handled`).
 */
class SampleResolverPlugin : LyricResolverPlugin {

    @Volatile
    private var pluginContext: ResolverPluginContext? = null

    override fun onLoad(context: ResolverPluginContext) {
        pluginContext = context
        context.logger.i("SampleResolverPlugin loaded on host v${context.hostVersionCode}")
    }

    override fun onAppHookMessage(packageName: String, action: String, payload: String) {
        // HYBRID plugins can receive song IDs / metadata forwarded from their AppHookPlugin via
        // `context.bridge.sendToResolver(...)` and perform network fetches cleanly inside `:plugin`.
        pluginContext?.logger?.d("Received app-hook message from $packageName: action=$action")
    }

    override fun resolve(context: TrackResolveContext): ResolveResult {
        val track = context.track
        if (track.title.isBlank()) return ResolveResult.Proceed()

        // Replace this stub with your custom API / local source lookup using `context.http`:
        val rawLyric: String? = null
        if (rawLyric.isNullOrBlank()) {
            val fallbackEnabled = context.config.getBoolean("fallback_to_core", true)
            return if (fallbackEnabled) {
                ResolveResult.Proceed()
            } else {
                ResolveResult.ExplicitNoLyrics()
            }
        }

        var doc = context.parser.parse(
            rawText = rawLyric,
            format = LyricFormatHint.AUTO,
            title = track.title,
            artist = track.artist,
            album = track.album,
            durationMs = track.durationMs,
        ) ?: return ResolveResult.Proceed()

        // Optional: borrow SuperLyricX's built-in online fetcher to merge Chinese translation
        if (context.config.getBoolean("merge_core_translation", false)) {
            val coreRes = context.core.fetchOnlineLyrics(
                CoreFetchQuery(
                    title = track.title,
                    artist = track.artist,
                    album = track.album,
                    durationMs = track.durationMs,
                )
            )
            if (coreRes is CoreFetchResult.Success) {
                doc = context.parser.mergeTranslation(doc, coreRes.doc)
            }
        }

        val useCalibration = context.config.getBoolean("enable_core_calibration", false)
        return ResolveResult.Handled(
            doc = doc,
            options = SubmitOptions(
                offsetMs = 0L,
                enableCoreOffsetCalibration = useCalibration,
                sourceLabel = "SampleResolver",
            ),
        )
    }
}
