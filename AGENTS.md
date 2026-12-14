# 项目概览

Installer：使用 Kotlin + Jetpack Compose 编写的 Android 安装器，支持 Shizuku / Dhizuku 授权静默安装，处理 APK / XAPK / APKS / APKM 及包含 APK 的 ZIP 压缩包，附带签名校验、安装失败分析与授权回退、内置 Termux PTY 终端、日志、主题与语言设置、应用自更新。UI 与部分设计参考 InstallerX-Revived。

- 编程语言：Kotlin（业务主体）；Java（hidden-api 隐藏 API 声明）；C（lib-terminal 的 JNI PTY 桥接）
- 构建工具：Gradle 9.9.2（Kotlin DSL）+ AGP 9.5.3，JDK 21，依赖统一走版本目录 `gradle/libs.versions.toml`
- 框架：Android Jetpack（Compose Material 3、Lifecycle/ViewModel、Navigation）、MaterialKolor（动态取色）、Shizuku API / Dhizuku-API、apksig（签名校验）、Termux PTY（终端）、Baseline Profile / Macrobenchmark
- 测试框架：JUnit4 / Espresso / UiAutomator / Macrobenchmark，仅 `:baselineprofile` 模块用于生成 Baseline Profile 与启动基准；`app` 模块暂无常规单元测试与仪器测试

## 架构说明

单 Activity + MVVM，状态单向流动：

- **UI 层** (`ui/`)：纯 Jetpack Compose。`MainActivity` 承载底部导航（Home / Shell / Logs / Settings），其余按功能拆分为 `ui.installer`（安装对话框）、`ui.lab`（高级与实验功能）、`ui.settings`、`ui.logs`、`ui.me`、`ui.changelog`、`ui.licenses`，另有 `ui.dialogs`、`ui.components`、`ui.theme`
- **状态层**：各页面使用独立 ViewModel（如 `SettingsViewModel`、`LabViewModel`、`ShellViewModel`），以 `StateFlow` 暴露状态，UI 通过 `collectAsState()` 订阅并回调事件
- **授权层** (`auth/`)：`Authorizer` 抽象各特权安装方式；`ShizukuInstallHelper` / `DhizukuInstallHelper` 分别走 Shizuku 与 Dhizuku 会话；`InstallDispatcher` 负责分发；`SmartAuthorizer` 按候选顺序回退尝试；`PrivilegeHelper` 统一管理授权模式与开关
- **安装层** (`install/`)：`XapkInstaller`（XAPK/APKS/APKM/ZIP，含与 APK 同名的 `.dm` dex 元数据自动匹配）、`MultiApkZip`（多 APK 逐个安装）、`PackageInfoHelper`（包信息解析）、`InstallFailureAnalyzer`（失败分析）、`LocalIntentReceiver`、`InstallCacheCleaner`
- **隐藏 API 层** (`hidden-api/`)：compileOnly 模块，提供 `android.content.pm`（IPackageManager / PackageInstaller / IPackageInstallerSession 等）与 `android.os`（ServiceManager / UserHandle）隐藏类声明，配合 hiddenapibypass 反射调用
- **终端层** (`lib-terminal/`)：Compose 终端（`ShellScreen` / `TerminalView` / `TerminalEmulator`）+ `ShellExecutor` + `TermuxBridge`（JNI，`termux_bridge.c`，基于 forkpty 的 PTY 子进程）
- **图标库** (`lib-icons/`)：集中存放所有通用 `ic_*` 矢量图标（namespace `dev.huidoudour.icons`），app 与 lib-terminal 通过 `implementation(project(":lib-icons"))` 依赖；应用自身 launcher 图标保留在 app
- **MT 文档提供器** (`lib-mtprovider/`)：内置 MTDataFilesProvider（第三方源码），供文件管理器访问应用目录
- **本地源码 / AAR 依赖**：`app/libs/*.aar` 存在时自动打入；`:hidden-api` 以 compileOnly 方式参与编译

## 项目结构说明

```
Installer/
├── app/                             主应用模块
│   ├── libs/*.aar                   本地 AAR（存在时自动打入）
│   └── src/main/
│       ├── aidl/                    IIntentReceiver / IIntentSender 接口
│       ├── assets/git_commits.md    构建时自动生成的提交记录
│       ├── keepRules/               混淆保留规则
│       ├── java/dev/huidoudour/installer/
│       │   ├── App.kt               Application 入口
│       │   ├── auth/                授权器：Shizuku / Dhizuku / 分发 / 回退
│       │   ├── install/             安装解析：XAPK、多 APK、失败分析
│       │   ├── ui/                  Compose 页面（installer/lab/settings/logs/me/...）
│       │   └── util/                语言、主题、日志、更新、签名偏好等工具
│       └── res/                     多语言字符串、主题、launcher 图标
├── baselineprofile/                 Baseline Profile 生成与启动基准（Macrobenchmark）
├── hidden-api/                      隐藏 API 声明（compileOnly）
├── lib-icons/src/main/res/drawable/ 通用 ic_* 矢量图标（launcher 除外）
├── lib-mtprovider/                  MTDataFilesProvider（第三方源码）
├── lib-terminal/                    Compose 终端 + JNI PTY 桥接
├── gradle/libs.versions.toml        依赖版本目录（改依赖版本只改这里）
├── cache/                           会话临时文件目录（已被 git 忽略，禁止提交）
└── .github/workflows/               CI：android.yml、pr-build.yml、pre-release-build.yml、release-build.yml
```

## 构建与验证

- 编译验证：`.\gradlew.bat :app:compileDebugKotlin`（只编译 Kotlin / Java 源文件，无须 assembleDebug / assembleRelease）
- 打包：`.\gradlew.bat :app:assembleDebug` / `assembleRelease`；加 `-PaltApp` 可切换 applicationId 为 `dev.huidoudour.installer`（默认 `io.github.huidoudour.Installer`）
- 版本号自动生成，无需手改：`versionName = 基础版本名.提交数[.ci].短哈希`，`versionCode = baseVersionCode + commitCount`
- 签名：根项目属性 `storeFile` / `storePassword` / `keyAlias` / `keyPassword` 齐全时使用 `sign_key`，否则回退 debug 签名
- 环境约束：minSdk 28 / targetSdk 37 / compileSdk 37（minorApiLevel 2）/ buildTools 37.0.0 / JDK 21 / ABI `arm64-v8a`、`x86_64`、`x86`、`armeabi-v7a`；lib-terminal 需 NDK 30.0.14904198 与 CMake 3.22.1
- 构建产物统一重定向到根目录 `build/<模块>/`，APK 位于 `build/app/outputs/apk/release/`
- Configuration Cache 已开启（`org.gradle.configuration-cache=true`），自定义 Gradle 任务需保持 CC 安全
- 存在连接的设备时，是否 `installDebug` 由用户决定，不要自动安装
- CI 通过 GitHub Secrets 还原 release keystore，缺失时告警并回退 debug 签名

## 项目约定

- **禁止自动提交与推送**：任何情况下都不得自动创建提交或推送，必须由用户发出明确指令
- 代码注释使用中文，与现有文件风格保持一致
- 所有临时文件、脚本、日志写入 `cache/`（已被 git 忽略），不要放在仓库其他位置
- 依赖版本只在 `gradle/libs.versions.toml` 中维护，不要在模块脚本里硬编码版本号
- 新增通用 `ic_*` 图标放入 `lib-icons/src/main/res/drawable/`，代码以 `import dev.huidoudour.icons.R as IconRes` 引用；只有 launcher 相关图标保留在 app
- 自定义矢量图标沿用空心轮廓（无填充、单线描边）设计规范
- 构建验证只编译 Kotlin / Java 源文件；如需安装到设备先询问用户
