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
    is IwutException.CertificatePinMismatch -> "连接校验未通过（${error.host}），请检查当前网络环境"
    is IwutException.DisallowedHost -> "不支持的链接地址（${error.host}）"
    is IwutException.Network -> friendlyNetworkMessage(error.detail)
    is IwutException.Parse -> friendlyParseMessage(error.detail)
    is IwutException.Crypto -> friendlyCryptoMessage(error.detail)
    else -> error.message?.takeIf { it.isNotBlank() }?.let(::friendlyGenericMessage)
        ?: "操作失败，请稍后重试"
}

private val CJK_REGEX = Regex("[\\u4E00-\\u9FFF]")

private fun containsChinese(text: String): Boolean = CJK_REGEX.containsMatchIn(text)

private fun friendlyParseMessage(detail: String): String {
    val trimmed = detail.trim()
    val lower = trimmed.lowercase()
    return when {
        lower.contains("missing arranged") ||
            lower.contains("missing notarranged") ||
            lower.contains("missing cxxskcb") ||
            lower.contains("missing xscjcx") ||
            lower.contains("missing data") ||
            lower.contains("incomplete grade") ||
            lower.contains("exam row") ||
            lower.contains("exam count") ||
            lower.contains("exam time") ||
            lower.contains("invalid arranged") ||
            lower.contains("invalid notarranged") -> "教务系统返回的数据格式异常，请稍后重试"
        lower.contains("student_id mismatch") || lower.contains("graduateid mismatch") ->
            "当前登录账号与已绑定账号不一致，请重新绑定"
        lower.contains("missing userid") || lower.contains("missing xnxqdm") ->
            "未能读取当前学期信息，请先同步课表后重试"
        lower.contains("error code") || lower.contains("non-zero") ->
            "教务系统暂未返回有效数据，请稍后重试"
        containsChinese(trimmed) -> trimmed
        else -> "数据解析失败，请稍后重试"
    }
}

private fun friendlyNetworkMessage(detail: String): String {
    val trimmed = detail.trim()
    val lower = trimmed.lowercase()
    return when {
        lower.contains("timed out") || lower.contains("timeout") ->
            "连接超时，请检查校园网或网络状态后重试"
        lower.contains("http 401") || lower.contains("http 403") ->
            "登录状态已失效，请重新验证后同步"
        lower.contains("http 5") ->
            "学校服务器暂时繁忙，请稍后重试"
        lower.contains("http 404") ->
            "学校接口暂时不可用，请稍后重试"
        lower.contains("dns") || lower.contains("connect") || lower.contains("unreachable") ->
            "无法连接学校服务器，请检查网络后重试"
        containsChinese(trimmed) -> trimmed
        else -> "网络请求失败，请检查网络后重试"
    }
}

private fun friendlyCryptoMessage(detail: String): String {
    val trimmed = detail.trim()
    return if (containsChinese(trimmed)) trimmed else "本地数据校验失败，请重试"
}

private fun friendlyGenericMessage(message: String): String {
    val trimmed = message.trim()
    return if (containsChinese(trimmed)) trimmed else "操作未完成，请稍后重试"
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
