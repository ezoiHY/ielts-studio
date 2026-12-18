# IELTS Studio 安卓版

Mac 版 IELTS Studio 的随身伴侣，用 Kotlin + Jetpack Compose 编写，支持 Android 8.0 及以上。为什么这样做、怎么分期，见 [安卓版迁移方案](../安卓版迁移方案.md)。

目前能用：今日页、每日背词（三遍学习、错词重测、跨轮抽查）、词库查询、设置（考试日期、自动发音），以及和 Mac 版同步背词记录。

## 环境

- Android Studio，以及 Android SDK（compileSdk 37）。
- 用 Android Studio 打开 `android/` 目录即可。它会自动生成 `local.properties`，里面写着 `sdk.dir`。
- 在命令行构建时，先把 `JAVA_HOME` 指向 Android Studio 自带的 JDK：

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
```

## 常用命令

以下命令都在 `android/` 目录下执行。

运行对照测试（从 Swift 测试移植，在电脑上直接跑）：

```bash
./gradlew :core:test
```

打调试包，输出到 `app/build/outputs/apk/debug/app-debug.apk`：

```bash
./gradlew :app:assembleDebug
```

安装到已连接的手机或模拟器：

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

打 release 包。已开启 R8 压缩，用 debug 签名，只供自己安装：

```bash
./gradlew :app:assembleRelease
```

## 用 Mac 上的学习记录验证兼容性

不要让测试直接打开 Mac 正在使用的数据库，先用 SQLite 做一份只读备份：

```bash
sqlite3 "file:$HOME/Library/Application Support/IELTSStudio/study.db?mode=ro" ".backup '/tmp/study-copy.db'"
```

然后用这份副本跑兼容测试。测试会读出背词状态、解码所有轮次记录：

```bash
./gradlew :core:test --tests '*MacDatabaseTest*' -Pmac.studydb=/tmp/study-copy.db
```

## 与 Mac 同步

1. 在 Mac 版左侧栏打开「同步 → 手机同步」，点「开始配对」。第一次配对时，macOS 可能询问是否允许 IELTS Studio 访问本地网络或接受传入连接，选允许。
2. 在手机上打开「设置 → 与 Mac 同步 → 扫码同步」，扫 Mac 上的二维码。扫不了就选「手动输入」，填 Mac 上显示的地址和配对码。
3. 两台设备要连同一个 Wi-Fi。同步完成后，两边是同一份背词记录；各自没背完的那一轮会保留。

合并规则见 [迁移方案的「同步设计」](../安卓版迁移方案.md#同步设计二期背词记录已完成)。手机替换数据库前会留一份 `study-before-sync.db`，Mac 合并前会在 `~/Library/Application Support/IELTSStudio/phone-sync-backups/` 留备份（最近 5 份）。

### 不动真实数据联调

Mac 端有一个手动测试，用一份数据副本当同步服务，端口 52580，配对码 135790：

```bash
mkdir -p /tmp/sync-test
sqlite3 "file:$HOME/Library/Application Support/IELTSStudio/study.db?mode=ro" ".backup '/tmp/sync-test/mac.db'"
```

```bash
cd ../app && IELTS_SYNC_DB=/tmp/sync-test/mac.db IELTS_SYNC_SERVE=600 IELTS_SYNC_COUNT=3 swift test --filter testServeForEmulator
```

服务收满 `IELTS_SYNC_COUNT` 次同步、或 `IELTS_SYNC_SERVE` 秒后退出。模拟器里在「手动输入」填 `10.0.2.2:52580` 和 `135790`，真机填 Mac 的局域网地址。合并前的备份在副本旁边的 `backups/` 里。可选：`IELTS_SYNC_EXAM` 设定 Mac 一侧的考试日期（Unix 秒），`IELTS_SYNC_CODE` 换配对码。

## 目录

- `core/`：纯 Kotlin 模块。包括从 Swift 移植的学习算法（FSRS-6、背词计划、掌握度、轮次），`StudyStore`（与 Mac 版同一套表结构和 SQL），以及同步客户端 `sync/`。
- `app/`：Compose 界面、系统朗读、生命周期处理。词库资源直接引用 `../app/Sources/IELTSStudio/WordBank/`，不另外复制。

## 与 Mac 版保持一致

修改 Mac 版的背词逻辑后，要同步修改对应的 Kotlin 文件，并确保 `./gradlew :core:test` 通过。

| Mac 版（`app/Sources/IELTSStudio/`） | 安卓版（`core/src/main/kotlin/local/ieltsstudio/core/`） |
|---|---|
| `Data/WordBank.swift` | `words/WordBank.kt` |
| `Data/WordFocus.swift` | `words/WordFocus.kt` |
| `Data/WordExamples.swift` | `words/WordExample.kt` |
| `Study/WordMemory.swift` | `words/WordMemory.kt` |
| `Study/DailyWords.swift` | `words/DailyWords.kt` |
| `Study/WordMastery.swift` | `words/WordMastery.kt` |
| `Study/WordRound.swift` | `words/WordRound.kt` |
| `Data/StudyStore.swift`、`StudyStore+DailyWords.swift`、`StudyStore+WordRounds.swift`、`StudyStore+WordMastery.swift`、`DailyActivity.swift` | `store/StudyStore.kt` |
| `Data/SQLite.swift` | `store/SqlDb.kt` |
| `Views/Vocab/WordSession.swift` | `app/…/ui/WordSessionScreen.kt`、`WordSessionViewModel.kt` |

同步是同一个协议的两端，改请求头、二维码格式或合并规则时两端一起改，并把 `PhoneSync.protocolVersion` 和 `SyncTarget.PROTOCOL` 一起加一：

| Mac 版（`app/Sources/IELTSStudio/`） | 安卓版 |
|---|---|
| `Data/PhoneSync.swift`：合并、快照、请求处理 | `core/…/sync/SyncFiles.kt`：导出、检查快照、放回未完成的轮次 |
| `Data/PhoneSyncServer.swift`：局域网 HTTP 服务 | `core/…/sync/SyncClient.kt`：HTTP 客户端 |
| `Views/Sync/PhoneSyncView.swift`：配对页、二维码 | `core/…/sync/SyncTarget.kt`、`QrDecoder.kt`，`app/…/ui/SyncScreen.kt`、`SyncViewModel.kt` |

另外两条约定：

- 枚举常量名与 Swift 的 raw value 相同，因为这些值会写进数据库。不要改名。
- 轮次状态 JSON 里的日期沿用 Swift 默认格式，即从 2001-01-01 起算的秒数。这样同一个 study.db 两端都能打开。

## 已知差异

- 语境实练还没移植，所以背词时不会像 Mac 版那样，优先安排在语境实练里用错的词。
- 手机上不能生成 AI 例句。内置例句覆盖前 120 个主题词，另有 37 个词；和 Mac 同步后，Mac 上生成过的例句也会带过来。其余词遇到语境填空时会提示「留待补练」，不影响分数。
- 目前只在 Android 17 模拟器上验证过，还没有在真机上测试，包括同步时用相机扫码。部分国产手机没有自带英文语音，需要在系统设置里另装语音引擎。
- 同步走局域网内的明文 HTTP，所以 App 允许明文流量（`usesCleartextTraffic`）。以后把 targetSdk 升到 37 时，要确认新系统是否要求单独申请局域网访问权限。
