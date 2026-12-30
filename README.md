# 吾理课表 (iWUT Fortress)

面向武汉理工大学（WUT）校园服务的**纯原生 Android + Rust 核心引擎**客户端，彻底移除 React Native / Expo / WebView / 遥测 / 热更新与任何第三方中间服务器依赖，专注隐私最小化、本地全加密与纯协议直连。

## 架构概览

| 层级 | 组件与职责 |
| :--- | :--- |
| **Rust 核心引擎 (`rust-core/`)** | 通过 UniFFI (`0.28`) 编译为 `arm64-v8a` 原生动态库 `libiwut_core.so`（`opt-level = "z"`, `lto = true`, `panic = "abort"`, `strip = true`）。封装智慧理工大 CAS 登录（RSA + 短信挑战）、本科/研究生教务（课表/考试/成绩）、实验课表、课程变更差分与分享载荷解析。 |
| **TLS 与域名约束 (`rust-core/src/tls.rs`)** | 显式安装 `ring` CryptoProvider，强制 `https_only(true)`、`no_proxy()`、`*.whut.edu.cn` 域名白名单及重定向拦截，默认启用 `WHUT_CA_SPKI_PINS` 双公钥锁定与 OV 组织名校验（`武汉理工大学`）。 |
| **Android 硬件安全层 (`security/`)** | `StrongBoxVault` 使用双层 AES-256-GCM 密钥（Tier 1 优先 StrongBox，不可用时降级 TEE；Tier 2 生物识别绑定密钥 + GCM AAD）；`SessionLockManager` 维护 60 秒 Session KEK 锁屏超时；`PanicWipeManager` 一键清空密钥库、数据库、系统日历事件、闹钟、免打扰规则、小组件与 `ViewModelStore`。 |
| **本地加密存储 (`data/`)** | Room `2.6.1` + `net.zetetic:sqlcipher-android:4.6.1`（`cipher_memory_security = ON`、`secure_delete = ON`、WAL 模式、`clearPassphrase = true`），异步于 IO 线程初始化。 |
| **沙盒与离线扫描 (`sandbox/`, `qr/`)** | `IsolatedShareParserService` 运行于 `android:isolatedProcess="true"` 无权限隔离进程解析外部分享码；二维码扫描使用本地 CameraX `1.4.1` + ZXing Core `3.5.3` 完全离线解码。 |
| **原生系统集成** | Jetpack Compose Material 3 动态网格课表（13–16 节）、双尺寸 Glance 桌面小组件、`WlanTileService` / `WlanShortcutActivity` 一键校园网认证、精确课程/考试提醒、自动课程免打扰（`ConditionProviderService`）及系统日历双向同步。 |

## 已验证的安全与隐私保证

- **零第三方后端与零遥测**：不包含 Sentry、Expo Modules/Updates/Observe、Google ML Kit、Firebase、Google Play Services 或任何 `tokenteam.net` / `jsdmirror` CDN 依赖。
- **零 WebView**：全部教务/课表/成绩/考试/实验接口均为 Rust 原生 HTTPS 协议请求，应用代码不含 `android.webkit.WebView`。
- **RAII 内存清零**：凭据、密文载荷及会话状态使用 `Zeroizing<String>` / `ZeroizeOnDrop`，无论正常返回或异常路径均自动覆写。
- **禁备份与防导出**：`android:allowBackup="false"`、`android:fullBackupContent="false"`、`data_extraction_rules.xml` 全域排除云备份与设备迁移；默认开启 `FLAG_SECURE`（可在安全中心控制）与小组件隐私脱敏选项。
- **最小化网络明文例外**：`android:usesCleartextTraffic="false"`，且 `network_security_config.xml` 仅对校园网认证检测地址 `172.30.21.100`、`223.5.5.5` 与 `connect.rom.miui.com` 放开 HTTP 明文（不含子域名，仅用于校园网认证门户探测），其余流量一律强制 HTTPS。
- **纯 `arm64-v8a` 与 R8 Full Mode**：Release 构建启用 `isMinifyEnabled = true`、`isShrinkResources = true` 与 `android.enableR8.fullMode=true`，剥离 `Log.v` / `Log.d`，`dependenciesInfo { includeInApk = false }`，且 `.so` 动态库按 `useLegacyPackaging = false` / `extractNativeLibs="false"` 未压缩对齐打包。
- **独立无权限分享解析**：外部 `iwut://` 分享载荷进入 `IsolatedShareParserService`（`isolatedProcess="true"`、`exported="false"`）执行严格结构与字符净化。

## 致谢与上游参考

衷心感谢 **TokenTeam** 开源 [掌上吾理 (`TokenTeam/iwut`)](https://github.com/TokenTeam/iwut)（`AGPL-3.0-or-later`）。本项目的武汉理工大学教务/实验/统一认证接口协议分析与部分交互设计灵感均来源于该开源项目。

## 许可证与非隶属声明

- **许可证**：本项目依据 **GNU Affero General Public License v3.0 or later (`AGPL-3.0-or-later`)** 开源，完整条款见 [LICENSE](LICENSE)。
- **非隶属声明**：iWUT Fortress 为独立社区重写项目，与 **TokenTeam** 及 **武汉理工大学（Wuhan University of Technology）** 无任何官方隶属、授权或背书关系。应用图标与界面均为原创设计，不包含任何第三方商标或品牌标识。

## SPKI 证书锁定与轮换说明

`rust-core/src/tls.rs` 当前内置双公钥 SPKI SHA-256 锁定（`WHUT_CA_SPKI_PINS`）及 OV 证书组织名校验（`WHUT_EXPECTED_ORG = "武汉理工大学"`）：

- DigiCert Basic OV G2 TLS CN RSA4096 SHA256 2022 CA1（中间证书，有效期至 `2032-12-14`）：`2tJ8M/9cRsT1fURyr1gOdW2fbIxW49qcEvw7Zfco3hM=`
- DigiCert Global Root G2（根证书，有效期至 `2038-01-15`，与 `webpki-roots` 交叉校验）：`i7WTqTvh0OioIruIfFR4kMPnBqrS2rdiVPl/s2uC/CY=`

若校方未来更换 CA 证书链，可通过以下命令导出完整证书链，并分别对中间/根 CA 证书计算 SPKI SHA-256（Base64），然后更新 `rust-core/src/tls.rs` 中的 `WHUT_CA_SPKI_PINS`（`openssl x509` 仅读取输入中的第一张证书，请先拆出对应 CA PEM 文件）：

```bash
# 导出服务端发送的完整证书链
openssl s_client -servername zhlgd.whut.edu.cn -connect zhlgd.whut.edu.cn:443 -showcerts </dev/null 2>/dev/null

# 对拆出的中间/根 CA 证书文件（如 ca.pem）计算 SPKI SHA-256
openssl x509 -in ca.pem -pubkey -noout \
  | openssl pkey -pubin -outform der \
  | openssl dgst -sha256 -binary \
  | openssl enc -base64
```

应用内「安全中心」亦提供 `严格 TLS 证书锁定` 开关；关闭时仍保留 WebPKI 根证书校验、`https_only`、域名白名单 `*.whut.edu.cn` 及重定向拦截。

## 构建与验证

### 前置依赖
- Rust 工具链（含 `rustup target add aarch64-linux-android` 与 `cargo-ndk`）
- Android SDK（`compileSdk 36` / `targetSdk 35` / `build-tools 35.0.0`）与 NDK `27.2.12479018`
- JDK 17+

### Windows PowerShell

```powershell
# 1. 设置工具链环境变量（按本机实际路径调整）
$env:JAVA_HOME = 'C:\DevTools\jdk-17'
$env:ANDROID_HOME = 'C:\DevTools\android-sdk'
$env:ANDROID_NDK_HOME = 'C:\DevTools\android-sdk\ndk\27.2.12479018'
$env:RUSTUP_HOME = 'C:\DevTools\rustup'
$env:CARGO_HOME = 'C:\DevTools\cargo'
$env:PATH = "C:\DevTools\jdk-17\bin;C:\DevTools\android-sdk\platform-tools;C:\DevTools\android-sdk\build-tools\35.0.0;C:\DevTools\cargo\bin;$env:PATH"

# 2. Rust 测试与静态检查
cargo test --manifest-path rust-core/Cargo.toml
cargo clippy --manifest-path rust-core/Cargo.toml --all-targets -- -D warnings

# 3. 编译 arm64-v8a 原生库并生成 UniFFI Kotlin 绑定
powershell -ExecutionPolicy Bypass -File scripts/build-rust-android.ps1

# 4. Android JVM 单元测试与 Release APK 构建
Push-Location android-app
.\gradlew.bat :app:testDebugUnitTest :app:assembleRelease
Pop-Location
```

产物路径：`android-app/app/build/outputs/apk/release/app-release-unsigned.apk`（需使用自备密钥签名后安装）。

### Linux / macOS / Git Bash

```bash
export ANDROID_NDK_HOME=/path/to/android-sdk/ndk/27.2.12479018

# 1. Rust 测试与静态检查
cargo test --manifest-path rust-core/Cargo.toml
cargo clippy --manifest-path rust-core/Cargo.toml --all-targets -- -D warnings

# 2. 编译 arm64-v8a 原生库并生成 UniFFI Kotlin 绑定
chmod +x scripts/build-rust-android.sh
./scripts/build-rust-android.sh

# 3. Android JVM 单元测试与 Release APK 构建
cd android-app
./gradlew :app:testDebugUnitTest :app:assembleRelease
```

> 提示：`android-app/app/src/main/jniLibs/` 与 `android-app/.kotlin/` 均为本地构建产物，已在 `.gitignore` 中忽略。
