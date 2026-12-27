# `iWUT Fortress` 完整技术设计文档（定稿）

> **项目定位**：基于开源项目 `TokenTeam/iwut`（v0.3.38）校方协议与完整功能集重构的 **纯 Android 原生 + Rust 核心引擎** 客户端。严格遵循 **零第三方通信、零 WebView、最高安全与隐私、极致性能、优雅克制无防御性冗余代码** 五项工程准则。  
> **目标代码目录**：`C:\Users\6e\.gemini\antigravity\scratch\iwut-fortress`（AGPL-3.0-or-later，应用显示名 `iWUT Fortress`，与官方「掌上吾理」/ TokenTeam 品牌标识明确区分）。  
> **参考输入与源码基线**：
> - 现有骨架压缩包：`C:\Users\6e\.gemini\antigravity\brain\36609793-c275-420d-9e27-ccc0e9fa3d11\.user_uploaded\media_1798381508657_b07b6a86.zip`（`iwut-fortress-android.zip`，26 个文件，作为重构起点解压至目标目录）；
> - 上游 `TokenTeam/iwut` v0.3.38 完整克隆：`C:\Users\6e\.gemini\antigravity\brain\36609793-c275-420d-9e27-ccc0e9fa3d11\scratch\upstream-iwut`（406 个文件）；
> - 实测校方公开前端脚本与证书链：`scratch/login_whut.js`、`scratch/cas_login.html`、`scratch/yjs_Global.js`、`scratch/yjs_jQueryHelper.js`、`scratch/yjs_main.js`、`scratch/cert_0.pem`、`scratch/cert_1.pem`。

---

## 1. 背景、意图与核心目标

### 1.1 为什么重写
原版 `TokenTeam/iwut` 基于 React Native / Expo + WebView JS 注入构建，包含 Sentry 遥测、Expo Observe / Insights / Updates 热更新、第三方 CDN 配置拉取（`jsdmirror`）及第三方自建代理（`*.tokenteam.net`），并在 WebView 与 JS 堆中滞留凭据与会话 Cookie。

`iWUT Fortress` 在完整覆盖上游全部校方直连与原生系统能力的前提下，达成最高安全、隐私与性能标准：
1. **绝对纯净与零第三方通信**：APK 内零第三方服务器通信、零遥测/崩溃上报、零热更新、零 Google Play Services / MLKit / Firebase、零 WebView 内核暴露面。所有网络流量严格限定为 `*.whut.edu.cn`（HTTPS）与校园网内网网关 `172.30.21.100`（加 `223.5.5.5` Captive Portal 204 探测）。
2. **最高等级内存与存储安全**：凭据、RSA 载荷、Token、Cookie 全程在 Rust 内存空间通过 `Zeroizing<T>` / `ZeroizeOnDrop` 确定性擦除，不进入不可变 JVM `String` 堆；CAS 会话 Cookie **绝不落盘**；本地全库 SQLCipher 4.6 加密 + StrongBox/TEE 双层硬件密钥隔离 + `BiometricPrompt.CryptoObject` 逐次强认证；不可信外部 `iwut://share` 载荷在 `android:isolatedProcess="true"` 零权限进程内由内存安全的 Rust 解析器双重隔离处理。
3. **极致性能**：单一 `arm64-v8a` 精简原生库 + `extractNativeLibs="false"` 直接 mmap；Rust 单会话 HTTP/2 连接池与 CAS SSO 复用；SQLCipher 原始 256-bit Raw Key 跳过冷启动 256,000 轮 PBKDF2 延迟；Jetpack Compose 响应式局部重组 + R8 Full Mode 优化。
4. **优雅整洁，拒绝防御性编程**：彻底消除现有骨架中的真实缺陷（`cas.rs:117` 语法错误、`EncryptedDatabase.kt` 懒加载零密钥 Bug、`StrongBoxVault.kt` 异步 `apply()` 与生物识别键冲突、死代码占位页），依靠类型系统与单一事实来源（SSOT）保障正确性，不堆砌无意义兜底和静默吞错代码。

### 1.2 非目标与反目标（Non-goals / Anti-goals）
- **非目标**：不适配 iOS、不接入 `tokenteam.net` 托管的第三方服务（自习室代理、图书馆代理、校园卡代理、远程公告/热更新 CDN）、不实现上游本身也未开放的研究生（`yjsgl`）成绩查询。
- **反目标（即使能运行也算失败）**：
  - 将账号密码、Token 或原始数据库密钥转为不可变 JVM `String`；
  - 将 CAS 会话 Cookie 持久化到磁盘；
  - 在 App 内引入 `WebView` 处理业务或登录；
  - 维护两套重复的 `iwut://share` 解析逻辑导致口径漂移或攻击面翻倍；
  - 堆砌层层防御性兜底逻辑或静默吞掉关键安全/协议错误。

---

## 2. 架构路线对比与已确认决策

### 2.1 候选路线与最终选型
| 路线 | 核心架构 | 权衡与结论 |
| :--- | :--- | :--- |
| **方案一（已选定）** | **Rust 统一协议与领域计算核心 (`iwut_core`) + Android 原生安全与系统壳** | 边界最自然：Rust 负责全部 `*.whut.edu.cn` 网络协议、密码学、凭据内存清零、纯领域计算与 `iwut://share` 单一编解码；Kotlin 负责 StrongBox/TEE 双层密钥库、Room+SQLCipher 全库加密、校园网物理 Wi-Fi 绑定及全部 Android 系统集成（Glance、`TileService`、`AutomaticZenRule`、`CalendarContract`、`isolatedProcess`、CameraX）。无脆弱 JNI 胶水，安全与性能均达消费级安卓上限。 |
| 方案二（未选用） | Ultra-Rust 全托管（Rust 吞并 SQLCipher 与校园网） | 校园网绕过 VPN 绑定物理 Wi-Fi 依赖 Android `Network.socketFactory`/`getAllByName`，穿透到 Rust 需非标准 JNI/fd 胶水且无安全增益；Windows 交叉编译 `bundled-sqlcipher` 会拖入 OpenSSL/Perl 构建复杂度。 |
| 方案三（已排除） | 全 Kotlin 原生重写 | JVM 堆无法确定性零化凭据，且失去独立的 `rustls` 安全栈。 |

### 2.2 用户明确拍板的产品与安全边界
1. **CAS 会话零落盘与后台边界**：CAS Cookie **绝不落盘**；每 6 小时运行的 `WorkManager` 仅执行本地课表/考试闹钟续排与小组件刷新，不做后台静默网络同步；课表同步与异动 diff 提醒仅在前台解锁后触发。
2. **生物识别解锁粒度与指纹变更恢复**：开启 Tier-2 生物识别硬件锁后，`bio_key`（`CryptoObject` 逐次强认证）用于加解密一个**纯内存会话密钥（Session KEK）**——用户打开 App 生物识别解锁一次后可连续操作与同步，App 切入后台 **60 秒** 自动擦除内存 Session KEK 并重锁；若系统新录指纹触发 `KeyPermanentlyInvalidatedException`，**保留本地加密课表/成绩/考试数据**，仅清除失效的 Tier-2 锁槽位并引导用户重新验证账号密码重建硬件锁。
3. **二维码扫码方案**：内嵌 **CameraX + ZXing 纯离线实时扫码**（零 Google MLKit / Play Services），同时支持相册选图离线解码、`iwut://share` 深链接与剪贴板一键导入。
4. **本地编译与交付**：允许在本机 `D:\DevTools` 配置最小必要编译链（JDK 17、Android SDK Platform 36 / Build-Tools / NDK、Rust `aarch64-linux-android` target、`cargo-ndk`），完成 `libiwut_core.so`、UniFFI Kotlin 绑定、全量 Rust/Kotlin 单测及 Release APK 端到端编译验证。

### 2.3 工程裁决清单（供审阅核对）
以下细节由架构审查阶段按工程最佳实践先行裁决，如你有不同偏好可在审阅时直接修改：
- **裁决 1（单一 `iwut://share` 解析器 + 双重隔离）**：Rust `share.rs` 作为唯一权威的 `iwut://share` v1 编解码器；`IsolatedShareParserService`（`android:isolatedProcess="true"`）直接加载已 mmap 的 `libiwut_core.so` 调用 Rust `parse_share_envelope`，消除双解析器漂移，同时实现「内存安全语言 + 零权限进程」双重隔离。
- **裁决 2（API 29 生物识别与 `syjx` 密钥分层）**：Android 10（API 29）上 `bio_key` 使用 `setUserAuthenticationValidityDurationSeconds(-1)`（逐次 `CryptoObject` 绑定，与 API 30+ `timeout = 0` 完全等价），严格要求 `AUTH_BIOMETRIC_STRONG`（不降级至弱生物识别或 PIN，不支持强生物识别的设备提示不可用）；实验系统（`syjx`）账号密码归属 **Tier-2 (`bio_key`)**，与 CAS 凭据同级保护。
- **裁决 3（本研成绩范围与 WHUT 绩点规则）**：对齐上游 `TokenTeam/iwut`，成绩模块仅对本科账号开放，研究生账号自动隐藏入口。WHUT 本科绩点计算优先采用教务返回的数字 `JD`；缺失时按校方 5 分制标准公式计算（百分制 $s \ge 60 \Rightarrow (s-50)/10$，$s < 60 \Rightarrow 0$；五级制 `优秀=4.5 / 良好=3.5 / 中等=2.5 / 及格=1.5 / 不及格=0.0`；二级制 `合格/通过/免修` 计入已修学分但不计入绩点分母）；列表保留全部有效修读记录（含重修历史），顶部汇总卡片按 `courseCode`（无代码则按 `courseName`）去重取最高有效绩点展示总绩点与加权均分。
- **裁决 4（Android 16 实时倒计时通知与 SDK 版本）**：为无冲突编译 `NotificationCompat.Builder.setRequestPromotedOngoing(true)` 与 `setShortCriticalText(...)`，Android 模块采用 **`compileSdk = 36`、`targetSdk = 35`、`minSdk = 29`**（AGP `8.9.1`、`androidx.core:core-ktx:1.16.0`），并声明 `android.permission.POST_PROMOTED_NOTIFICATIONS`。

---

## 3. 全局架构与模块划分

```mermaid
flowchart TB
    subgraph Android["Android Native App (Kotlin / Compose / Material 3)"]
        UI["UI Layer (4 Tabs + Modal Sheets)<br/>Schedule / Campus / Tools / Security"]
        VM["ViewModels & Unidirectional StateFlow"]
        Repo["CampusRepository (SSOT + Atomic @Transaction)"]
        Vault["StrongBoxVault (2-Tier Keystore + 60s Session KEK)"]
        DB["EncryptedDatabase (Room + SQLCipher 4.6 Raw Key)"]
        Sys["Android System Integrations<br/>WlanAuthenticator / WlanTileService / WlanShortcut<br/>Glance Widgets (2x2 & 4x2) / CourseDnd / Reminders / CalendarSync / CameraX+ZXing"]
        Iso["IsolatedShareParserService<br/>(android:isolatedProcess=true)"]
    end

    subgraph Rust["Rust Core (libiwut_core.so via UniFFI async + Vec&lt;u8&gt; FFI)"]
        TLS["tls.rs: rustls(ring) + *.whut.edu.cn Allowlist<br/>DigiCert CA SPKI Pin + OV O=武汉理工大学 + no_proxy"]
        CAS["cas.rs: zhlgd RSA + Synthetic visitorId<br/>#PM1 Secondary SMS 2FA + loginByMorE"]
        Proto["Protocols: talent.rs / jwxt.rs / yjsgl.rs / syjx.rs"]
        Domain["Pure Domain Engines:<br/>CourseDedupe / GpaCalc / CourseChangeDiff / ShareCodec"]
    end

    UI --> VM --> Repo
    Repo --> DB
    Repo --> Vault
    Repo -->|"ByteArray -> immediately fill(0)"| Rust
    Repo --> Sys
    UI -->|"Messenger IPC (untrusted text)"| Iso
    Iso -->|"libiwut_core.so parse_share_envelope"| Domain
    CAS --> TLS
    Proto --> CAS
    Proto --> TLS
    Proto --> Domain
```

### 3.1 严格网络边界
- **Rust 核心**：强制 `.https_only(true)`、`.no_proxy()`、自定义 `ServerCertVerifier` 与重定向策略。仅允许 `whut.edu.cn` 及 `*.whut.edu.cn`。
- **校园网模块 (`WlanAuthenticator`)**：仅在 `network_security_config.xml` 中放行明文 HTTP 访问 `172.30.21.100` 和 `223.5.5.5`，且全部请求绑定至非 VPN 的物理 `TRANSPORT_WIFI` `Network`。
- **校方其余门户**：IC 空间（`https://zhlgd.whut.edu.cn/tpass/login?service=https%3A%2F%2Fzw.whut.edu.cn%2Frem%2Fstatic%2Fsso%2FwebOAuthRed`）、宿舍电费（`...service=http://nyyzf.whut.edu.cn/MobileWebOnlineHall/#/`）、校园网费（`...service=http://cwsf.whut.edu.cn/netdetails515N023`）、校园新闻（`http://i.whut.edu.cn`）经主机白名单校验后仅通过系统 Custom Tabs / 外部浏览器打开，App 内零 WebView。

---

## 4. Rust 核心引擎 (`rust-core` / `iwut_core`) 详细设计

### 4.1 零 JVM String 残留的 UniFFI 异步接口与会话复用
- 使用 `uniffi = "0.28"` 原生 `#[uniffi::export(async_runtime = "tokio")]`，导出真正的 Kotlin `suspend fun`（支持协程取消，不再阻塞 `rt.block_on`）。
- **凭据 FFI 边界**：所有凭据入参均为 `Vec<u8>`（Kotlin `ByteArray`），严禁 `String` 跨 FFI：
  - Kotlin 从 `StrongBoxVault` 解密或用户输入 `CharArray -> UTF-8 ByteArray` 获取字节数组，调用 UniFFI 后在 `finally` 中立即 `Arrays.fill(bytes, 0)`；
  - Rust 第一时间封装进 `SecretCredentials`（`Zeroizing<Vec<u8>>` / `ZeroizeOnDrop`），Drop 时确定性覆写内存。
- **单会话复用 (`IwutSession`)**：
  - `#[derive(uniffi::Object)] pub struct IwutSession` 内部持有一个连接池化的 `reqwest::Client`（HTTP/2 + TLS Session Ticket + 内存 Cookie Store），受内部 `tokio::sync::Mutex` 管理当前 `PendingSmsChallenge` 与客户端替换；
  - 同一次前台同步中（如绑定学籍 → 同步课表 → 同步成绩 → 同步考试）自动复用 CAS TGT Cookie，无需多次 RSA 握手；
  - `clear_session()` 丢弃旧 `reqwest::Client` 并重建全新空白客户端（立即释放全部内存 Cookie，**永不持久化至磁盘**）。

### 4.2 TLS 与证书锁定 (`tls.rs`)
实测 5 个校方域名（`zhlgd`、`jwxt`、`yjsgl`、`syjx`、`talent`）全部由 `DigiCert Basic OV G2 TLS CN RSA4096 SHA256 2022 CA1`（有效至 `2032-12-14`）→ `DigiCert Global Root G2`（有效至 `2038-01-15`）签发，全部叶证书均含 OV `O=武汉理工大学`，且 `yjsgl`/`syjx` 叶证书轮换频繁（不可锁叶证书）：
1. 显式安装 `rustls::crypto::ring::default_provider()`，仅使用 `webpki_roots`（无视 Android 系统/用户代理 CA）。
2. **`WutPinnedVerifier` 校验链路**：
   - `ServerName::DnsName` 必须匹配 `whut.edu.cn` 或 `*.whut.edu.cn`；
   - `WebPkiServerVerifier` 完成标准证书链与签名校验；
   - 当 `strict_pinning = true`（默认开启）时：
     - 校验叶证书或任意中间证书 SPKI SHA-256 命中预置的 DigiCert 中间/根 CA Pin 列表（实现阶段从实测 `cert_1.pem` 与 `DigiCert Global Root G2` DER 精确计算并固化为常量，附单测校验）；
     - 校验叶证书 Subject `O`（Organization）等于 `武汉理工大学`；
     - Pin 或 OV 不匹配时记录具体主机至单次验证状态槽，在请求层精确映射为 `IwutError::CertificatePinMismatch { host }` 透传给 UI。
3. 重定向策略：最多 10 跳，每跳强制 `https` + `*.whut.edu.cn`；客户端显式 `.https_only(true).no_proxy()`。

### 4.3 线协议精确规范（已基于源码与线上实测核准）

#### A. 智慧理工大 CAS (`cas.rs` — `https://zhlgd.whut.edu.cn/tpass/`)
1. **密码登录**：
   - `GET /tpass/login?service=<percent_encoded_service>`；若重定向离开 `/tpass/login` 且落在 `*.whut.edu.cn`，视为现有 TGT 会话有效直接返回。
   - 健壮 HTML 属性提取器（支持任意空白/换行/单双引号）提取 `<form id="loginForm">` 中 `lt`、`execution`（默认 `e1s1`）、`_eventId`（默认 `submit`）。
   - `POST /tpass/rsa?skipWechat=true` 获取 JSON `{"publicKey": "<SPKI DER Base64>"}`。
   - RSAES-PKCS1-v1_5 加密并 Base64 编码：`ul = Base64(RSA(username))`、`pl = Base64(RSA(password))`，`rsa = ""`（与线上 `login_whut.js` 严格一致）。
   - 附带本地 CSPRNG 一次性生成并存储的伪随机 `visitorId`（32 位十六进制，不含任何真实硬件指纹）与精简固定 `ua` JSON，提交至 `/tpass/login?service=...`：
     - 跳至目标服务域 → 成功；
     - 留在 `/tpass/login` 且响应含 `密码错误` 或 `Incorrect Password` → `IwutError::InvalidCredentials`；
     - 留在 `/tpass/login` 且响应含 `id="PM1"` / `id='PM1'` → 提取新 `lt`、`execution`、`PM1` 的 `name` 属性、页面内全部 `<input type="hidden">` 字段及 `尾号为?(\d{3,4})`，存入会话 `PendingSmsChallenge`，返回 `IwutError::SmsVerificationRequired { phone_tail }`。
2. **二次短信验证 (`submit_cas_sms_code`)**：
   - 取出 `PendingSmsChallenge`，将 6 位验证码填入动态解析出的 `PM1` 字段名，连同隐藏表单字段提交回当前登录 URL，验证跳转并清空挑战状态。
3. **手机验证码直登（备用通道 `loginByMorE`）**：
   - `GET /tpass/code` 获取图形验证码原始字节；
   - `POST /tpass/loginByMorE` 表单 `method=sendMobileCode&sendConfirm=<captcha>&mobile=<phone>&random=<r>` 发送短信；
   - `POST /tpass/loginByMorE` 表单 `method=login&mobile=<phone>&mobileCode=<code>&random=<r>&service=<service>[&account=<id>]` 完成登录；若返回 `result=="true"` 且含 `numberlist`，返回 `CasMobileAccounts` 供用户选择账号后二次提交 `account` 完成跳转。

#### B. 身份与学籍 (`talent.rs` — `https://talent.whut.edu.cn/`)
- CAS `service = https://talent.whut.edu.cn/`（根路径允许返回 404，只要 Cookie 会话建立即继续请求 API）；
- `GET /information-center/xd/user/getLoginUserNew/2` → 校验 `code == 0`，取 `data.sn`（学号）与 `data.name`；
- 并发请求：
  - `GET /information-center/xd/user/findStudentInfoWechat/{sn}`
  - `GET /information-center/xd/commons/getColleges`
  - `GET /information-center/xd/commons/getDictionByName/%E5%AD%A6%E7%94%9F%E7%B1%BB%E5%9E%8B`
- 从 `data.expandField["基本信息"]` 提取 `card_no`，从 `data.expandField["学籍信息"]` 提取 `education_code`（查字典得 `edu_level`）与 `college_code`（查学院字典得 `college`）；若扩展字段异常但已拿到 `sn/name`，返回部分资料供用户确认本研类别。

#### C. 本科教务 (`jwxt.rs` — `https://jwxt.whut.edu.cn/`)
- **课表**：CAS `service = https://jwxt.whut.edu.cn/jwapp/sys/homeapp/index.do?forceCas=1` → `POST /jwapp/sys/homeapp/api/home/changeAppRole.do?appRole=ef212c48c8f84be79acbd9d81b090f51` → `GET /jwapp/sys/homeapp/api/home/currentUser.do`（Header `Fetch-Api: true`，校验 `datas.userId` 并取 `datas.welcomeInfo.xnxqdm`）→ `POST /jwapp/sys/kcbcxby/modules/xskcb/cxxskcb.do`（表单 `XH`, `XNXQDM`）→ `POST /jwapp/sys/kcbcxby/modules/xskcb/cxxljc.do`（表单 `XN`, `XQ`，取 `XQKSRQ` 首个空格前日期）。
- **成绩**：CAS `service = https://jwxt.whut.edu.cn/jwapp/sys/cjcx/*default/index.do?forceCas=1` → `POST /jwapp/sys/cjcx/modules/cjcx/xscjcx.do` 分页查询（`pageSize=100`，`querySetting` 与上游一致 `SFYX=1` & `SHOWMAXCJ=0`，校验汇总行数 `>= totalSize` 防止截断）。
- **考试**：CAS `service = https://jwxt.whut.edu.cn/jwapp/sys/wdkwapp/*default/index.do?forceCas=1` → `POST /jwapp/sys/wdkwapp/api/wdks/queryMyExamArrangeMent.do`（表单 `XNXQDM`），解析 `arranged` 与 `notArranged`，同时支持 `YYYY年M月D日 HH:mm-HH:mm` 与 `YYYY-M-D[周X] HH:mm-HH:mm`。

#### D. 研究生教务 (`yjsgl.rs` — `https://yjsgl.whut.edu.cn/`)
严格复现线上 `Global.js`、`jQueryHelper.js`、`custom.js` 的签名代理机制：
- CAS `service = https://yjsgl.whut.edu.cn/cas/CasLogin.ashx?redirectUrl=`，获取 `z-oauth-csrftoken` Cookie。
- **签名规则（`Ajax.ashx`）**：
  1. `cft = lowercase_hex_md5(percent_decode(cookie["z-oauth-csrftoken"]))`；
  2. 构造基础 URL：`/Ajax.ashx?Y-UriTemplate=<js_escape(uri_template)>&Y-Method=<GET|POST>&Y-menuid=&Y-cft=<cft>`；
  3. 计算 `Y-sign`（在 `DataEncode` 之前）：合并基础 URL 的 query 键值对（含 `Y-UriTemplate`、`Y-Method`、`Y-menuid`、`Y-cft`）与原始业务参数 `params` 的全部 **value**（`null`/`"null"` 视为空串），逐个执行 `percent_decode(v.replace("%", "%25")).to_ascii_lowercase()` 并移除所有非 `[0-9a-zA-Z]` 字符（若结果为 `"null"` 则置空），按 ASCII 字典序升序排序后拼接为一个字符串，计算 **小写 32 位 hex MD5**，追加 `&Y-sign=<sign>`；
  4. `DataEncode`（因 `IsParamsEncode == 1`）：对原始 `params` 中非空且不以 `encode_` 开头的每个参数值，转换为 `"encode_" + Base64(encodeURI(v).replace('+', "%2B"))`，作为最终 GET query 或 POST form 发送。
- **业务接口**：
  - `GET UserService/GetUniversityInfo` (`{}`) → `data.CurrentYear`、`data.CurrentTerm`、`data.CurrentTermFrom`（解析 `/Date(ms)/` 为 `YYYY-MM-DD` 东八区日期）；
  - `POST UserService/getLoggedInUser` (`{}`) → 校验 `data.UserID`；
  - **课表**：`GET TimeTableNewService/GetTimeTableByStudent/{Year}/{Term}/{XH}?IsConti=0`（`{XH, Year, Term, IsConti: "0"}`），按 `master-parser.ts` 映射解析（`MASTER_SECTION_MAP`: `1..5 -> 1..5`, `6..10 -> 8..12`, `11..13 -> 14..16`；支持单周/双周拆分、`[考试]` 标记）；
  - **考试**：`GET ArrExamNewService/QueryStuExamList?GraduateID={GraduateID}&Year={Year}&Term={Term}`，校验 `ret == 0 && errcode == 0`、`GraduateID`、`Year`/`Term` 与严格日历日期。

#### E. 实验教学 (`syjx.rs` — `https://syjx.whut.edu.cn/api/minipro`)
- `GET /captcha` → `captcha_key` + `captcha_image` (data URI)；
- `POST /login` JSON `{type:"student", student_number, password, captcha, captcha_key}` → `Authorization: Bearer <token>`（`Zeroizing<String>`）；
- `POST /term_list` (`{}`) → 找 `is_on == 1` 的学期 `id`；
- `POST /student/experimental_projects_list` (`{term_id, check_status: 0}`) → 每条响应必须校验 HTTP 2xx 且 `status == "success" && code == 200`；
- 字段完全对齐上游：`name = project.name`（实验课名）、`note = project.project_name`（具体项目名）、`seat = project.seat_number`、`teacher = join("、")`、`start_time`/`end_time` 保留；节次解析优先标签映射（`第1-5节→1-5`, `第6-10节→8-12`, `第11-13节→14-16`, `中课1/2→6/7`, `晚课→13`），失败则按 `SECTION_TIMES` 重叠区间兜底。

#### F. 标准时间表常量（`SECTION_TIMES`，东八区）
`1: 8:00-8:45`, `2: 8:50-9:35`, `3: 9:55-10:40`, `4: 10:45-11:30`, `5: 11:35-12:20`, `6(中课1): 12:25-13:10`, `7(中课2): 13:15-13:50`, `8: 14:00-14:45`, `9: 14:50-15:35`, `10: 15:40-16:25`, `11: 16:45-17:30`, `12: 17:35-18:20`, `13(晚课): 18:20-19:00`, `14: 19:00-19:45`, `15: 19:50-20:35`, `16: 20:40-21:25`。

### 4.4 Rust 纯领域计算与单一分享协议 (`domain.rs` & `share.rs`)
- **实验课重叠去重 (`dedupe_courses`)**：同名、同星期、节次重叠时实验课周次覆盖普通导入课，手动课不受影响。
- **WHUT 5 分制 GPA 与均分计算 (`compute_grade_summary`)**：按第 2.3 节裁决 3 实现，返回总览与分学期统计。
- **课表异动 Diff (`diff_course_changes`)**：精确移植上游三阶段唯一匹配算法，过滤已过去课时。
- **`iwut://share` v1 唯一权威编解码器 (`share.rs`)**：
  - 编码：`encode_course_share` / `encode_palette_share` 生成 `iwut://share?data=...`（强制 UTF-8 长度 ≤ 1800B）；
  - 解析：`parse_share_envelope(raw: String)` 严格限制输入 ≤ 12000 字符、JSON 嵌套深度 ≤ 6（基于真实词法/流式解析，不误杀字符串内花括号）、过滤全部 ISO 控制字符、校验所有字段边界（`day 1..=7`, `section 1..=16`, `week 1..=25`, `HH:mm` 时间范围、颜色合法性）。

---

## 5. Android 安全、加密存储与系统集成设计

### 5.1 双层硬件密钥库与 60 秒会话密钥 (`StrongBoxVault.kt` + `SessionLockManager.kt`)
1. **StrongBox 自动回退 TEE**：调用 `KeyGenerator.generateKey()` 时若抛出 `StrongBoxUnavailableException`，自动降级为 TEE（`setIsStrongBoxBacked(false)`）并记录真实承载后端类型。
2. **双层密钥隔离**：
   - **Tier-1 后台运维密钥 (`dev.iwut.fortress.bg_key`)**：硬件 AES-256-GCM，不要求前台即时交互，专用于加密 **SQLCipher Raw Key**、**校园网磁贴凭据** 与 **合成 `visitorId`**；
   - **Tier-2 生物识别强认证密钥 (`dev.iwut.fortress.bio_key`)**：仅在开启生物识别锁时创建，配置 `setUserAuthenticationRequired(true)`、API 30+ `setUserAuthenticationParameters(0, AUTH_BIOMETRIC_STRONG)` / API 29 `setUserAuthenticationValidityDurationSeconds(-1)`、`setInvalidatedByBiometricEnrollment(true)`；
   - **会话密钥包装（Session KEK）**：开启生物识别锁时随机生成 256-bit `Session KEK`（明文仅驻留于内存 `ByteArray`），用 `bio_key` 加密一份密文存盘，并用 `Session KEK` 加密 CAS 凭据与实验系统（`syjx`）凭据；
     - 解锁 App 时弹出一次 `BiometricPrompt(CryptoObject)`，用 `bio_key` 解出内存 `Session KEK`；
     - 监听 `ProcessLifecycleOwner`，App 切入后台 **60 秒** 后定时自动 `Arrays.fill(sessionKek, 0)` 清零并置锁定态；
     - 开启/关闭生物识别锁执行原子重加密迁移；
     - 捕获 `KeyPermanentlyInvalidatedException` 时保留 Tier-1 本地加密数据库，清除失效的 Tier-2 锁与凭据槽位，引导用户重新验证账号密码重建锁。
3. **同步落盘**：所有密钥槽位写入均在 `Dispatchers.IO` 上使用 `.commit()`，彻底消除进程突杀丢密钥的竞态。
4. **一键销毁 (`PanicWipeManager`)**：关闭 `EncryptedDatabase` → 删除 `.db`/`.db-wal`/`.db-shm` → 清空全部 `SharedPreferences` 与本地壁纸文件 → `IwutSession.clearSession()` → 删除全部 Keystore Alias → 取消所有闹钟/通知/DND 规则 → 清空双尺寸桌面小组件。

### 5.2 Room + SQLCipher 4.6 全库加密 (`EncryptedDatabase.kt`)
1. **修复零密钥致命 Bug 与冷启动零 PBKDF2 延迟**：
   - 从 Tier-1 读取 32 字节主密钥，转为 ASCII 字节数组 `x'<64-hex>'`（Raw 256-bit Key，跳过 256,000 轮 PBKDF2 节省 ~200ms 冷启动），传入 `SupportOpenHelperFactory(rawKeyBytes, hook, /* clearPassphrase = */ true)`，由 SQLCipher 在首次 `open` 载入后自动清零，**绝不在 `buildDatabase()` 的 `finally` 中提前清零**；
   - 在 `SQLiteDatabaseHook.postKey()` 中执行 `PRAGMA cipher_memory_security = ON;`、`PRAGMA secure_delete = ON;`、`PRAGMA journal_mode = WAL;`、`PRAGMA foreign_keys = ON;`。
2. **数据表与原子写入**：
   - `user_profile`、`courses`、`grades`、`exams`（含 `arranged: Boolean`）、`academic_notifications`、`palettes`（预置 10 套上游内置配色）、`app_settings`；
   - 所有同步替换操作统一采用 Room `@Transaction` 保证原子性（导入本科/研究生课表时保留 `manual` 与 `lab` 并运行 Rust `dedupe_courses`；导入实验课时仅替换 `lab` 并去重）。

### 5.3 双重隔离沙盒分享解析与离线扫码 (`sandbox/` & `qr/`)
- `IsolatedShareParserService`（`android:isolatedProcess="true"`, `android:exported="false"`）：加载 `libiwut_core.so` 调用 Rust `parse_share_envelope(raw)`，将净化后的强类型结果通过 `Bundle` 回传主进程；配套 `IsolatedShareParserClient`（协程 `bindService` + 3s 超时 + 自动 `unbindService`）。
- 离线二维码生成（`com.google.zxing:core`）：直接渲染高对比度 QR Bitmap，支持导出图片/复制 `iwut://share` 文本；
- 离线实时扫码（`androidx.camera:camera-camera2/lifecycle/view` + `com.google.zxing:core`）：零 Google MLKit / Play Services，支持实时相机扫码、系统照片选择器离线解码二维码图片、`iwut://share` Deep Link Intent 与剪贴板识别，全部文本均必须经 `IsolatedShareParserClient` 净化后再弹预览确认框。

### 5.4 校园网、提醒、自动勿扰、日历同步与双尺寸 Glance 小组件
- **校园网 (`wlan/`)**：`WlanAuthenticator` 绑定非 VPN 物理 Wi-Fi `Network.socketFactory` + `wifi.getAllByName`，探测 `http://223.5.5.5/generate_204`（`Host: connect.rom.miui.com`），校验重定向域为 `172.30.21.100`，取 `/api/csrf-token` 提交 `/api/account/login`，`finally` 擦除凭据 `ByteArray` 并显式关闭 OkHttp 线程池与连接池，最后 `cm.reportNetworkConnectivity(wifi, online)`；配套 `WlanTileService`（`onStartListening` + 锁屏 `unlockAndRun`）与无动画 `WlanShortcutActivity`。
- **课前/考试倒计时通知 (`notification/`)**：`CountdownReceiver` 支持倒计时 Chronometer + Android 16+ `setRequestPromotedOngoing(true)` + 课始精确撤销；未来 2 周课程滚动提醒 + 考试前一天 22:00 / 考前 1 小时双提醒 + 课程异动提醒；每 6 小时 `WorkManager` 与 `BOOT_COMPLETED` 自动续排本地闹钟与刷新小组件（绝不发起后台网络请求）。
- **上课自动免打扰 (`dnd/`)**：`CourseDndConditionProvider` + `CourseDndScheduler`，仅管理本应用 `AutomaticZenRule`，合并连续课程区间并按边界精确切换，不干涉用户全局 DND。
- **系统日历同步 (`calendar/`)**：原生 `CalendarContract`，支持创建独立本地日历（`iwut_fortress_schedule` / `ACCOUNT_TYPE_LOCAL`）或写入用户选定的可写日历，多周连续课程使用 `RRULE:FREQ=WEEKLY;COUNT=N`，支持一键清空与失败回滚。
- **双尺寸桌面小组件 (`widget/`)**：Glance `ScheduleSmallWidget`（2×2）与 `ScheduleMediumWidget`（4×2），按最近下课时间与午夜 00:00:01 精确闹钟推进；开启「小组件隐私遮罩」或启用生物识别锁时自动切换为脱敏视图。

---

## 6. UI 信息架构与交互设计（Jetpack Compose + Material 3）

采用 4 Tab 底部导航 + Material 3 动态取色（深浅色自适应）+ 单向数据流（`ViewModel` + `StateFlow`）：

1. **Tab 1 · 课表 (`ScheduleScreen`)**：顶部周次选择（1–25 周 BottomSheet + "回到本周"）、同步菜单（自动按本研身份同步 + 实验课验证码弹窗同步）、手动新增课程、扫码/分享入口；主体 `HorizontalPager` 流畅切周、左侧时间轴（可折叠 6/7/13 休息行）、星期+真实日期头与今日时间红线、同槽位多课冲突角标、点击弹出课程详情 Sheet（含实验备注/座位号、编辑/删除、单课改色、一键分享二维码）。
2. **Tab 2 · 校园 (`CampusScreen`)**：顶部学生身份卡片（支持一键脱敏）+ 校园网一键认证卡片；内建模块入口（本科成绩与 GPA 汇总页、本研考试倒计时页、课程异动通知中心）；底部校方官方直连门户（IC 空间、宿舍电费、校园网费、校园新闻 — 明确标注仅通过外部浏览器打开 `*.whut.edu.cn`）。
3. **Tab 3 · 工具与外观 (`ToolsScreen`)**：10 套内置配色 + 自定义调色盘二维码导入导出、本地壁纸与圆角/透明度/模糊定制；课前提醒、考试提醒、自动免打扰权限与开关、系统日历同步、小组件配置。
4. **Tab 4 · 安全中心 (`SecurityScreen`)**：真实硬件与加密状态面板（StrongBox/TEE 实测状态、SQLCipher 内存安全状态、DigiCert OV/SPKI Pinning 开关、零第三方外联声明）；生物识别硬件锁（实时迁移与 60s 自动重锁）、界面防窥 `FLAG_SECURE`（默认开）、小组件隐私遮罩；CAS / 实验 / 校园网凭据管理与二次确认「一键销毁」。

---

## 7. 构建、工具链与验证策略

### 7.1 本机编译环境配置（`D:\DevTools`）
设计批准后在实施计划中自动配置最小必要工具链：
- 复用并接入 `D:\DevTools\life-first-rust-20261211`（添加 `aarch64-linux-android` target，安装 `cargo-ndk`）；
- 安装便携版 JDK 17（Eclipse Temurin）与 Android Command-Line Tools（`platforms;android-36`、`build-tools;35.0.0`、`platform-tools`、`ndk;27.2.12479018`）至 `D:\DevTools`；
- 在项目内生成标准 Gradle Wrapper（`8.11.1`）及 Windows PowerShell (`scripts/build-rust-android.ps1`) + Bash (`scripts/build-rust-android.sh`) 一键编译脚本。

### 7.2 测试与验真矩阵
> 说明：带登录态的校方接口与校内局域网认证网关（`172.30.21.100`）受真实学号与校园内网环境限制，自动化测试采用基于上游源码与实测线上前端脚本构建的高保真协议 Fixture 覆盖全部核心边界，同时在 Rust 侧对公开端点（CAS 登录页 / TLS 链）保持可选的真实合约检查。

- **Rust 全量单测 (`cargo test`)**：
  - `tls`：域名白名单、非 HTTPS/域外重定向拦截、DigiCert SPKI Pin（基于实测 `cert_1.pem`）与 OV `O=武汉理工大学` 匹配及失配精确错误透传；
  - `cas`：多行/单双引号 HTML 隐藏字段提取、RSA PKCS1v15 加密、`#PM1` 挑战提取与提交、错误密码、`Zeroizing` 内存行为；
  - `jwxt` / `yjsgl` / `syjx`：`SKZC` 位掩码拆分、`yjsgl` `Y-cft`/`Y-sign`/`encode_` 与实测 JS 逐字节一致性测试、研究生 13→16 节次与单双周解析、实验课字段与时间段兜底、本研考试时间解析；
  - `domain` / `share`：实验课去重、WHUT 5 分制 GPA 与重修去重、课表三阶段异动 diff、`iwut://share` 编解码与嵌套深度/控制字符/大小越界拦截。
- **Android 全量单测与出包验证 (`./gradlew testDebugUnitTest assembleRelease`)**：
  - 沙盒分享协议、时间轴与冲突布局计算、考试提醒与 DND 区间合并、ViewModel 状态机测试；
  - `cargo ndk` 编译 `arm64-v8a/libiwut_core.so` → `uniffi-bindgen` 生成 Kotlin 绑定 → `./gradlew assembleRelease` 产出真机可签名 APK，并静态检查产物不含 `tokenteam.net`/Sentry/WebView 引用。

### 7.3 留给实现阶段自主决定的细节
- Compose 视觉间距、动效曲线与内置 Material VectorDrawable 图标集；
- Room 表索引与 Repository 内部协程并发调度细节；
- `D:\DevTools` 下工具链子目录命名与缓存复用策略。
