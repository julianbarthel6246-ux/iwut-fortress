package dev.iwut.fortress.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface CampusDao {
    // --- User Profile ---
    @Query("SELECT * FROM user_profile WHERE id = 1")
    suspend fun getProfile(): UserProfileEntity?

    @Query("SELECT * FROM user_profile WHERE id = 1")
    fun observeProfile(): Flow<UserProfileEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProfile(profile: UserProfileEntity)

    // --- Courses ---
    @Query("SELECT * FROM courses ORDER BY dayOfWeek, sectionStart, weekStart")
    suspend fun getAllCourses(): List<CourseEntity>

    @Query("SELECT * FROM courses ORDER BY dayOfWeek, sectionStart, weekStart")
    fun observeCourses(): Flow<List<CourseEntity>>

    @Query("DELETE FROM courses")
    suspend fun deleteAllCourses()

    @Query("DELETE FROM courses WHERE source = :source")
    suspend fun deleteCoursesBySource(source: String)

    @Query("DELETE FROM courses WHERE name = :name")
    suspend fun deleteCoursesByName(name: String)

    @Query("DELETE FROM courses WHERE name = :name AND source = :source")
    suspend fun deleteCoursesByNameAndSource(name: String, source: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCourses(items: List<CourseEntity>)

    @Transaction
    suspend fun replaceImportedCoursesKeepingManualAndLab(dedupedCourses: List<CourseEntity>) {
        deleteAllCourses()
        insertCourses(dedupedCourses)
    }

    @Transaction
    suspend fun replaceLabCoursesKeepingOthers(dedupedCourses: List<CourseEntity>) {
        deleteAllCourses()
        insertCourses(dedupedCourses)
    }

    @Transaction
    suspend fun saveManualCourseSlots(previousName: String?, slots: List<CourseEntity>) {
        if (!previousName.isNullOrBlank()) {
            deleteCoursesByNameAndSource(previousName, CourseSource.MANUAL)
        }
        insertCourses(slots.map { it.copy(id = 0, source = CourseSource.MANUAL) })
    }

    // --- Grades ---
    @Query("SELECT * FROM grades ORDER BY term DESC, courseName")
    suspend fun getAllGrades(): List<GradeEntity>

    @Query("SELECT * FROM grades ORDER BY term DESC, courseName")
    fun observeGrades(): Flow<List<GradeEntity>>

    @Query("DELETE FROM grades")
    suspend fun clearGrades()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGrades(items: List<GradeEntity>)

    @Transaction
    suspend fun replaceAllGrades(items: List<GradeEntity>) {
        clearGrades()
        insertGrades(items)
    }

    // --- Exams ---
    @Query("SELECT * FROM exams ORDER BY date, startTime, courseName")
    suspend fun getAllExams(): List<ExamEntity>

    @Query("SELECT * FROM exams ORDER BY date, startTime, courseName")
    fun observeExams(): Flow<List<ExamEntity>>

    @Query("DELETE FROM exams")
    suspend fun clearExams()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExams(items: List<ExamEntity>)

    @Transaction
    suspend fun replaceAllExams(items: List<ExamEntity>) {
        clearExams()
        insertExams(items)
    }

    // --- Academic Notifications ---
    @Query("SELECT * FROM academic_notifications ORDER BY createdAtMs DESC")
    suspend fun getAllNotifications(): List<AcademicNotificationEntity>

    @Query("SELECT * FROM academic_notifications ORDER BY createdAtMs DESC")
    fun observeNotifications(): Flow<List<AcademicNotificationEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNotifications(items: List<AcademicNotificationEntity>)

    @Query("UPDATE academic_notifications SET isRead = 1 WHERE id = :id")
    suspend fun markNotificationRead(id: String)

    @Query("UPDATE academic_notifications SET isRead = 1")
    suspend fun markAllNotificationsRead()

    @Query("DELETE FROM academic_notifications")
    suspend fun clearNotifications()

    // --- Palettes ---
    @Query("SELECT * FROM palettes ORDER BY isBuiltin DESC, name")
    suspend fun getAllPalettes(): List<PaletteEntity>

    @Query("SELECT * FROM palettes ORDER BY isBuiltin DESC, name")
    fun observePalettes(): Flow<List<PaletteEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPalettesIfAbsent(items: List<PaletteEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPalette(palette: PaletteEntity)

    @Query("UPDATE palettes SET isSelected = 0")
    suspend fun clearPaletteSelection()

    @Query("UPDATE palettes SET isSelected = 1 WHERE name = :name")
    suspend fun markPaletteSelected(name: String)

    @Transaction
    suspend fun selectPalette(name: String) {
        clearPaletteSelection()
        markPaletteSelected(name)
    }

    @Query("DELETE FROM palettes WHERE name = :name AND isBuiltin = 0")
    suspend fun deleteCustomPalette(name: String)

    // --- Settings ---
    @Query("SELECT * FROM app_settings WHERE id = 1")
    suspend fun getSettings(): AppSettingsEntity?

    @Query("SELECT * FROM app_settings WHERE id = 1")
    fun observeSettings(): Flow<AppSettingsEntity?>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSettingsIfAbsent(settings: AppSettingsEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSettings(settings: AppSettingsEntity)
}
