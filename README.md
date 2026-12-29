# SuperLyricX Plugin Template

Official `.slxp` plugin development template for [SuperLyricX](https://github.com/HChenX/SuperLyricX).

## Core Principles

- **Unified HookTool 4.0 Toolchain**: Write hooks directly using `HookTool 4.0` DSL (`hook(...) { method(...) { before/after } }`, `Reflect.*`, `HookFactory`) — **no DexKit wrapper required** for unobfuscated classes! Use `context.dexKit` ONLY when locating obfuscated descriptors, then still hook via HookTool 4.0.
- **Strict Kind Boundaries & Decoupled `APP_HOOK` Auto-Hold**:
  - **`APP_HOOK`**: Runs only inside target music app processes (`entries.resolver` is disallowed). Pure `APP_HOOK` plugins can declare `appHookPolicy` in `slxp-plugin-manifest.json` (and/or call `context.bridge.setAutoHoldPolicy(...)` dynamically) so SuperLyricX holds its built-in online/audio search on track switch without needing a companion `RESOLVER` class.
  - **`RESOLVER`**: Runs only inside SuperLyricX's isolated `:plugin` process with zero LSPosed scopes (`entries.appHook`, `appHookPolicy`, and hook-only permissions `HOOK_TARGET_APP` / `DEXKIT` are strictly forbidden).
  - **`HYBRID`**: Use when a plugin combines lightweight in-app hooks with an isolated `:plugin` resolver — `AppHookPlugin` can forward extracted song IDs/tokens to its own `LyricResolverPlugin.onAppHookMessage(...)` via `context.bridge.sendToResolver(...)` (authenticated and relayed by `system_server`) so network fetches run outside the target music app.
- **Explicit Scope Declaration**: Every plugin (both `APP_HOOK`/`HYBRID` and `RESOLVER`) **must** declare non-empty `targetPackages` in `slxp-plugin-manifest.json`.
  - For `APP_HOOK`/`HYBRID`: list concrete music app packages; SuperLyricX proactively prompts the user and uses libxposed 102 `requestScope` on install/enable, and automatically calls `removeScope` (reference-counted) on disable/uninstall.
  - For `RESOLVER`: list concrete packages or `["*"]`; SuperLyricX checks conflicts without requesting LSPosed hook scopes.
- **Organic Engine Interaction & Single Publisher**: Plugins never publish directly to `SuperLyricApi` v3/v4. Plugins submit lyrics (`submitLyric`/`submitRawLyric`), hold tracks (`holdTrack`), borrow core online lookup (`fetchOnlineLyrics`), opt into core offset calibration, or delegate back to core (`Proceed`/`releaseToCore`), while SuperLyricX arbitrates and remains the sole publisher.
- **Zero-PR Organization Publishing**: Submit a one-time onboarding issue at [SuperLyricX-Plugins/submission](https://github.com/SuperLyricX-Plugins/submission) to receive your dedicated repository `SuperLyricX-Plugins/<plugin-id>` with `maintain` permissions. Every GitHub Release containing a `.slxp` asset is indexed automatically!

## Quick Start

1. Request your org repository via [SuperLyricX-Plugins/submission](https://github.com/SuperLyricX-Plugins/submission) (or click **Use this template** for local experiments).
2. Edit `slxp-plugin-manifest.json` (`id` must match your org repo name, e.g., `com.example.slx.applemusic`, and declare non-empty `targetPackages`).
3. Implement `AppHookPlugin` (with HookTool 4.0 DSL) and/or `LyricResolverPlugin` under `src/main/kotlin/`.
4. Build your `.slxp` package:

```bash
./gradlew packageSlxp
```

The output `.slxp` archive and `.sha256` checksum are written to `build/outputs/slxp/`.

5. Test locally in SuperLyricX via **Plugins -> Top-right `+` (Import `.slxp`)**.
6. Push a Git tag (e.g. `git tag v1.0.0 && git push --tags`) to publish your GitHub Release — `SuperLyricX-Plugins/submission` automatically validates and updates `index.json`!

## License & Automatic Copyright Headers

- This template repository is licensed under the **[MIT License](./LICENSE)**.
- Plugins created from this template are free to use any open-source license you prefer (MIT, Apache-2.0, GPL-3.0, etc.) — update `LICENSE` and `defaultTemplateLicenseHeader` in `build.gradle.kts` accordingly.
- Automatic copyright header tasks are built in:
  - `./gradlew applyLicenseHeaders` — inserts or updates the SPDX copyright header across all `.kt`/`.java` files under `src/`.
  - `./gradlew checkLicenseHeaders` — verifies all source files carry the expected header (also runs as part of `./gradlew check`).
