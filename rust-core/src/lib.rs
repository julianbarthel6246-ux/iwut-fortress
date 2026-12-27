use std::sync::Arc;

pub mod cas;
pub mod crypto;
pub mod jwxt;
pub mod lab;
pub mod models;
pub mod talent;
pub mod time;
pub mod tls;
pub mod yjsgl;

use crypto::{generate_synthetic_visitor_id, SecretCredentials};
use models::{CourseItem, ExamItem, GradeItem, IwutError, LabCaptcha, TermSchedule};
use tls::{build_wut_http_client, PinFailureSlot};
use tokio::runtime::Runtime;

uniffi::setup_scaffolding!();

#[derive(uniffi::Object)]
pub struct IwutEngine {
    rt: Runtime,
}

#[uniffi::export]
impl IwutEngine {
    #[uniffi::constructor]
    pub fn new() -> Result<Self, IwutError> {
        let rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()
            .map_err(|e| IwutError::Network {
                detail: format!("tokio runtime init failed: {e}"),
            })?;
        Ok(Self { rt })
    }

    pub fn fetch_bachelor_schedule(
        &self,
        username: String,
        password: String,
    ) -> Result<TermSchedule, IwutError> {
        let creds = SecretCredentials::new(username, password);
        let pin_failure = Arc::new(PinFailureSlot::default());
        let client = build_wut_http_client(true, Arc::clone(&pin_failure))?;
        let visitor_id = generate_synthetic_visitor_id();
        let mut pending_sms = None;
        self.rt.block_on(jwxt::fetch_bachelor_schedule(
            &client,
            &pin_failure,
            &creds,
            &visitor_id,
            None,
            &mut pending_sms,
        ))
    }

    pub fn fetch_bachelor_grades(
        &self,
        username: String,
        password: String,
    ) -> Result<Vec<GradeItem>, IwutError> {
        let creds = SecretCredentials::new(username, password);
        let pin_failure = Arc::new(PinFailureSlot::default());
        let client = build_wut_http_client(true, Arc::clone(&pin_failure))?;
        let visitor_id = generate_synthetic_visitor_id();
        let mut pending_sms = None;
        self.rt.block_on(jwxt::fetch_bachelor_grades(
            &client,
            &pin_failure,
            &creds,
            &visitor_id,
            None,
            &mut pending_sms,
        ))
    }

    pub fn fetch_bachelor_exams(
        &self,
        username: String,
        password: String,
        term_code: String,
    ) -> Result<Vec<ExamItem>, IwutError> {
        let creds = SecretCredentials::new(username, password);
        let pin_failure = Arc::new(PinFailureSlot::default());
        let client = build_wut_http_client(true, Arc::clone(&pin_failure))?;
        let visitor_id = generate_synthetic_visitor_id();
        let mut pending_sms = None;
        self.rt.block_on(jwxt::fetch_bachelor_exams(
            &client,
            &pin_failure,
            &creds,
            &visitor_id,
            &term_code,
            &mut pending_sms,
        ))
    }

    pub fn fetch_lab_captcha(&self) -> Result<LabCaptcha, IwutError> {
        let pin_failure = Arc::new(PinFailureSlot::default());
        let client = build_wut_http_client(true, Arc::clone(&pin_failure))?;
        self.rt
            .block_on(lab::fetch_lab_captcha(&client, &pin_failure))
    }

    pub fn fetch_lab_courses(
        &self,
        username: String,
        password: String,
        captcha_key: String,
        captcha_code: String,
        term_start_date: String,
    ) -> Result<Vec<CourseItem>, IwutError> {
        let creds = SecretCredentials::new(username, password);
        let pin_failure = Arc::new(PinFailureSlot::default());
        let client = build_wut_http_client(true, Arc::clone(&pin_failure))?;
        self.rt.block_on(lab::fetch_lab_courses(
            &client,
            &pin_failure,
            &creds,
            &captcha_key,
            &captcha_code,
            &term_start_date,
        ))
    }
}
