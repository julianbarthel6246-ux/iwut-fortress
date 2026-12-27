# `iWUT Fortress` Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Rebuild `TokenTeam/iwut` (v0.3.38) into `iWUT Fortress`, a zero-telemetry, zero-WebView, pure Android native + Rust protocol core client with hardware-backed security, full academic/campus feature parity, and end-to-end verified Release APK compilation.

**Architecture:** Dual-layer boundary (Scheme 1). `rust-core` (`iwut_core`, compiled to `arm64-v8a` `libiwut_core.so` via `cargo-ndk` + UniFFI 0.28 async) owns all `*.whut.edu.cn` HTTPS protocols, `rustls`/`ring` TLS pinning, `Zeroizing` credential handling (`Vec<u8>` FFI boundary), pure domain math, and the single authoritative `iwut://share` v1 codec. `android-app` (Kotlin / Jetpack Compose / Material 3 / Room + SQLCipher 4.6) owns the 2-tier StrongBox/TEE keystore + 60s in-memory Session KEK, encrypted local persistence, physical Wi-Fi WLAN authentication, `android:isolatedProcess="true"` share parsing (calling Rust), offline CameraX + ZXing QR scanning, notifications, auto-DND, native calendar sync, and dual Glance widgets.

**Tech Stack:** Rust 1.88 (`uniffi 0.28`, `tokio`, `reqwest 0.12`, `rustls 0.23`/`ring`, `rsa 0.9`, `zeroize`, `x509-parser`, `md-5`), Kotlin 2.0.21, AGP 8.9.1, Gradle 8.11.1, Compose BOM, Material 3, Room 2.6.1 + `sqlcipher-android:4.6.1`, `androidx.core:core-ktx:1.16.0`, `androidx.biometric`, Glance 1.1.1, WorkManager 2.10.0, CameraX + `com.google.zxing:core`.

**Spec:** [iwut-fortress-design.md](file:///C:/Users/6e/.gemini/antigravity/brain/36609793-c275-420d-9e27-ccc0e9fa3d11/iwut-fortress-design.md) (mirrored into `docs/superpowers/specs/2026-12-27-iwut-fortress-design.md` in Task 1).

## Global Constraints

- **Project root:** `C:\Users\6e\.gemini\antigravity\scratch\iwut-fortress` (initialized from uploaded `iwut-fortress-android.zip`; upstream reference at `...\scratch\upstream-iwut`; live JS/cert captures at `...\scratch\`).
- **Local toolchain root:** `D:\DevTools` (reuse `D:\DevTools\life-first-rust-20261211`, add `aarch64-linux-android` target + `cargo-ndk`; install portable Temurin JDK 17 + Android SDK `platforms;android-36`, `build-tools;35.0.0`, `platform-tools`, `ndk;27.2.12479018`).
- **Android SDK versions:** `compileSdk = 36`, `targetSdk = 35`, `minSdk = 29`, `abiFilters += "arm64-v8a"`, `extractNativeLibs = false`, `allowBackup = false`, `dependenciesInfo { includeInApk = false }`.
- **Brand & License:** AGPL-3.0-or-later; app name `iWUT Fortress` (`dev.iwut.fortress`), no confusing TokenTeam / official「掌上吾理」branding.
- **Zero third-party & zero WebView invariant:** Zero `tokenteam.net`, `jsdmirror`, Sentry, Expo, Firebase, Google Play Services, MLKit, or `android.webkit.WebView` anywhere in code or dependencies. Rust HTTP strictly `*.whut.edu.cn` + `.https_only(true)` + `.no_proxy()`. WLAN cleartext HTTP strictly `172.30.21.100` & `223.5.5.5` bound to physical non-VPN `TRANSPORT_WIFI`.
- **Credential & cookie hygiene:** No JVM `String` for passwords/tokens across FFI (`ByteArray`/`Vec<u8>` wiped immediately in `finally`); CAS cookies exist ONLY in Rust RAM and are NEVER persisted to disk; 6h `WorkManager` is strictly local (alarm/widget refresh only).
- **Code quality:** Clean, direct, idiomatic Rust and Kotlin; zero defensive boilerplate, zero silent error swallowing, zero dead placeholders.

## Review Focus

1. **Non-UTC+8 device timezone drift:** Campus schedules, lab dates, master `/Date(ms)/` termStart, exam countdowns, reminders, DND intervals, and calendar events must compute strictly in UTC+8 (`Asia/Shanghai`) regardless of device timezone → pinned by tests in Tasks 4 & 7.
2. **Non-contiguous week bitmasks & overlapping lab/bachelor/conflict slots:** `SKZC` odd/even masks + lab overlapping single weeks + two distinct courses colliding on the same day/section must split cleanly without dropping manual courses and stack cleanly in UI layout → pinned by tests in Tasks 5 & 8.
3. **CAS HTML quirks & `#PM1` 2FA failure/expiry:** Multiline/single-quoted `<input>` attributes, extra hidden fields on `#PM1` step, wrong SMS code, or missing challenge must yield clean typed errors without leaking credentials or deadlocking `IwutSession` → pinned by tests in Task 3.
4. **Adversarial & legitimate edge-case `iwut://share` payloads:** Deep nesting bombs `[[[[[[...`, oversized >12KB text, ISO control chars, out-of-range slots must be rejected, while legitimate course names containing `{}` (e.g. `"C++ {STL} 专题"`) MUST pass inside `isolatedProcess` → pinned by tests in Tasks 5 & 7.
5. **SQLCipher lazy open & `KeyPermanentlyInvalidatedException` recovery:** SQLCipher Raw Key must survive lazy Room open without premature zeroing (DB reopen across instances decrypts cleanly), new-fingerprint invalidation of Tier-2 `bio_key` must preserve Tier-1 Room DB, and failed syncs must not wipe existing courses → pinned by tests in Task 6.

---

## File Structure Map

- **Root & Build:** `LICENSE`, `README.md`, `docs/superpowers/specs/2026-12-27-iwut-fortress-design.md`, `docs/superpowers/plans/2026-12-27-iwut-fortress-plan.md`, `scripts/build-rust-android.ps1`, `scripts/build-rust-android.sh`
- **Rust Core (`rust-core/src/`):**
  - `lib.rs` (UniFFI async `IwutSession` + stateless domain/share exports)
  - `models.rs` (UniFFI records & typed `IwutError`)
  - `crypto.rs` (`SecretCredentials`, RSAES-PKCS1-v1_5 `Zeroizing` encryptor, synthetic `visitorId`)
  - `tls.rs` (`WutPinnedVerifier` with DigiCert CA SPKI pins + OV `O=武汉理工大学`, `.https_only(true).no_proxy()`, redirect guard)
  - `cas.rs` (`zhlgd` RSA login, robust HTML form extractor, `#PM1` secondary SMS state machine, `loginByMorE`)
  - `talent.rs` (`talent.whut.edu.cn` profile & auto Bachelor/Master resolution)
  - `jwxt.rs` (Bachelor schedule, paginated grades with `JD`, bachelor exams)
  - `yjsgl.rs` (`/Ajax.ashx` `Y-cft`/`Y-sign`/`encode_` signer, graduate schedule `master-parser`, graduate exams)
  - `syjx.rs` (`syjx.whut.edu.cn/api/minipro` captcha, login, lab projects with `note`/`seat`/`startTime`/`endTime` + fallback)
  - `domain.rs` (`SECTION_TIMES`, `dedupe_courses`, WHUT 5-point `compute_grade_summary`, 3-phase `diff_course_changes`)
  - `share.rs` (authoritative `iwut://share` v1 encoder & depth-bounded parser for `course.single` & `schedule.palette`)
- **Android App (`android-app/app/src/main/java/dev/iwut/fortress/`):**
  - `FortressApp.kt` (DI container / process lifecycle wiring)
  - `security/`: `StrongBoxVault.kt`, `SessionLockManager.kt`, `PanicWipeManager.kt`
  - `data/`: `EncryptedDatabase.kt`, `Entities.kt`, `CampusDao.kt`, `CampusRepository.kt`, `BuiltinPalettes.kt`
  - `wlan/`: `WlanAuthenticator.kt`, `WlanLoginRunner.kt`, `WlanTileService.kt`, `WlanShortcutActivity.kt`
  - `sandbox/`: `IsolatedShareParserService.kt`, `IsolatedShareParserClient.kt`
  - `qr/`: `QrCodec.kt`, `QrScannerScreen.kt`
  - `notification/`: `CountdownReceiver.kt`, `ReminderScheduler.kt`, `ReminderRefreshWorker.kt`, `BootReceiver.kt`
  - `dnd/`: `CourseDndConditionProvider.kt`, `CourseDndScheduler.kt`, `CourseDndReceiver.kt`
  - `calendar/`: `CalendarSyncManager.kt`
  - `widget/`: `ScheduleWidgetData.kt`, `ScheduleSmallWidget.kt`, `ScheduleMediumWidget.kt`, `WidgetAlarmReceiver.kt`
  - `ui/`: `MainActivity.kt`, `FortressTheme.kt`, `schedule/` (`ScheduleScreen.kt`, `ScheduleCanvas.kt`, `ScheduleViewModel.kt`, `CourseDialogs.kt`, `SyncDialogs.kt`), `campus/` (`CampusScreen.kt`, `GradesScreen.kt`, `ExamsScreen.kt`, `NotificationsScreen.kt`, `CampusViewModel.kt`), `tools/` (`ToolsScreen.kt`, `ToolsViewModel.kt`), `security/` (`SecurityScreen.kt`, `SecurityViewModel.kt`, `BiometricLockOverlay.kt`)

---

### Task 1: Workspace Initialization & Local Toolchain Provisioning

**Files:**
- Create: `C:\Users\6e\.gemini\antigravity\scratch\iwut-fortress` (unpacked from `iwut-fortress-android.zip`)
- Create: `docs/superpowers/specs/2026-12-27-iwut-fortress-design.md`, `docs/superpowers/plans/2026-12-27-iwut-fortress-plan.md`, `LICENSE`
- Create: `scripts/build-rust-android.ps1`, `android-app/gradle/wrapper/gradle-wrapper.properties`, `android-app/gradlew.bat`, `android-app/gradlew`
- Modify: `scripts/build-rust-android.sh`, `android-app/build.gradle.kts`, `android-app/app/build.gradle.kts`, `android-app/gradle.properties`

**Interfaces:**
- Produces: Working local toolchain under `D:\DevTools` (`JDK 17`, `Android SDK 36 + Build-Tools 35.0.0 + NDK 27.2.12479018`, Rust `aarch64-linux-android` + `cargo-ndk`) and reproducible Git repo with Gradle 8.11.1 wrapper + AGP 8.9.1 (`compileSdk = 36`, `targetSdk = 35`, `minSdk = 29`).

- [ ] **Step 1: Unpack skeleton zip & initialize Git repository**
  - Extract `iwut-fortress-android.zip` into `C:\Users\6e\.gemini\antigravity\scratch\iwut-fortress`, copy the approved design doc, this plan, and AGPL-3.0 `LICENSE` from `scratch/upstream-iwut/LICENSE`. Initialize `git init` and make initial baseline commit.
- [ ] **Step 2: Provision Rust Android cross-compilation target & `cargo-ndk`**
  - Using `RUSTUP_HOME=D:\DevTools\life-first-rust-20261211\rustup` and `CARGO_HOME=D:\DevTools\life-first-rust-20261211\cargo`: install `aarch64-linux-android` target on active toolchain (`1.88.0-x86_64-pc-windows-gnu` or install MSVC/gnu target matching host) and install `cargo-ndk`. Verify `rustup target list --installed` includes `aarch64-linux-android` and `cargo ndk --version` succeeds.
- [ ] **Step 3: Provision portable JDK 17 & Android Command-Line Tools / SDK 36 / NDK 27**
  - Download & extract portable Eclipse Temurin JDK 17 to `D:\DevTools\jdk-17` and Android `commandlinetools-win` to `D:\DevTools\android-sdk\cmdline-tools\latest`.
  - Accept SDK licenses and install `platform-tools`, `platforms;android-36`, `build-tools;35.0.0`, `ndk;27.2.12479018` via `sdkmanager`.
- [ ] **Step 4: Generate Gradle 8.11.1 wrapper & upgrade Android build config**
  - Update `android-app/build.gradle.kts` to AGP `8.9.1`, Kotlin `2.0.21`, KSP `2.0.21-1.0.28`; update `android-app/app/build.gradle.kts` to `compileSdk = 36`, `targetSdk = 35`, `minSdk = 29`, `extractNativeLibs = false`, adding dependencies (`androidx.core:core-ktx:1.16.0`, `androidx.lifecycle:lifecycle-process:2.8.7`, `androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7`, `androidx.navigation:navigation-compose:2.8.5`, `androidx.browser:browser:1.8.0`, `androidx.camera:camera-{core,camera2,lifecycle,view}:1.4.1`, `com.google.zxing:core:3.5.3`, `junit:junit:4.13.2`, `org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0`, `org.robolectric:robolectric:4.14.1` for JVM tests).
  - Generate Gradle Wrapper `8.11.1` in `android-app/` and write `scripts/build-rust-android.ps1` + updated `scripts/build-rust-android.sh`.
- [ ] **Step 5: Verify toolchain & commit**
  - Run: `java -version`, `cargo --version`, `cargo ndk --version`, `.\gradlew.bat --version` (all exit 0).
  - Commit: `chore: initialize iwut-fortress workspace, gradle wrapper, and sdk 36 build config`.

---

### Task 2: Rust Core Foundation — Models, Zeroizing Crypto & Hardened TLS

**Files:**
- Modify: `rust-core/Cargo.toml`, `rust-core/src/models.rs`, `rust-core/src/crypto.rs`, `rust-core/src/tls.rs`
- Test: `rust-core/src/tls.rs` (`#[cfg(test)]`), `rust-core/src/crypto.rs` (`#[cfg(test)]`)

**Interfaces:**
- Produces:
  - `models.rs`: `IwutError` (`DisallowedHost`, `CertificatePinMismatch { host }`, `InvalidCredentials`, `SmsVerificationRequired { phone_tail }`, `MobileAccountSelectionRequired { accounts }`, `Network { detail }`, `Parse { detail }`, `Crypto { detail }`), `AcademicSystem`, `StudentProfile`, `CourseItem` (including `note`, `seat`, `start_time`, `end_time`, `time_mode`, `source`), `TermSchedule`, `GradeItem` (including `grade_point`), `GradeSummary`, `TermGradeSummary`, `ExamItem` (full parsed fields + `arranged`), `LabCaptcha`, `CourseChangeNotice`, `SharePayload` (`Course` | `Palette`).
  - `crypto.rs`: `SecretCredentials::from_bytes(username: Vec<u8>, password: Vec<u8>) -> Result<Self, IwutError>`, `encrypt_cas_rsa(plaintext: &str, public_key_b64: &str) -> Result<Zeroizing<String>, IwutError>`, `generate_synthetic_visitor_id() -> String`.
  - `tls.rs`: `is_allowed_whut_host(&str) -> bool`, `ensure_allowed_whut_url(&str) -> Result<Url, IwutError>`, `PinFailureSlot`, `build_wut_http_client(strict_pinning: bool, pin_failure: Arc<PinFailureSlot>) -> Result<reqwest::Client, IwutError>`.

- [ ] **Step 1: Update `Cargo.toml` dependencies**
  - Add `md-5 = "0.10"`, `percent-encoding = "2.3"`, `uniffi = { version = "0.28", features = ["cli", "tokio"] }` (or async support in UniFFI 0.28), `tokio = { version = "1.41", features = ["rt-multi-thread", "macros", "time", "sync"] }`, `hex = "0.4"`.
- [ ] **Step 2: Write failing tests for `crypto.rs` and `tls.rs`**
  - `test_secret_credentials_rejects_invalid_utf8_and_zeroizes`
  - `test_encrypt_cas_rsa_roundtrip_with_ephemeral_key`
  - `test_synthetic_visitor_id_is_32_hex_chars`
  - `test_allowed_whut_hosts_and_https_only_urls` (accepts `whut.edu.cn`, `zhlgd.whut.edu.cn`, rejects `http://zhlgd.whut.edu.cn`, `whut.edu.cn.evil.com`, `tokenteam.net`)
  - `test_spki_pin_and_ov_org_accept_real_whut_chain_and_reject_mismatched_pin` (using real DER bytes extracted from `scratch/cert_0.pem` & `scratch/cert_1.pem`, verifying `O=武汉理工大学` and exact DigiCert Intermediate CA + Global Root G2 SPKI SHA-256 hashes, and confirming `PinFailureSlot` captures `host` on mismatch).
- [ ] **Step 3: Run tests to verify failure**
  - Run: `cargo test --manifest-path rust-core/Cargo.toml tls crypto` → Expected: FAIL.
- [ ] **Step 4: Implement `models.rs`, `crypto.rs`, and `tls.rs`**
  - Compute and embed exact Base64 SPKI SHA-256 hashes for `DigiCert Basic OV G2 TLS CN RSA4096 SHA256 2022 CA1` and `DigiCert Global Root G2`; verify leaf+intermediates chain against pins AND leaf Subject `O == "武汉理工大学"` when `strict_pinning = true`; configure `.https_only(true)` and `.no_proxy()`.
- [ ] **Step 5: Run tests and commit**
  - Run: `cargo test --manifest-path rust-core/Cargo.toml tls crypto` → Expected: PASS.
  - Commit: `feat(rust): implement zeroizing byte-boundary crypto, models, and DigiCert OV/SPKI pinned TLS`.

---

### Task 3: Rust CAS Auth State Machine & Talent Student Profile

**Files:**
- Modify: `rust-core/src/cas.rs`
- Create: `rust-core/src/talent.rs`
- Test: `rust-core/src/cas.rs` (`#[cfg(test)]`), `rust-core/src/talent.rs` (`#[cfg(test)]`)

**Interfaces:**
- Consumes: `crypto::{SecretCredentials, encrypt_cas_rsa}`, `tls::ensure_allowed_whut_url`, `models::{IwutError, StudentProfile, AcademicSystem}`.
- Produces:
  - `cas.rs`: `PendingSmsChallenge`, `MobileCaptcha { image_bytes: Vec<u8> }`, `MobileAccountOption { id_number: String, role_name: String, unit_name: String }`, `cas_login_for_service(client, creds, visitor_id, target_url, pending_sms: &mut Option<PendingSmsChallenge>) -> Result<(), IwutError>`, `cas_submit_sms_code(client, code: &str, pending_sms: &mut Option<PendingSmsChallenge>) -> Result<(), IwutError>`, `cas_fetch_mobile_captcha(client) -> Result<Vec<u8>, IwutError>`, `cas_send_mobile_sms(client, mobile: &str, captcha: &str) -> Result<(), IwutError>`, `cas_login_mobile(client, mobile: &str, code: &str, service_url: &str, account: Option<&str>) -> Result<(), IwutError>`.
  - `talent.rs`: `fetch_student_profile(client, creds, visitor_id, pending_sms) -> Result<StudentProfile, IwutError>`, `parse_student_profile(login_json, student_json, colleges_json, edu_dict_json) -> Result<StudentProfile, IwutError>`.

- [ ] **Step 1: Write failing tests for `cas.rs` and `talent.rs`**
  - `test_extract_login_form_handles_multiline_single_quotes_and_real_cas_html` (tests against real `cas_login.html` snippet + multiline `<input\n name="lt"\n value='LT-123'>`).
  - `test_extract_pm1_sms_challenge_dynamic_name_hidden_fields_and_phone_tail` (verifies `#PM1` detection, dynamic `name` attribute extraction, updated `lt`/`execution`, phone tail `"8899"`).
  - `test_cas_submit_sms_without_pending_challenge_returns_parse_error` (and clears state cleanly on completion/error).
  - `test_cas_detects_chinese_and_english_wrong_password`.
  - `test_parse_student_profile_bachelor_master_and_partial_expand_field_fallback` (verifies `card_no`, `college`, `edu_level="本科"` → `AcademicSystem::Bachelor`, `edu_level="硕士研究生"` → `AcademicSystem::Master`, and partial fallback retaining `student_id`/`name` when `expandField` is null).
- [ ] **Step 2: Run tests to verify failure**
  - Run: `cargo test --manifest-path rust-core/Cargo.toml cas talent` → Expected: FAIL.
- [ ] **Step 3: Implement `cas.rs` and `talent.rs`**
  - Fix `cas.rs:117` quote bug; use `POST /tpass/rsa?skipWechat=true`, submit `ul`, `pl`, empty `rsa`, `lt`, `execution`, `_eventId=submit`, `visitorId`, `ua`; implement `#PM1` state machine and `loginByMorE`; implement `talent.rs` allowing recoverable 404 on root `/` redirect before calling `/information-center/xd/user/getLoginUserNew/2` and concurrent dictionary fetches.
- [ ] **Step 4: Run tests and commit**
  - Run: `cargo test --manifest-path rust-core/Cargo.toml cas talent` → Expected: PASS.
  - Commit: `feat(rust): implement zhlgd CAS RSA/SMS state machine and talent profile binding`.

---

### Task 4: Rust Academic Protocols — Bachelor (`jwxt`), Graduate (`yjsgl`) & Lab (`syjx`)

**Files:**
- Modify: `rust-core/src/jwxt.rs`, `rust-core/src/lab.rs` (rename/keep as `syjx.rs` or `lab.rs`)
- Create: `rust-core/src/yjsgl.rs`
- Test: unit tests in `jwxt.rs`, `yjsgl.rs`, `lab.rs`

**Interfaces:**
- Consumes: `cas::cas_login_for_service`, `domain::SECTION_TIMES`, `models::{CourseItem, TermSchedule, GradeItem, ExamItem, LabCaptcha, IwutError}`.
- Produces:
  - `jwxt.rs`: `fetch_bachelor_schedule(client, creds, visitor_id, expected_student_id, pending_sms) -> Result<TermSchedule, IwutError>`, `fetch_bachelor_grades(client, creds, visitor_id, expected_student_id, pending_sms) -> Result<Vec<GradeItem>, IwutError>`, `fetch_bachelor_exams(client, creds, visitor_id, term_code, pending_sms) -> Result<Vec<ExamItem>, IwutError>`, `parse_exam_time(raw: &str, strict_calendar: bool) -> ParsedExamTime`.
  - `yjsgl.rs`: `build_signed_ajax_request(uri_template, method, csrf_cookie, raw_params) -> SignedAjaxRequest`, `fetch_master_schedule(client, creds, visitor_id, expected_student_id, pending_sms) -> Result<TermSchedule, IwutError>`, `fetch_master_exams(client, creds, visitor_id, expected_student_id, pending_sms) -> Result<Vec<ExamItem>, IwutError>`, `parse_master_course_rows(rows) -> Vec<CourseItem>`.
  - `lab.rs`: `fetch_lab_captcha(client) -> Result<LabCaptcha, IwutError>`, `fetch_lab_courses(client, creds, captcha_key, captcha_code, term_start_date) -> Result<Vec<CourseItem>, IwutError>`, `parse_lab_projects(projects, term_start_date) -> Vec<CourseItem>`.

- [ ] **Step 1: Write failing tests for `jwxt.rs`, `yjsgl.rs`, and `lab.rs`**
  - `test_yjsgl_ajax_signing_and_encode_matches_live_global_js` (verifies exact `Y-cft`, `Y-sign` pre-encode sorted MD5, and `encode_` Base64 with `+`→`%2B` against known values computed directly from live `Global.js` logic).
  - `test_yjsgl_date_ms_utc8_conversion_does_not_shift_day` (e.g. `/Date(1772380800000)/` → `2026-03-02` in UTC+8 regardless of host timezone).
  - `test_master_course_parser_13_to_16_mapping_odd_even_weeks_and_exam_prefix`.
  - `test_jwxt_skzc_bitmask_splits_non_contiguous_weeks_and_validates_bounds`.
  - `test_jwxt_exam_time_parser_supports_cn_and_iso_and_rejects_invalid_feb_31`.
  - `test_lab_parser_maps_course_name_project_note_seat_and_time_range_fallback` (verifies `name=p.name`, `note=p.project_name`, `seat=p.seat_number`, `start_time`/`end_time`, and time-range fallback when label is unrecognized).
- [ ] **Step 2: Run tests to verify failure**
  - Run: `cargo test --manifest-path rust-core/Cargo.toml jwxt yjsgl lab` → Expected: FAIL.
- [ ] **Step 3: Implement `jwxt.rs`, `yjsgl.rs`, and upgraded `lab.rs`**
  - Verify `expected_student_id` on `currentUser.do` and `getLoggedInUser`; check HTTP 2xx + `status=="success" && code==200` on all 4 `syjx` calls; enforce strict `rows.len() >= totalSize` check in grade pagination; implement exact UTC+8 date math without system-local timezone dependency.
- [ ] **Step 4: Run tests and commit**
  - Run: `cargo test --manifest-path rust-core/Cargo.toml jwxt yjsgl lab` → Expected: PASS.
  - Commit: `feat(rust): implement jwxt, yjsgl signed graduate API, and upstream-aligned syjx lab parser`.

---

### Task 5: Rust Domain Engines, Authoritative `iwut://share` Codec & UniFFI Async Session Build

**Files:**
- Create: `rust-core/src/domain.rs`, `rust-core/src/share.rs`
- Modify: `rust-core/src/lib.rs`
- Test: unit tests in `domain.rs`, `share.rs`, `lib.rs`

**Interfaces:**
- Consumes: Tasks 2–4 (`models`, `tls`, `crypto`, `cas`, `talent`, `jwxt`, `yjsgl`, `lab`).
- Produces:
  - `domain.rs`: `SECTION_TIMES`, `dedupe_courses(courses: Vec<CourseItem>) -> Vec<CourseItem>`, `compute_grade_summary(grades: &[GradeItem]) -> GradeSummary`, `diff_course_changes(previous: &[CourseItem], current: &[CourseItem], term_start: &str, now_ms: i64) -> Vec<CourseChangeNotice>`.
  - `share.rs`: `encode_course_share(name: &str, teacher: &str, slots: &[CourseItem]) -> Result<String, IwutError>`, `encode_palette_share(palette: &PalettePayload) -> Result<String, IwutError>`, `parse_share_envelope(raw: &str) -> Result<SharePayload, IwutError>`.
  - `lib.rs` UniFFI exports: `IwutSession` (async methods taking `Vec<u8>` creds: `bind_profile`, `fetch_bachelor_schedule`, `fetch_master_schedule`, `fetch_bachelor_grades`, `fetch_bachelor_exams`, `fetch_master_exams`, `submit_cas_sms_code`, `fetch_mobile_captcha`, `send_mobile_sms`, `login_mobile`, `fetch_lab_captcha`, `fetch_lab_courses`, `set_strict_pinning`, `clear_session`) + stateless exports (`generate_visitor_id`, `dedupe_courses`, `compute_grade_summary`, `diff_course_changes`, `encode_course_share`, `encode_palette_share`, `parse_share_envelope`).

- [ ] **Step 1: Write failing tests for `domain.rs` and `share.rs`**
  - `test_dedupe_courses_lab_overrides_single_overlapping_week_preserves_manual`.
  - `test_compute_grade_summary_whut_5_point_scale_jd_precedence_retake_dedup_and_pass_fail`.
  - `test_diff_course_changes_three_phase_matching_and_ignores_past_classes` (room change, time shift, added/cancelled week, ignoring past weeks in UTC+8).
  - `test_share_roundtrip_course_single_and_palette_under_1800_bytes`.
  - `test_share_parser_accepts_braces_in_course_name_and_rejects_nesting_bomb_oversize_control_chars` (explicitly tests `"C++ {STL} 专题"`, `[[[[[[[`, >12000 chars, `\u0000`, `sectionStart > sectionEnd`, `iwut://share?data=...`, and web `?iwut=share?...` URLs).
- [ ] **Step 2: Run tests to verify failure**
  - Run: `cargo test --manifest-path rust-core/Cargo.toml domain share` → Expected: FAIL.
- [ ] **Step 3: Implement `domain.rs`, `share.rs`, and `lib.rs`**
  - Wire UniFFI 0.28 async exports on `IwutSession` with `tokio::sync::Mutex` around mutable session/challenge state (never holding lock across unrelated work or deadlocking on error).
- [ ] **Step 4: Run full Rust test suite, build `libiwut_core.so` & generate Kotlin UniFFI bindings**
  - Run: `cargo test --manifest-path rust-core/Cargo.toml` → Expected: 100% PASS.
  - Run: `.\scripts\build-rust-android.ps1` → Expected: produces `android-app/app/src/main/jniLibs/arm64-v8a/libiwut_core.so` and `android-app/app/src/main/java/uniffi/iwut_core/iwut_core.kt`.
- [ ] **Step 5: Commit**
  - Commit: `feat(rust): add domain engines, authoritative share codec, async UniFFI session, and arm64-v8a build`.

---

### Task 6: Android Security Core — Two-Tier StrongBox Vault, 60s Session KEK, Fixed SQLCipher Room DB & Panic Wipe

**Files:**
- Modify: `android-app/app/src/main/java/dev/iwut/fortress/security/StrongBoxVault.kt`, `android-app/app/src/main/java/dev/iwut/fortress/data/EncryptedDatabase.kt`
- Create: `android-app/app/src/main/java/dev/iwut/fortress/security/SessionLockManager.kt`, `android-app/app/src/main/java/dev/iwut/fortress/security/PanicWipeManager.kt`, `android-app/app/src/main/java/dev/iwut/fortress/data/Entities.kt`, `android-app/app/src/main/java/dev/iwut/fortress/data/CampusDao.kt`, `android-app/app/src/main/java/dev/iwut/fortress/data/BuiltinPalettes.kt`, `android-app/app/src/main/java/dev/iwut/fortress/data/CampusRepository.kt`, `android-app/app/src/main/java/dev/iwut/fortress/FortressApp.kt`
- Test: `android-app/app/src/test/java/dev/iwut/fortress/security/SecurityAndDatabaseTest.kt`

**Interfaces:**
- Consumes: Generated `uniffi.iwut_core.*` (`IwutSession`, `dedupeCourses`, `computeGradeSummary`, `diffCourseChanges`, `generateVisitorId`).
- Produces:
  - `StrongBoxVault`: `KeyBackend` (`STRONGBOX` | `TEE`), `saveTier1Secret(slot, ByteArray)`, `loadTier1Secret(slot): ByteArray?`, `getOrCreateSqlCipherRawKey(): ByteArray`, `getOrCreateVisitorId(): String`, `prepareBiometricUnlockCipher(): Cipher`, `prepareBiometricEnrollCipher(): Cipher`, `unlockSessionKek(authedCipher: Cipher): ByteArray`, `enableBiometricLock(authedCipher: Cipher, sessionKek: ByteArray)`, `disableBiometricLock(sessionKek: ByteArray)`, `saveTier2Secret(slot, ByteArray, sessionKek: ByteArray?)`, `loadTier2Secret(slot, sessionKek: ByteArray?): ByteArray?`, `resetInvalidatedTier2Lock()`, `wipeAllKeysAndPrefs()`.
  - `SessionLockManager`: `lockState: StateFlow<LockState>` (`Unlocked`, `Locked`, `BiometricInvalidated`), `onUnlocked(sessionKek: ByteArray)`, `withSessionKek(block)`, `lockNow()` + 60s background timer via `ProcessLifecycleOwner`.
  - `EncryptedDatabase`: 7 Room tables (`user_profile`, `courses`, `grades`, `exams`, `academic_notifications`, `palettes`, `app_settings`) + `@Transaction` atomic sync methods in `CampusDao`.
  - `CampusRepository`: SSOT `Flow`s + suspend sync operations wiping `ByteArray` credentials in `finally`, automatic course-change diff persistence, `PanicWipeManager.executeFullWipe()`.

- [ ] **Step 1: Write failing JVM unit tests**
  - `test_sqlcipher_raw_key_format_is_64_hex_and_not_zeroed_before_open`
  - `test_session_lock_manager_wipes_kek_after_60s_background`
  - `test_biometric_invalidation_resets_tier2_without_wiping_tier1_db_key`
  - `test_repository_atomic_sync_rolls_back_on_error_and_preserves_manual_courses`
- [ ] **Step 2: Run tests to verify failure**
  - Run: `.\gradlew.bat :app:testDebugUnitTest --tests "*SecurityAndDatabaseTest"` → Expected: FAIL.
- [ ] **Step 3: Implement `StrongBoxVault`, `SessionLockManager`, `EncryptedDatabase` + `Entities`/`CampusDao`/`BuiltinPalettes`, `CampusRepository`, `PanicWipeManager`, `FortressApp`**
  - Fix SQLCipher zero-key bug: pass `x'<64-hex>'` UTF-8 bytes to `SupportOpenHelperFactory(rawKey, hook, true)` with ZERO manual `Arrays.fill` before open; set `PRAGMA cipher_memory_security=ON`, `PRAGMA secure_delete=ON`, `WAL`, `foreign_keys=ON` in `postKey()`.
  - Catch `StrongBoxUnavailableException` on `generateKey()` and retry with TEE; use `.commit()` on all vault writes; seed all 10 upstream palettes (`BUILTIN_PALETTES`) on first DB open.
- [ ] **Step 4: Run tests and commit**
  - Run: `.\gradlew.bat :app:testDebugUnitTest --tests "*SecurityAndDatabaseTest"` → Expected: PASS.
  - Commit: `feat(android): implement 2-tier StrongBox vault, 60s Session KEK, fixed SQLCipher DB, and repository`.

---

### Task 7: Android System Integrations — WLAN, Isolated Share Sandbox, Offline QR/CameraX, Reminders, Auto-DND, Calendar Sync & Dual Glance Widgets

**Files:**
- Modify: `android-app/app/src/main/java/dev/iwut/fortress/wlan/WlanAuthenticator.kt`, `WlanTileService.kt`, `sandbox/IsolatedShareParserService.kt`, `widget/ScheduleGlanceWidget.kt`, `app/src/main/AndroidManifest.xml`, `app/src/main/res/xml/network_security_config.xml`
- Create: `wlan/WlanLoginRunner.kt`, `wlan/WlanShortcutActivity.kt`, `sandbox/IsolatedShareParserClient.kt`, `qr/QrCodec.kt`, `qr/QrScannerScreen.kt`, `notification/CountdownReceiver.kt`, `notification/ReminderScheduler.kt`, `notification/ReminderRefreshWorker.kt`, `notification/BootReceiver.kt`, `dnd/CourseDndConditionProvider.kt`, `dnd/CourseDndScheduler.kt`, `dnd/CourseDndReceiver.kt`, `calendar/CalendarSyncManager.kt`, `widget/ScheduleWidgetData.kt`, `widget/ScheduleSmallWidget.kt`, `widget/ScheduleMediumWidget.kt`, `widget/WidgetAlarmReceiver.kt`, `res/xml/schedule_small_widget_info.xml`, `res/xml/shortcuts.xml`
- Test: `android-app/app/src/test/java/dev/iwut/fortress/system/SystemIntegrationsTest.kt`

**Interfaces:**
- Consumes: `StrongBoxVault`, `EncryptedDatabase`/`CampusRepository`, `uniffi.iwut_core.{parseShareEnvelope, encodeCourseShare, encodePaletteShare}`.
- Produces:
  - `WlanLoginRunner.connect(context, vault): WlanResult`, `WlanTileService`, `WlanShortcutActivity`.
  - `IsolatedShareParserClient.parse(context, rawText): ShareParseResult` (binds `IsolatedShareParserService` with 3s timeout; service calls Rust `parseShareEnvelope` inside `isolatedProcess`).
  - `QrCodec.generateQrBitmap(text, sizePx): Bitmap`, `QrCodec.decodeQrFromBitmap(bitmap): String?`, `QrScannerScreen(...)`.
  - `ReminderScheduler.rescheduleAll(context, courses, exams, settings)`, `CourseDndScheduler.sync(context, courses, termStart, enabled)`, `CalendarSyncManager.syncCourses(context, courses, termStart, targetIds, reminderMin)` & `clearSynced(context)`.
  - `ScheduleSmallWidget` (2×2) & `ScheduleMediumWidget` (4×2) + `WidgetAlarmReceiver` (exact class-end & midnight refresh + privacy mask).

- [ ] **Step 1: Write failing JVM unit tests**
  - `test_dnd_interval_merger_merges_contiguous_classes_in_utc8_across_timezones`
  - `test_exam_reminder_builder_generates_evening_22h_and_1h_before_in_utc8`
  - `test_widget_selector_picks_upcoming_today_then_tomorrow_and_respects_privacy_mask`
  - `test_qr_codec_roundtrip_for_course_and_palette_share_urls`
- [ ] **Step 2: Run tests to verify failure**
  - Run: `.\gradlew.bat :app:testDebugUnitTest --tests "*SystemIntegrationsTest"` → Expected: FAIL.
- [ ] **Step 3: Implement WLAN, Isolated Share Sandbox, Offline QR/CameraX, Reminders, Auto-DND, Calendar Sync, Dual Glance Widgets, and Manifest entries**
  - Ensure `WlanAuthenticator.login(usernameBytes, passwordBytes)` wipes inputs in `finally` and shuts down OkHttp dispatcher/pool; `CountdownReceiver` uses `setRequestPromotedOngoing(true)` on `SDK_INT >= 36`; `ReminderRefreshWorker` is strictly local (zero network calls); register `CourseDndConditionProvider`, `WlanShortcutActivity`, `BootReceiver`, `WidgetAlarmReceiver`, `ScheduleSmallWidgetReceiver`, `ScheduleMediumWidgetReceiver`, and `iwut://share` intent filter in `AndroidManifest.xml`.
- [ ] **Step 4: Run tests and commit**
  - Run: `.\gradlew.bat :app:testDebugUnitTest --tests "*SystemIntegrationsTest"` → Expected: PASS.
  - Commit: `feat(android): implement WLAN, isolated Rust share sandbox, offline CameraX/ZXing QR, reminders, auto-DND, calendar sync, and dual Glance widgets`.

---

### Task 8: Android UI — Material 3 Root, Biometric Gate, Full Interactive Schedule & Manual/Sync/Share Flows

**Files:**
- Modify: `android-app/app/src/main/java/dev/iwut/fortress/ui/MainActivity.kt`, `ui/ScheduleCanvas.kt`
- Create: `ui/FortressTheme.kt`, `ui/security/BiometricLockOverlay.kt`, `ui/schedule/ScheduleViewModel.kt`, `ui/schedule/ScheduleScreen.kt`, `ui/schedule/CourseDialogs.kt`, `ui/schedule/SyncDialogs.kt`
- Test: `android-app/app/src/test/java/dev/iwut/fortress/ui/ScheduleViewModelTest.kt`

**Interfaces:**
- Consumes: `CampusRepository`, `SessionLockManager`, `IsolatedShareParserClient`, `QrCodec`, `QrScannerScreen`, `ReminderScheduler`, `CourseDndScheduler`, `ScheduleSmallWidget`/`ScheduleMediumWidget`.
- Produces: Complete `MainActivity` (dynamic `FLAG_SECURE` defaulting ON, edge-to-edge, `iwut://share` intent ingestion, biometric lock gate, 4-tab navigation shell) and full interactive Tab 1 (`ScheduleScreen`) with `HorizontalPager` (weeks 1..25), collapsible midday/evening rows (6/7/13), `SECTION_TIMES` axis, day+date header & live time hairline, conflict stacking & detail sheet, manual multi-slot course editor (section + `HH:mm` modes), CAS/SMS 2FA/Mobile-SMS/Lab-Captcha sync dialogs, and QR share/scan import preview.

- [ ] **Step 1: Write failing unit tests for `ScheduleViewModel` & conflict slot layout**
  - `test_schedule_slot_grouper_stacks_overlapping_courses_without_hiding_any`
  - `test_schedule_viewmodel_week_math_handles_midday_collapse_and_manual_save`
  - `test_schedule_viewmodel_sms_challenge_state_transitions_and_clears_on_cancel`
- [ ] **Step 2: Run tests to verify failure**
  - Run: `.\gradlew.bat :app:testDebugUnitTest --tests "*ScheduleViewModelTest"` → Expected: FAIL.
- [ ] **Step 3: Implement `FortressTheme`, `BiometricLockOverlay`, `MainActivity`, `ScheduleViewModel`, `ScheduleCanvas`, `ScheduleScreen`, `CourseDialogs`, `SyncDialogs`**
  - Keep input dialogs converting password fields via `CharArray -> ByteArray` and wiping after passing to ViewModel/Repository; support custom local wallpaper with blur/opacity/corner-radius settings.
- [ ] **Step 4: Run tests and commit**
  - Run: `.\gradlew.bat :app:testDebugUnitTest --tests "*ScheduleViewModelTest"` → Expected: PASS.
  - Commit: `feat(ui): implement Material 3 shell, biometric gate, interactive schedule pager, sync dialogs, and QR import/share`.

---

### Task 9: Android UI — Campus Hub (Grades, Exams, Notifications, WLAN, Portals), Tools & Appearance, Security Center

**Files:**
- Create: `ui/campus/CampusViewModel.kt`, `ui/campus/CampusScreen.kt`, `ui/campus/GradesScreen.kt`, `ui/campus/ExamsScreen.kt`, `ui/campus/NotificationsScreen.kt`, `ui/campus/OfficialPortals.kt`
- Create: `ui/tools/ToolsViewModel.kt`, `ui/tools/ToolsScreen.kt`
- Create: `ui/security/SecurityViewModel.kt`, `ui/security/SecurityScreen.kt`
- Modify: `ui/MainActivity.kt` (wire Tabs 2–4 & sub-routes)
- Test: `android-app/app/src/test/java/dev/iwut/fortress/ui/CampusAndSecurityViewModelTest.kt`

**Interfaces:**
- Consumes: `CampusRepository`, `StrongBoxVault`, `SessionLockManager`, `PanicWipeManager`, `WlanLoginRunner`, `CalendarSyncManager`, `CourseDndScheduler`, `ReminderScheduler`, `OfficialPortals` (strict `*.whut.edu.cn` Custom Tabs launcher).
- Produces: Complete Tabs 2, 3, and 4 with zero placeholders:
  - Tab 2 (`CampusScreen`): identity card (maskable), WLAN one-tap card, Grades (bachelor-only gated, WHUT 5-point GPA summary + term groups + search/filter), Exams (live countdown, arranged/unarranged, status pills), Course Change Notifications center, 4 strict `*.whut.edu.cn` Custom Tabs portals (`zw`, `nyyzf`, `cwsf`, `i.whut.edu.cn`).
  - Tab 3 (`ToolsScreen`): 10 built-in palettes + custom palette editor/QR share, local wallpaper picker & live visual preview sliders, reminder/DND/calendar sync/widget privacy controls.
  - Tab 4 (`SecurityScreen`): real StrongBox/TEE/SQLCipher/TLS pinning audit dashboard, DigiCert OV/SPKI pin toggle, biometric lock setup/disable/recovery controls, `FLAG_SECURE` toggle, CAS/Lab/WLAN credential managers, 2-step Panic Wipe.

- [ ] **Step 1: Write failing unit tests for `CampusViewModel` & `SecurityViewModel`**
  - `test_official_portals_allows_only_whut_edu_cn_and_blocks_third_party`
  - `test_campus_viewmodel_hides_grades_for_master_student_and_shows_for_bachelor`
  - `test_security_viewmodel_panic_wipe_resets_all_ui_state`
- [ ] **Step 2: Run tests to verify failure**
  - Run: `.\gradlew.bat :app:testDebugUnitTest --tests "*CampusAndSecurityViewModelTest"` → Expected: FAIL.
- [ ] **Step 3: Implement Campus, Tools, and Security ViewModels & Screens, and connect all routes in `MainActivity.kt`**
- [ ] **Step 4: Run tests and commit**
  - Run: `.\gradlew.bat :app:testDebugUnitTest --tests "*CampusAndSecurityViewModelTest"` → Expected: PASS.
  - Commit: `feat(ui): implement Campus hub (grades/exams/notifications/portals), Tools & Appearance, and Security Center`.

---

### Task 10: Release Hardening, R8 Rules, Full Test Suite & End-to-End Release APK Verification

**Files:**
- Modify: `android-app/app/proguard-rules.pro`, `android-app/app/src/main/res/drawable/ic_launcher_foreground.xml`, `ic_launcher_background.xml`, `res/mipmap-anydpi-v26/ic_launcher.xml`, `README.md`
- Verify: `android-app/app/build/outputs/apk/release/app-release-unsigned.apk`

**Interfaces:**
- Consumes: All tasks 1–9.
- Produces: Verified Release APK (`arm64-v8a`), green Rust + Android test suites, and automated static security/purity audit report.

- [ ] **Step 1: Add adaptive vector launcher icon, notification/tile vector icons, string resources, and R8 Full Mode keep rules**
  - Ensure `proguard-rules.pro` keeps JNA, `uniffi.iwut_core.**`, SQLCipher, Room entities/DAOs, Glance receivers, and strips debug logs (`Log.d`/`Log.v`).
- [ ] **Step 2: Run full Rust build & unit test suite**
  - Run: `cargo test --manifest-path rust-core/Cargo.toml`
  - Run: `.\scripts\build-rust-android.ps1`
  - Expected: All Rust tests PASS; `libiwut_core.so` & `iwut_core.kt` freshly built.
- [ ] **Step 3: Run full Android unit tests, Lint, and Release APK build**
  - Run: `.\gradlew.bat :app:testDebugUnitTest :app:assembleRelease`
  - Expected: All JVM unit tests PASS; `app-release-unsigned.apk` built with R8 Full Mode minification + resource shrinking.
- [ ] **Step 4: Run automated Release APK static security & purity audit**
  - Inspect APK zip entries and manifest/DEX strings:
    - Confirm `lib/arm64-v8a/libiwut_core.so` and `lib/arm64-v8a/libsqlcipher.so` are present and stored uncompressed (`extractNativeLibs=false`);
    - Confirm ZERO occurrences of `tokenteam.net`, `sentry.io`, `jsdmirror`, `expo`, `android.webkit.WebView`, `com.google.mlkit`, or `com.google.firebase` in APK DEX/resources;
    - Confirm `allowBackup="false"`, `isolatedProcess="true"`, `FLAG_SECURE`, and `usesCleartextTraffic="false"` in compiled manifest.
- [ ] **Step 5: Update `README.md` and final commit**
  - Document architecture, security guarantees, build commands, and AGPL-3.0 notice.
  - Commit: `chore(release): add icons, R8 hardening rules, documentation, and verify release APK`.
