package dev.iwut.fortress.ui

import dev.iwut.fortress.data.AppSettingsEntity
import dev.iwut.fortress.data.CampusRepository
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.data.ExamEntity
import uniffi.iwut_core.IwutException

typealias ScheduleMutationCallback = suspend (
    courses: List<CourseEntity>,
    exams: List<ExamEntity>,
    settings: AppSettingsEntity,
    termStart: String,
) -> Unit

internal fun formatFriendlyError(
    error: Throwable,
    invalidCredentialsMessage: String = "学号或密码不正确，请检查后重试",
): String = when (error) {
    is IwutException.InvalidCredentials -> invalidCredentialsMessage
    is IwutException.CertificatePinMismatch -> "安全证书指纹不匹配（${error.host}），已拦截请求"
    is IwutException.DisallowedHost -> "已拦截非白名单域名（${error.host}）"
    is IwutException.Network -> "网络异常：${error.detail}"
    is IwutException.Parse -> "解析失败：${error.detail}"
    is IwutException.Crypto -> "加密错误：${error.detail}"
    else -> error.message?.takeIf { it.isNotBlank() } ?: "操作失败，请稍后重试"
}

internal suspend fun CampusRepository.dispatchScheduleMutated(
    onScheduleMutated: ScheduleMutationCallback,
) {
    val courses = dao.getAllCourses()
    val exams = dao.getAllExams()
    val settings = dao.getSettings() ?: AppSettingsEntity()
    val termStart = dao.getProfile()?.termStartDate.orEmpty()
    onScheduleMutated(courses, exams, settings, termStart)
}
