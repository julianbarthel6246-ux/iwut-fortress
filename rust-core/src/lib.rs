use std::sync::Arc;

mod cas;
pub mod crypto;
pub mod domain;
mod jwxt;
mod lab;
pub mod models;
pub mod share;
mod talent;
pub mod time;
pub mod tls;
mod yjsgl;

use cas::PendingSmsChallenge;
use crypto::{generate_synthetic_visitor_id, SecretCredentials};
use models::{
    CourseChangeNotice, CourseItem, ExamItem, GradeItem, GradeSummary, IwutError, LabCaptcha,
    SharePayload, SharedPalettePayload, StudentProfile, TermSchedule,
};
use tls::{build_wut_http_client_with_jar, PinFailureSlot};
use tokio::sync::Mutex;

uniffi::setup_scaffolding!();

struct SessionInner {
    client: reqwest::Client,
    jar: Arc<reqwest::cookie::Jar>,
    pin_failure: Arc<PinFailureSlot>,
    strict_pinning: bool,
    visitor_id: String,
    pending_sms: Option<PendingSmsChallenge>,
}

impl SessionInner {
    fn new(visitor_id: String, strict_pinning: bool) -> Result<Self, IwutError> {
        let pin_failure = Arc::new(PinFailureSlot::default());
        let (client, jar) = build_wut_http_client_with_jar(strict_pinning, Arc::clone(&pin_failure))?;
        Ok(Self {
            client,
            jar,
            pin_failure,
            strict_pinning,
            visitor_id,
            pending_sms: None,
        })
    }

    fn reset(&mut self, strict_pinning: bool) -> Result<(), IwutError> {
        let pin_failure = Arc::new(PinFailureSlot::default());
        let (client, jar) = build_wut_http_client_with_jar(strict_pinning, Arc::clone(&pin_failure))?;
        self.client = client;
        self.jar = jar;
        self.pin_failure = pin_failure;
        self.strict_pinning = strict_pinning;
        self.pending_sms = None;
        Ok(())
    }
}

fn should_allow_root_404(service_url: &str) -> bool {
    url::Url::parse(service_url).ok().is_some_and(|u| {
        u.scheme() == "https"
            && u.host_str()
                .is_some_and(|h| h.eq_ignore_ascii_case("talent.whut.edu.cn"))
            && u.path() == "/"
            && u.query().is_none()
    })
}

#[derive(uniffi::Object)]
pub struct IwutSession {
    inner: Mutex<SessionInner>,
}

#[uniffi::export(async_runtime = "tokio")]
impl IwutSession {
    #[uniffi::constructor]
    pub fn new(visitor_id: String, strict_pinning: bool) -> Result<Self, IwutError> {
        let id = if visitor_id.trim().is_empty() {
            generate_synthetic_visitor_id()
        } else {
            visitor_id.trim().to_string()
        };
        Ok(Self {
            inner: Mutex::new(SessionInner::new(id, strict_pinning)?),
        })
    }

    pub async fn set_strict_pinning(&self, enabled: bool) -> Result<(), IwutError> {
        let mut inner = self.inner.lock().await;
        inner.reset(enabled)
    }

    pub async fn clear_session(&self) -> Result<(), IwutError> {
        let mut inner = self.inner.lock().await;
        let strict = inner.strict_pinning;
        inner.reset(strict)
    }

    pub async fn bind_profile(
        &self,
        username: Vec<u8>,
        password: Vec<u8>,
    ) -> Result<StudentProfile, IwutError> {
        let creds = SecretCredentials::from_bytes(username, password)?;
        let mut guard = self.inner.lock().await;
        let SessionInner {
            client,
            pin_failure,
            visitor_id,
            pending_sms,
            ..
        } = &mut *guard;
        talent::fetch_student_profile(client, pin_failure, &creds, visitor_id, pending_sms).await
    }

    pub async fn fetch_bachelor_schedule(
        &self,
        username: Vec<u8>,
        password: Vec<u8>,
        expected_student_id: Option<String>,
    ) -> Result<TermSchedule, IwutError> {
        let creds = SecretCredentials::from_bytes(username, password)?;
        let mut guard = self.inner.lock().await;
        let SessionInner {
            client,
            pin_failure,
            visitor_id,
            pending_sms,
            ..
        } = &mut *guard;
        jwxt::fetch_bachelor_schedule(
            client,
            pin_failure,
            &creds,
            visitor_id,
            expected_student_id.as_deref(),
            pending_sms,
        )
        .await
    }

    pub async fn fetch_master_schedule(
        &self,
        username: Vec<u8>,
        password: Vec<u8>,
        expected_student_id: Option<String>,
    ) -> Result<TermSchedule, IwutError> {
        let creds = SecretCredentials::from_bytes(username, password)?;
        let mut guard = self.inner.lock().await;
        let SessionInner {
            client,
            jar,
            pin_failure,
            visitor_id,
            pending_sms,
            ..
        } = &mut *guard;
        yjsgl::fetch_master_schedule(
            client,
            jar,
            pin_failure,
            &creds,
            visitor_id,
            expected_student_id.as_deref(),
            pending_sms,
        )
        .await
    }

    pub async fn fetch_bachelor_grades(
        &self,
        username: Vec<u8>,
        password: Vec<u8>,
        expected_student_id: Option<String>,
    ) -> Result<Vec<GradeItem>, IwutError> {
        let creds = SecretCredentials::from_bytes(username, password)?;
        let mut guard = self.inner.lock().await;
        let SessionInner {
            client,
            pin_failure,
            visitor_id,
            pending_sms,
            ..
        } = &mut *guard;
        jwxt::fetch_bachelor_grades(
            client,
            pin_failure,
            &creds,
            visitor_id,
            expected_student_id.as_deref(),
            pending_sms,
        )
        .await
    }

    pub async fn fetch_bachelor_exams(
        &self,
        username: Vec<u8>,
        password: Vec<u8>,
        term_code: String,
    ) -> Result<Vec<ExamItem>, IwutError> {
        let creds = SecretCredentials::from_bytes(username, password)?;
        let mut guard = self.inner.lock().await;
        let SessionInner {
            client,
            pin_failure,
            visitor_id,
            pending_sms,
            ..
        } = &mut *guard;
        jwxt::fetch_bachelor_exams(
            client,
            pin_failure,
            &creds,
            visitor_id,
            &term_code,
            pending_sms,
        )
        .await
    }

    pub async fn fetch_master_exams(
        &self,
        username: Vec<u8>,
        password: Vec<u8>,
        expected_student_id: Option<String>,
    ) -> Result<Vec<ExamItem>, IwutError> {
        let creds = SecretCredentials::from_bytes(username, password)?;
        let mut guard = self.inner.lock().await;
        let SessionInner {
            client,
            jar,
            pin_failure,
            visitor_id,
            pending_sms,
            ..
        } = &mut *guard;
        yjsgl::fetch_master_exams(
            client,
            jar,
            pin_failure,
            &creds,
            visitor_id,
            expected_student_id.as_deref(),
            pending_sms,
        )
        .await
    }

    pub async fn submit_cas_sms_code(
        &self,
        code: String,
        allow_root_404: bool,
    ) -> Result<(), IwutError> {
        let mut guard = self.inner.lock().await;
        let SessionInner {
            client,
            pin_failure,
            pending_sms,
            ..
        } = &mut *guard;
        cas::cas_submit_sms_code(client, pin_failure, &code, allow_root_404, pending_sms).await
    }

    pub async fn fetch_mobile_captcha(&self) -> Result<Vec<u8>, IwutError> {
        let guard = self.inner.lock().await;
        cas::cas_fetch_mobile_captcha(&guard.client, &guard.pin_failure).await
    }

    pub async fn send_mobile_sms(&self, mobile: String, captcha: String) -> Result<(), IwutError> {
        let guard = self.inner.lock().await;
        cas::cas_send_mobile_sms(&guard.client, &guard.pin_failure, &mobile, &captcha).await
    }

    pub async fn login_mobile(
        &self,
        mobile: String,
        code: String,
        service_url: String,
        account: Option<String>,
    ) -> Result<(), IwutError> {
        let allow_root_404 = should_allow_root_404(&service_url);
        let guard = self.inner.lock().await;
        cas::cas_login_mobile(
            &guard.client,
            &guard.pin_failure,
            &mobile,
            &code,
            &service_url,
            account.as_deref(),
            allow_root_404,
        )
        .await
    }

    pub async fn fetch_lab_captcha(&self) -> Result<LabCaptcha, IwutError> {
        let guard = self.inner.lock().await;
        lab::fetch_lab_captcha(&guard.client, &guard.pin_failure).await
    }

    pub async fn fetch_lab_courses(
        &self,
        username: Vec<u8>,
        password: Vec<u8>,
        captcha_key: String,
        captcha_code: String,
        term_start_date: String,
    ) -> Result<Vec<CourseItem>, IwutError> {
        let creds = SecretCredentials::from_bytes(username, password)?;
        let guard = self.inner.lock().await;
        lab::fetch_lab_courses(
            &guard.client,
            &guard.pin_failure,
            &creds,
            &captcha_key,
            &captcha_code,
            &term_start_date,
        )
        .await
    }
}

#[uniffi::export]
pub fn generate_visitor_id() -> String {
    generate_synthetic_visitor_id()
}

#[uniffi::export]
pub fn dedupe_courses(courses: Vec<CourseItem>) -> Vec<CourseItem> {
    domain::dedupe_courses(courses)
}

#[uniffi::export]
pub fn compute_grade_summary(grades: Vec<GradeItem>) -> GradeSummary {
    domain::compute_grade_summary(&grades)
}

#[uniffi::export]
pub fn diff_course_changes(
    previous: Vec<CourseItem>,
    current: Vec<CourseItem>,
    term_start: String,
    now_ms: i64,
) -> Vec<CourseChangeNotice> {
    domain::diff_course_changes(&previous, &current, &term_start, now_ms)
}

#[uniffi::export]
pub fn encode_course_share(
    name: String,
    teacher: String,
    slots: Vec<CourseItem>,
) -> Result<String, IwutError> {
    share::encode_course_share(&name, &teacher, &slots)
}

#[uniffi::export]
pub fn encode_palette_share(palette: SharedPalettePayload) -> Result<String, IwutError> {
    share::encode_palette_share(&palette)
}

#[uniffi::export]
pub fn parse_share_envelope(raw: String) -> Result<SharePayload, IwutError> {
    share::parse_share_envelope(&raw)
}
