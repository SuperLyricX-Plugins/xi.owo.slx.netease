# 网易云音乐本地歌词 SuperLyricX 插件 (`xi.owo.slx.netease`)

基于 [SuperLyricX Plugin API](https://github.com/HChenX/SuperLyricX) 与 [SuperLyricX-Plugin-Template](https://github.com/HChenX/SuperLyricX-Plugin-Template) 构建的纯 `APP_HOOK` 插件，面向网易云音乐（`com.netease.cloudmusic`）。

插件从网易云已加载的歌词对象或当前歌曲的本地缓存取词，通过宿主发布，支持逐字 YRC、逐行 LRC、翻译、音译，以及网易云明确标记的纯音乐；不发起网络请求，不修改缓存。

## 已测试版本

以下版本经过实机实验，可使用本项目的歌词读取与暂停/回退刷新：

| 网易云音乐版本 | versionCode | 状态 |
| --- | --- | --- |
| 9.4.25 | 9004025 | 已测试 |

其他版本请自行测试。状态为「已测试」的版本已有 LSPosed 实机验证；未测试版本可能因类名、字段或缓存路径变化而不兼容。遇到问题时请附上网易云音乐版本、SuperLyricX 模块版本和 LSPosed 日志。

插件读取网易云音乐的类与方法签名：通过 `LyricInfo.getLyricInfo(LyricData)` 获取已加载歌词，通过 `MediaSession.setMetadata` / `setPlaybackState` 判断当前歌曲与播放状态，并在暂停拖动时核对 `PlayService.seek(int)` 与媒体会话进度。所需接口不可用时保留应用原始上报；插件不调用播放、暂停或跳转命令。

## 使用要求

- Android 11 或更高版本。
- Root 与 LSPosed/libxposed 兼容环境。
- 目标包名为 `com.netease.cloudmusic`。
- SuperLyricX 已启用系统框架作用域，并支持插件 API 1 与 HookTool 4.0。
- 插件与网易云音乐需要分别安装、启用，并在导入、启用或修改设置后重启网易云音乐。

## 安装

1. 从 [Releases](https://github.com/SuperLyricX-Plugins/xi.owo.slx.netease/releases) 下载 `xi.owo.slx.netease-v1.0.0.slxp`（或使用项目 `dist/` 中同名文件）。
2. 在 SuperLyricX 的「插件」页点击右上角「+」，导入该文件。
3. 启用插件，按提示允许网易云音乐作用域，并确认网易云音乐未被宿主列入黑名单。
4. 强行停止并重新打开网易云音乐。
5. 播放一首已有歌词的歌曲，在 SuperLyricX 或已连接的歌词显示端查看结果。若未出现，可先在网易云打开该曲歌词页，让应用加载歌词。

插件不发起网络请求，也不会主动要求网易云下载歌词。**默认只等本地歌词**。没有可用歌词时保持静默，迟到的本地回调仍可生效。插件设置中可以开启「缺词时交给 SuperLyricX」，等待 3.5 秒后允许宿主按自己的设置匹配或识曲；「允许宿主校准时间偏移」默认关闭。修改设置后需重启网易云音乐。

## 架构与实现

| 能力模块 | 实现位置 | 说明 |
| --- | --- | --- |
| 歌词解析与通道合并 | `NeteaseLyrics.kt` | 处理 `lrc`/`yrc`/`tlyric`/`romalrc`/`ytlrc`/`yromalrc` 及缓存字段；优先逐字 YRC，合并翻译与音译 |
| 已加载歌词读取 | `LocalLyrics.kt` | `LyricData` 字段抓取、缓存读取、纯音乐标记 |
| Hook 入口 | `NeteasePlugin.kt` | `LyricInfo.getLyricInfo`、`MediaSession.setMetadata` / `setPlaybackState`、`PlayService.seek` |
| 播放判定与提交 | `Playback.kt`、`PausedSeek.kt` | 核对宿主曲目与进度、提交本地歌词、暂停/回退刷新、媒体状态校正 |
| 清单与图标 | `slxp-plugin-manifest.json` / `icon.png` | `APP_HOOK`、作用域 `com.netease.cloudmusic`、设置项与权限 |

## 功能与工作方式

- 仅在网易云音乐主进程和 `:play` 进程安装 Hook。通过 `LyricInfo.getLyricInfo(LyricData)` 获取原始时间轴；后台线程优先处理已加载歌词，每个进程最多保留 4 首解析结果。
- 监听 `MediaSession.setMetadata` 与 `setPlaybackState`。按当前歌曲的正整数 ID 读取下表中同名的无后缀 JSON，最多读取 1 MiB；文件里的 `musicId` 必须一致。插件不扫描目录，不修改缓存，不记录歌词内容。
- 暂停/回退：先拖回再暂停、先暂停再拖回都会保留歌词，并在 SuperLyricX 的暂停进度与网易云一致后补发完整时间轴，刷新到回退位置。真正停止、切歌、退出和释放媒体会话仍会清理对应歌词；恢复播放或再次拖动会取消等待并更新目标位置。
- 提交前核对宿主的播放状态、活动包名和 `mediaId`。当宿主无法提供有效 ID 时，要求 `PlayService.getPlayingMusicInfo()` 的 ID、歌名、歌手与可用时长匹配。
- 跳过末尾损坏的 JSON 缓存，继续尝试其余路径；忽略译文或音译中的 `//` 占位符，用另一通道补齐对应行；逐字数据超过宿主传输上限时，尝试保留整首逐行歌词、译文和音译。
- 空缓存、坏文件、未收录的歌词都不会被当成纯音乐。
- 两个进程独立运行。若它们都提交同一首歌，宿主可能收到两次结果。宿主 API 不提供原子的曲目校验与提交，极快切歌时仍需在真机检查。

| 根目录 | 按优先级尝试的相对路径 |
| --- | --- |
| `getExternalFilesDir(null)` | `LrcDownload/<id>` |
| `getExternalCacheDir()` | `Download/Lyric/<id>`、`lrcDownload/<id>`、`Cache/Lyric/<id>`、`lrcCache/<id>` |

当外部缓存目录不可用时，按网易云的备用目录 `Download/netease/cloudmusic/com.netease.cloudmusic/cache` 尝试相同路径。

## 兼容性和验证

已核对网易云音乐 **9.4.25（9004025）** 安装包中的方法签名、歌曲 ID 和缓存路径。67 项本地测试使用合成数据，覆盖缓存读取、解析、曲目核对、暂停回拖和提交。另用 SuperLyricX 源码版本 `0b356c8` 的 `SlxpArchiveValidator` 校验包。模拟播放流程使用宿主的歌词解析器、播放时钟、`LyricDocAdapter` 和 SuperLyricApi 4.0，检查回拖后旧版单行、旧版完整歌词和新版完整消息选中的行。模拟媒体会话配合宿主的 `PlaybackStates` 和 `StopGate`，验证暂停回拖不会触发停止确认、真实停止仍可确认。暂停与回退场景已在 LSPosed 真机检查，其他场景仍建议实机核对。其他版本如果改动类名、字段或存储路径，可能只有其中一条取词路径可用。

建议在真机检查以下场景。

- 关闭联网回退，播放一首已有歌词缓存的本地歌曲，确认不打开歌词页也能出词。在线歌曲能否离线播放仍由网易云决定。
- 播放有逐字时间和译文的歌曲，打开歌词页，检查时间和翻译。快速切换两首歌，检查上一首的迟到回调不会覆盖当前歌曲。
- 先暂停，等待进度静止，向前拖回有歌词的位置并保持暂停。等待两秒，检查 SuperLyricX 的 API 页仍显示当前歌名、回退后的进度与歌词。再次拖动后恢复播放，检查是否从新位置继续。
- 选择第 42 秒和第 7 秒歌词不同的歌曲。播放到第 42 秒，拖回第 7 秒并立即暂停，检查状态栏和通知栏是否显示第 7 秒的歌词。暂停中再拖到另一句，确认显示随之更新。恢复播放后应从当前进度继续。
- 切到上一首并立即暂停，检查旧歌词是否消失。恢复时应只显示上一首的歌词。
- 暂停，切换到另一播放器，再回到网易云恢复同一首歌。检查歌词是否重新出现。

暂停刷新依赖网易云通过 MediaSession 提供有效进度。插件在约 2.8 秒内最多核对 5 次。若两端进度一直不一致、歌词不可用或宿主拒绝提交，插件会停止重试，调试日志可见 `Cloud Music pause refresh timed out`。暂停补发使用网易云原始时间轴，恢复时再按设置允许宿主重新校准。

如果没有歌词，先看 LSPosed 日志中是否有 `Cloud Music hooks installed`。其中 `LyricInfo` 是已加载歌词入口，`MediaSession` 负责切歌，`PlaybackState` 用于暂停刷新和恢复播放。`Seek` 表示暂停拖动处理是否安装成功。排查时提供四个开关的结果、网易云版本和宿主版本即可，无需上传歌曲或歌词缓存。

## v1.0.0 发行说明

- 首个公开发行版：支持已加载歌词与本地缓存、逐字 YRC、逐行 LRC、翻译、音译与纯音乐识别。
- 修复暂停/回退场景：先暂停再回退、先拖回再暂停都会保留并刷新到回退位置的歌词；切歌、停止、释放会话仍会正确清理。
- 监听 `PlayService.seek(int)`，仅在已暂停的活动会话中核对歌曲 ID、拖动时间、位置和播放器内部状态后，才纠正网易云误报给 Android 的停止状态；不调用播放、暂停或跳转命令。确认接口不可用时保留应用原始上报。
- 媒体会话缺少歌曲 ID 时等待播放信息更新后再次核对；跳过损坏缓存并尝试其他位置；忽略译文或音译中的 `//` 占位符；超长逐字歌词会降级为逐行并保留时间轴、翻译与音译。
- 不联网，默认本地优先；可在设置中开启缺词交由 SuperLyricX、允许宿主校准偏移。导入后请强行停止并重新打开网易云音乐。

## 本地构建与发布

使用 JDK 21、Android SDK Command-line Tools、SDK Platform 36 和 Build Tools 36.0.0。将 `ANDROID_HOME` 指向 SDK 根目录，确保 `java` 对应 JDK 21。首次构建需要访问 Gradle、Google Maven、Maven Central 和 JitPack。

```sh
export ANDROID_HOME="$HOME/Android/Sdk"
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "platform-tools" "platforms;android-36" "build-tools;36.0.0"
sh gradlew --max-workers=2 testDebugUnitTest packageSlxp
(cd build/outputs/slxp && sha256sum -c xi.owo.slx.netease-v1.0.0.slxp.sha256)
```

产物位于 `build/outputs/slxp/`：

- `xi.owo.slx.netease-v1.0.0.slxp`
- `xi.owo.slx.netease-v1.0.0.slxp.sha256`

在 SuperLyricX 中点击 **插件 -> 右上角 `+`（导入本地 `.slxp`）** 即可安装测试；推送至 `SuperLyricX-Plugins/xi.owo.slx.netease` 并打标签 `git tag v1.0.0 && git push --tags` 即可自动发布并被商店索引。Windows 上可用 `gradlew.bat testDebugUnitTest packageSlxp`。

## License

[MIT License](./LICENSE)

## 参考与许可

工程采用 [官方插件模板](https://github.com/HChenX/SuperLyricX-Plugin-Template) 和 [插件 API](https://github.com/HChenX/SuperLyricX/tree/main/plugin-api)。参考了 [音璃](https://github.com/SuperLyricX-Plugins/io.github.whitemoon319.slx.yinli) 的本地优先策略、[波点音乐](https://github.com/SuperLyricX-Plugins/com.hchen.slx.bodian) 的 APP_HOOK 等待策略和 [Apple Music](https://github.com/SuperLyricX-Plugins/hk.uwu.slx.applemusic) 的媒体会话校验。项目采用 MIT 许可，模板许可保留于 [LICENSE](./LICENSE)。
