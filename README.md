# vivo 健康小桥 — 本机 Health Connect 桥

把 vivo 手机上「vivo 健康」已经记录的 **睡眠、心率、血氧、今日活动（步数/距离/活动热量）和最近一条锻炼**
复制一份到你本机的 **Health Connect**。Health Connect 是系统的公共健康数据池：**任何你在系统里授予了
读取权限的应用或软件都能读**，不限于 Muse——别的健康/运动 App、自己的小工具也可以。每个 App 能读到哪些
数据类型，由它在 Health Connect 里申请并获得的权限决定。

这个仓库是 [Akari Pulse](https://github.com/yoruuuchan/akari-pulse) 的**简化本机版**：去掉了原版的网络、
relay、RPC 和闭源 AAR，只保留「读 vivo 数据 → 写本机 Health Connect」。

> ⚠️ 非 vivo 官方项目，与 vivo / Akari Pulse 作者没有隶属或背书关系；**只用于你自己的设备、你自己的数据**。
> 只在 iQOO 13（V2408A，Android 17）一台真机上验证过；其他机型/系统未验证。不是医疗器械，数据仅供参考。
> 它使用 vivo 私有的 provider / 权限（通过 ADB 授权），上游 API 变化、系统更新或厂商限制都可能让读取失效；
> 是否允许这样做取决于你所在地区法律和 vivo 的服务条款，请自行判断。**这是非官方互操作，可能随时失效。**

## 工作方式

```
vivo 健康（sleep / care JSON、计步 provider）
        │  (app 私有 provider 读取，无网络)
        ▼
vivo 健康小桥  ──写──▶  本机 Health Connect  ──读──▶  任何获授权的 Health Connect 应用（Muse 等）
```

- **不只服务 Muse。** 本应用不绑定、不推送任何特定读取方，只负责把数据写进 Health Connect；系统里任何
  获得了对应读取权限的软件都能读（包括其他健康/运动 App、自己写的小工具等）。读取权限由你在系统里逐个应用控制。
  不同 App 申请的数据类型不同；比如 Muse 的权限页里没有血氧，那是 Muse 自己没申请，不是 HC 里没有这个概念。
- **没有 INTERNET 权限**，没有网络请求，没有 relay / RPC / WebView / okhttp；数据只在本机。
- 7 个 Health Connect 写权限：睡眠、心率、血氧、步数、距离、活动热量（运动消耗的卡路里）、锻炼。
- `WorkManager` 周期同步：最近一次配置 **每小时**（系统可能因 Doze/省电推迟），App 里可点「立即同步」；
  打开 App 只刷新界面，写入 HC 靠周期或手动同步。
- 去重：每条记录有固定的 `clientRecordId`；`files/sync-ledger.tsv` 记指纹，数值没变不重写；同 id 重写是覆盖。
- 数据源：
  - 心率 / 血氧 ← care JSON 的 `heartValue` / `saO2Value`
  - 睡眠 ← `content://com.vivo.health.provider/sleep`
  - 步数 / 距离 / 活动热量 ← `com.vivo.assistant.step.provider` 的今日活动
  - 锻炼 ← care JSON 的 `exercise*`（最近一条，`exerciseType=2` 映射为户外跑步）
- 没有数据的指标显示 `--` 或跳过（如本机测试时睡眠/血氧没有测量值）；不伪造。
- 不会把压力写进 Health Connect（HC 没有对应类型，也没有压力相关权限）。

## 环境

- JDK 17（原构建用 Amazon Corretto 17.0.21.1）
- Android SDK：`compileSdk = 35`、`targetSdk = 35`、`minSdk = 28`、build-tools `35.0.0`
- Gradle 8.13（仓库带 wrapper；`gradle/wrapper/gradle-wrapper.properties`）
- Kotlin 2.3.0、Compose（BOM 2025.06.01）、Health Connect `connect-client 1.1.0-beta01`、WorkManager 2.11.2 等
- 一台已授权 ADB 的 iQOO/vivo 手机（真机是 iQOO 13 / V2408A / Android 17）
- 构建依赖从 Google Maven / Maven Central 下载；**运行时 App 不联网**

## 构建

```bash
# Windows
gradlew.bat testDebugUnitTest assembleDebug

# macOS / Linux
./gradlew testDebugUnitTest assembleDebug
```

- `local.properties` 里的 `sdk.dir` 不提交；请设置 `ANDROID_HOME` 或本地创建 `local.properties`。
- 构建时如有代理需求，在**你自己的** `~/.gradle/gradle.properties` 里设 `systemProp.http(s).proxy*`，
  不要提交进仓库。
- 我们的最后一次本地构建：28 个 JVM 单测通过（HealthRecordMapperTest 21 + SyncLedgerTest 7），
  `lintDebug` 0 error / 18 个提示性 warning；APK 为 debug 构建。
- 构建产物：`app/build/outputs/apk/debug/app-debug.apk`（不提交）。

## 安装与授权

1. 安装：`adb install -r app/build/outputs/apk/debug/app-debug.apk`
2. 打开 App，在「Health Connect 写权限」里授权 7 项（睡眠、心率、血氧、步数、距离、活动热量、锻炼）。
   也可用 ADB 逐个授予，例如：
   `adb shell pm grant dev.akari.pulse.bridge android.permission.health.WRITE_EXERCISE`
3. **vivo 私有权限需要 ADB 激活一次**（重新安装 APK 后会清掉，需要重跑）：

   ```powershell
   powershell -ExecutionPolicy Bypass -File .\scripts\bootstrap-vivo-private-health.ps1
   ```

   脚本需要 `adb` 在 PATH 里、手机已授权 USB 调试；它会授 `com.vivo.health.widget.permission` 并回读验证。
   该权限是 vivo 私有的 `signature|privileged` 权限，第三方安装不会自动拿到；如果 ROM 拒绝授权，脚本会报 FAIL。
   另需 `com.vivo.assistant.StepProvider`（manifest 里声明；部分机型需手动 `pm grant`）。
4. 回到 App 点「立即同步」；以后每 1 小时自动同步一次。
5. 在 Health Connect → 应用权限 中可看到本应用已写入的 7 类数据（本机实测心率/步数/距离/活动热量/锻炼可见）。

## 权限与安全

最终 APK 声明 14 项权限（无 `INTERNET`）：

- 7 个 Health Connect 写权限：`android.permission.health.WRITE_SLEEP / WRITE_HEART_RATE /
  WRITE_OXYGEN_SATURATION / WRITE_STEPS / WRITE_DISTANCE / WRITE_ACTIVE_CALORIES_BURNED / WRITE_EXERCISE`
- `com.vivo.health.widget.permission`（ADB 授权）、`com.vivo.assistant.StepProvider`
- WorkManager 传递的 `WAKE_LOCK`、`ACCESS_NETWORK_STATE`、`RECEIVE_BOOT_COMPLETED`、`FOREGROUND_SERVICE`
- `androidx.core` 动态接收器保护权限 1 项

其它：`allowBackup=false`、`fullBackupContent=false`、`dataExtractionRules` 不备份任何数据、
`usesCleartextTraffic=false`；没有 okhttp / RPC / WebView / 健康数据日志文件。
**已知限制**：debug 构建是 `debuggable=true`；Health Connect 客户端是 beta；一些旧机型/旧版 vivo 健康
可能没有这些私有 provider（App 会显示不可用/无数据，不会伪造）；私有权限和接口可能被系统更新关闭。
不要把 debug APK 当安全产品使用；若要公开发布 release，请自行配置签名、重新审计并把 `debuggable` 关掉。

## 目录

```
app/src/main/java/dev/akari/pulse/bridge/
  phonehealth/   读 vivo 私有 provider（sleep / care JSON / step provider）
  healthconnect/ 映射并写 Health Connect 记录
  sync/          WorkManager 周期任务、同步账本、状态存储
  ui/            Compose 界面：权限、状态、立即同步
app/src/test/    28 个 JVM 单测
scripts/bootstrap-vivo-private-health.ps1   vivo 私有权限的 ADB 引导/回读脚本
gradle/ gradlew gradlew.bat               Gradle wrapper
```

## 许可与致谢

- 本项目基于 **Akari Pulse**（<https://github.com/yoruuuchan/akari-pulse>，原仓库自带 **AGPL-3.0** LICENSE）
  简化改写而来，遵循 **AGPL-3.0** 发布；完整许可见同目录 `LICENSE`，归属说明见 `NOTICE.md`。
- 英文：This project is a simplified local-only derivative of Akari Pulse, licensed under AGPL-3.0.
  It is not affiliated with vivo or with the Akari Pulse authors.
- 第三方依赖（AndroidX、Kotlin、Kotlinx Serialization、Health Connect client 等）按其各自许可（Apache-2.0 等）使用。
- 非官方项目；vivo、vivo WATCH、Health Connect 等名称/商标归各自权利人。
