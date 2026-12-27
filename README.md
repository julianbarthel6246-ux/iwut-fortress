# iwut-fortress (安卓纯净顶配重写版)

面向武汉理工大学（WUT）校园服务的**纯安卓原生 + Rust 核心引擎**重写项目，基于 `TokenTeam/iwut` 的校方接口协议重构，彻底移除 React Native / Expo / WebView / 遥测 / 热更新与第三方服务器依赖。

## 安全与性能架构特性

| 维度 | 实现方案 |
| :--- | :--- |
| **零第三方通信** | 不含 Sentry、Expo Observe、Expo Updates、广告 SDK 及任何 `tokenteam.net` / CDN 依赖；全应用仅直连 `*.whut.edu.cn` 及校园网认证网关 |
| **Rust 核心引擎 + RAII 内存清零** | `rust-core/` 通过 UniFFI 编译为 `arm64-v8a` 原生动态库；凭据、加密载荷与 Bearer Token 全部使用 `Zeroizing<String>` / `ZeroizeOnDrop`，无论正常返回或提前报错均自动覆写内存 |
| **彻底去 WebView 化** | 智慧理工大 CAS 登录（RSA 加密）、本科课表、考试安排、成绩查询、实验课表（含时间与 16 节次映射）全部走 Rust 纯协议直连 |
| **自定义 TLS 与防跳转逃逸** | `rust-core/src/tls.rs` 显式安装 `ring` CryptoProvider，校验 `*.whut.edu.cn` 域名白名单 + 可选 SPKI 公钥锁定，并在 HTTP 重定向层拦截任何非 HTTPS 或域外跳转 |
| **StrongBox 硬件级密钥** | `StrongBoxVault.kt` 优先使用 StrongBox（不支持时降级 TEE）生成 AES-256-GCM 密钥，兼容 Android 10–15 生物识别参数，严格区分未初始化与解密失败以防覆写数据库密钥 |
| **全库加密与彻底禁备份** | Room + SQLCipher 在 IO 线程异步初始化（不阻塞主线程）；通过 `data_extraction_rules.xml` 与 `allowBackup="false"` 彻底禁用云备份与设备迁移 |
| **独立沙盒进程解析** | 扫描外部课表分享码由 `android:isolatedProcess="true"` 无权限进程解析，过滤控制字符与嵌套炸弹载荷 |
| **原生系统集成** | Jetpack Compose 动态网格课表（13–16 节）、Glance 桌面小组件、`TileService` 下拉一键连校园网并通知系统恢复网络连通态 |

## 构建步骤

### 前置依赖
- Rust 工具链（`rustup target add aarch64-linux-android`）
- `cargo-ndk`（`cargo install cargo-ndk`）
- Android SDK & NDK（配置 `ANDROID_NDK_HOME`）
- JDK 17+

### 1. 编译 Rust 核心库并生成 Kotlin 绑定
```bash
chmod +x scripts/build-rust-android.sh
./scripts/build-rust-android.sh
```

### 2. （可选）获取校方域名 SPKI 公钥哈希用于证书锁定
```bash
openssl s_client -servername zhlgd.whut.edu.cn -connect zhlgd.whut.edu.cn:443 </dev/null 2>/dev/null \
  | openssl x509 -pubkey -noout \
  | openssl pkey -pubin -outform der \
  | openssl dgst -sha256 -binary \
  | openssl enc -base64
```
将输出的 Base64 哈希填入 `rust-core/src/tls.rs` 中的 `PINNED_SPKI_SHA256`（留空则默认使用 WebPKI 根证书 + 严格 `*.whut.edu.cn` 域名白名单校验）。

### 3. 构建 Release APK
```bash
cd android-app
./gradlew assembleRelease
```
