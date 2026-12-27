use serde::{Deserialize, Serialize};
use thiserror::Error;

#[derive(Debug, Error, uniffi::Error)]
pub enum IwutError {
    #[error("Host '{host}' is blocked by strict whut.edu.cn allowlist")]
    DisallowedHost { host: String },
    #[error("TLS certificate pin mismatch for host '{host}'")]
    CertificatePinMismatch { host: String },
    #[error("Invalid credentials or password rejected by CAS")]
    InvalidCredentials,
    #[error("SMS verification is required by zhlgd.whut.edu.cn (phone tail: {phone_tail})")]
    SmsVerificationRequired { phone_tail: String },
    #[error("Network request failed: {detail}")]
    Network { detail: String },
    #[error("Protocol or JSON parse failure: {detail}")]
    Parse { detail: String },
    #[error("Cryptographic operation failed: {detail}")]
    Crypto { detail: String },
}

#[derive(Debug, Clone, Serialize, Deserialize, uniffi::Record)]
pub struct CourseItem {
    pub name: String,
    pub room: String,
    pub teacher: String,
    pub day_of_week: u8,
    pub section_start: u8,
    pub section_end: u8,
    pub week_start: u8,
    pub week_end: u8,
    pub source: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, uniffi::Record)]
pub struct TermSchedule {
    pub student_id: String,
    pub term_code: String,
    pub term_start_date: String,
    pub courses: Vec<CourseItem>,
}

#[derive(Debug, Clone, Serialize, Deserialize, uniffi::Record)]
pub struct GradeItem {
    pub id: String,
    pub term: String,
    pub course_name: String,
    pub course_code: String,
    pub course_nature: String,
    pub total_score: String,
    pub credits: String,
    pub retake_label: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, uniffi::Record)]
pub struct ExamItem {
    pub course_name: String,
    pub course_code: String,
    pub exam_time: String,
    pub location: String,
    pub seat: String,
    pub arranged: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, uniffi::Record)]
pub struct LabCaptcha {
    pub key: String,
    pub image_data_uri: String,
}
