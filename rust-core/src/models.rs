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
    #[error("Multiple mobile accounts found; user selection required")]
    MobileAccountSelectionRequired { accounts: Vec<MobileAccountOption> },
    #[error("Network request failed: {detail}")]
    Network { detail: String },
    #[error("Protocol or JSON parse failure: {detail}")]
    Parse { detail: String },
    #[error("Cryptographic operation failed: {detail}")]
    Crypto { detail: String },
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct MobileAccountOption {
    pub id_number: String,
    pub role_name: String,
    pub unit_name: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum AcademicSystem {
    Bachelor,
    Master,
    Unknown,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct StudentProfile {
    pub student_id: String,
    pub name: String,
    pub card_id: String,
    pub college: String,
    pub edu_level: String,
    pub academic_system: AcademicSystem,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct CourseItem {
    pub name: String,
    pub room: String,
    pub teacher: String,
    pub day_of_week: u8,
    pub section_start: u8,
    pub section_end: u8,
    pub week_start: u8,
    pub week_end: u8,
    pub start_time: Option<String>,
    pub end_time: Option<String>,
    pub time_mode: String,
    pub note: Option<String>,
    pub seat: Option<i32>,
    pub source: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct TermSchedule {
    pub student_id: String,
    pub term_code: String,
    pub term_start_date: String,
    pub courses: Vec<CourseItem>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct GradeItem {
    pub id: String,
    pub term: String,
    pub course_name: String,
    pub course_code: String,
    pub course_nature: String,
    pub total_score: String,
    pub credits: String,
    pub grade_point: Option<f64>,
    pub retake_label: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct TermGradeSummary {
    pub term: String,
    pub gpa: f64,
    pub weighted_average: f64,
    pub total_credits: f64,
    pub course_count: u32,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct GradeSummary {
    pub overall_gpa: f64,
    pub weighted_average: f64,
    pub total_credits: f64,
    pub gpa_credits: f64,
    pub course_count: u32,
    pub terms: Vec<TermGradeSummary>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ExamItem {
    pub id: String,
    pub course_name: String,
    pub course_code: String,
    pub sequence: String,
    pub raw_status: String,
    pub date: String,
    pub start_time: String,
    pub end_time: String,
    pub start_at: String,
    pub end_at: String,
    pub location: String,
    pub seat: String,
    pub teacher: String,
    pub description: String,
    pub arranged: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct LabCaptcha {
    pub key: String,
    pub image_data_uri: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct CourseChangeNotice {
    pub id: String,
    pub course_name: String,
    pub summary: String,
    pub detail_json: String,
    pub created_at_ms: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct SharedCourseSlot {
    pub room: String,
    pub day_of_week: u8,
    pub section_start: u8,
    pub section_end: u8,
    pub week_start: u8,
    pub week_end: u8,
    pub start_time: Option<String>,
    pub end_time: Option<String>,
    pub time_mode: Option<String>,
    pub note: Option<String>,
    pub seat: Option<i32>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct SharedCoursePayload {
    pub name: String,
    pub teacher: String,
    pub slots: Vec<SharedCourseSlot>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct PaletteColorOverride {
    pub course_name: String,
    pub color: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct SharedPalettePayload {
    pub name: String,
    pub version: u32,
    pub colors: Vec<String>,
    pub overrides: Vec<PaletteColorOverride>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum SharePayload {
    Course { data: SharedCoursePayload },
    Palette { data: SharedPalettePayload },
}
