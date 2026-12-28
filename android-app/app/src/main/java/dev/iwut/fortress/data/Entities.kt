package dev.iwut.fortress.data

import androidx.room.Entity
import androidx.room.PrimaryKey

object CourseSource {
    const val IMPORTED = "imported"
    const val LAB = "lab"
    const val MANUAL = "manual"
}

@Entity(tableName = "user_profile")
data class UserProfileEntity(
    @PrimaryKey val id: Int = SINGLETON_ID,
    val studentId: String,
    val name: String,
    val cardId: String,
    val college: String,
    val eduLevel: String,
    val academicSystem: String,
    val termCode: String,
    val termStartDate: String,
    val lastSyncedAt: Long,
) {
    companion object {
        const val SINGLETON_ID = 1
    }
}

@Entity(tableName = "courses")
data class CourseEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val room: String,
    val teacher: String,
    val dayOfWeek: Int,
    val sectionStart: Int,
    val sectionEnd: Int,
    val weekStart: Int,
    val weekEnd: Int,
    val startTime: String? = null,
    val endTime: String? = null,
    val timeMode: String = "sections",
    val note: String? = null,
    val seat: Int? = null,
    val source: String,
)

@Entity(tableName = "grades")
data class GradeEntity(
    @PrimaryKey val id: String,
    val term: String,
    val courseName: String,
    val courseCode: String,
    val courseNature: String,
    val totalScore: String,
    val credits: String,
    val gradePoint: Double?,
    val retakeLabel: String,
)

@Entity(tableName = "exams")
data class ExamEntity(
    @PrimaryKey val id: String,
    val courseName: String,
    val courseCode: String,
    val sequence: String,
    val rawStatus: String,
    val date: String,
    val startTime: String,
    val endTime: String,
    val startAt: String,
    val endAt: String,
    val location: String,
    val seat: String,
    val teacher: String,
    val description: String,
    val arranged: Boolean,
)

@Entity(tableName = "academic_notifications")
data class AcademicNotificationEntity(
    @PrimaryKey val id: String,
    val kind: String,
    val courseName: String,
    val summary: String,
    val detailJson: String,
    val createdAtMs: Long,
    val isRead: Boolean = false,
)

@Entity(tableName = "palettes")
data class PaletteEntity(
    @PrimaryKey val name: String,
    val colorsJson: String,
    val overridesJson: String = "{}",
    val isBuiltin: Boolean,
    val isSelected: Boolean,
)

@Entity(tableName = "app_settings")
data class AppSettingsEntity(
    @PrimaryKey val id: Int = SINGLETON_ID,
    val showMiddaySections: Boolean = false,
    val courseReminderEnabled: Boolean = false,
    val examReminderEnabled: Boolean = false,
    val reminderMinutes: Int = 15,
    val courseDndEnabled: Boolean = false,
    val syncedCalendarIdsJson: String = "[]",
    val flagSecureEnabled: Boolean = true,
    val widgetPrivacyMask: Boolean = false,
    val strictTlsPinning: Boolean = true,
    val wallpaperUri: String? = null,
    val cardOpacity: Float = 0.85f,
    val cardCornerRadiusDp: Float = 10f,
    val wallpaperBlurDp: Float = 0f,
    val hideStudentIdentity: Boolean = false,
) {
    companion object {
        const val SINGLETON_ID = 1
    }
}
