/*
 * Copyright (c) 2026 HChenX
 *
 * Licensed under the MIT License. See LICENSE in the project root for details.
 *
 * SPDX-License-Identifier: MIT
 */

package com.example.slx.sample

import com.hchen.hooktool.kt.MissingPolicy
import com.hchen.hooktool.kt.argOrNull
import com.hchen.hooktool.kt.hook
import com.hchen.superlyricx.plugin.api.AppHookContext
import com.hchen.superlyricx.plugin.api.AppHookPlugin
import com.hchen.superlyricx.plugin.api.LyricFormatHint
import com.hchen.superlyricx.plugin.api.SubmitOptions
import com.hchen.superlyricx.plugin.api.TimeoutPolicy

/**
 * Sample [AppHookPlugin] executed inside a declared music app process (e.g. Apple Music / Spotify).
 *
 * Unified Hook writing convention:
 * - Always write hooks directly with **HookTool 4.0 DSL** (`hook(...)`, `Reflect.*`, `HookFactory`),
 *   keeping plugin code concise and consistent with SuperLyricX core.
 * - **Zero DexKit required** for unobfuscated / stable classes!
 * - Use lazy `context.dexKit` ONLY when locating obfuscated class/method descriptors, then still
 *   install the hook through HookTool 4.0 (`hook(method) { ... }`).
 */
class SampleAppHookPlugin : AppHookPlugin {

    override fun onHookPackage(context: AppHookContext) {
        context.logger.i("SampleAppHookPlugin initialized in ${context.packageName} (${context.processName})")

        // Pure APP_HOOK plugins can configure automatic track-switch core hold directly without
        // needing a companion RESOLVER class (overrides static manifest appHookPolicy dynamically).
        val fallback = context.config.getBoolean("fallback_to_core", true)
        context.bridge.setAutoHoldPolicy(
            packageName = context.packageName,
            enabled = true,
            timeoutMs = 3_500L,
            timeoutPolicy = if (fallback) TimeoutPolicy.FALLBACK_TO_CORE else TimeoutPolicy.STAY_SILENT,
        )

        // 1. Direct bare HookTool 4.0 DSL hook (no DexKit wrapper needed!)
        hook("com.example.music.LyricController", context.appClassLoader) {
            onMissing(MissingPolicy.IGNORE)

            method("onTrackChanged", String::class.java) {
                before {
                    // Hold SuperLyricX core briefly while waiting for the music app's own lyric callback.
                    // If the timeout expires without a submission, core automatically falls back.
                    context.bridge.holdTrack(
                        packageName = context.packageName,
                        timeoutMs = 3_500L,
                        timeoutPolicy = TimeoutPolicy.FALLBACK_TO_CORE,
                    )
                }
            }

            method("onLyricPayload", String::class.java) {
                after {
                    val rawTtml = argOrNull<String>(0)
                    val meta = context.bridge.currentTrack() ?: return@after
                    if (rawTtml.isNullOrBlank()) {
                        if (context.config.getBoolean("fallback_to_core", true)) {
                            context.bridge.releaseToCore(context.packageName)
                        }
                        return@after
                    }
                    // Submit to SuperLyricX coordinator (SuperLyricX remains the sole publisher!)
                    context.bridge.submitRawLyric(
                        packageName = context.packageName,
                        rawText = rawTtml,
                        format = LyricFormatHint.TTML,
                        meta = meta,
                        options = SubmitOptions(
                            enableCoreOffsetCalibration = context.config.getBoolean("enable_core_calibration", false),
                            sourceLabel = "Sample TTML",
                        ),
                    )
                }
            }
        }

        // 2. Optional: Only when target classes/methods are obfuscated, locate via lazy DexKit
        //    and hook the located Method with HookTool 4.0:
        //
        // context.dexKit.open(context.applicationInfo.sourceDir).use { bridge ->
        //     val targetMethod = bridge.findMethod { ... }
        //         .singleOrNull()
        //         ?.getMethodInstance(context.appClassLoader)
        //     if (targetMethod != null) {
        //         hook(targetMethod) {
        //             after { ... }
        //         }
        //     }
        // }
    }
}
