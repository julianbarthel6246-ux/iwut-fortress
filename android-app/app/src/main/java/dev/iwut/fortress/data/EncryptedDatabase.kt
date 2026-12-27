package dev.iwut.fortress.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import dev.iwut.fortress.security.StrongBoxVault
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.util.Arrays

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
    val retakeLabel: String,
)

@Entity(tableName = "exams")
data class ExamEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val courseName: String,
    val courseCode: String,
    val examTime: String,
    val location: String,
    val seat: String,
    val arranged: Boolean,
)

@Dao
interface CampusDao {
    @Query("SELECT * FROM courses ORDER BY dayOfWeek, sectionStart")
    suspend fun getAllCourses(): List<CourseEntity>

    @Query("DELETE FROM courses WHERE source = :source")
    suspend fun deleteCoursesBySource(source: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCourses(items: List<CourseEntity>)

    @Query("SELECT * FROM grades ORDER BY term DESC")
    suspend fun getAllGrades(): List<GradeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGrades(items: List<GradeEntity>)

    @Query("SELECT * FROM exams")
    suspend fun getAllExams(): List<ExamEntity>

    @Query("DELETE FROM exams")
    suspend fun clearExams()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExams(items: List<ExamEntity>)
}

@Database(
    entities = [CourseEntity::class, GradeEntity::class, ExamEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class EncryptedDatabase : RoomDatabase() {
    abstract fun campusDao(): CampusDao

    companion object {
        @Volatile
        private var instance: EncryptedDatabase? = null

        /** Must be called off the main thread (StrongBox IPC + SQLCipher native init). */
        fun getInstance(context: Context, vault: StrongBoxVault): EncryptedDatabase {
            return instance ?: synchronized(this) {
                instance ?: buildDatabase(context.applicationContext, vault).also { instance = it }
            }
        }

        private fun buildDatabase(context: Context, vault: StrongBoxVault): EncryptedDatabase {
            System.loadLibrary("sqlcipher")
            val passphrase = vault.getOrCreateDatabasePassphrase()
            return try {
                val factory = SupportOpenHelperFactory(passphrase)
                Room.databaseBuilder(context, EncryptedDatabase::class.java, "iwut_fortress.db")
                    .openHelperFactory(factory)
                    .fallbackToDestructiveMigration()
                    .build()
            } finally {
                Arrays.fill(passphrase, 0.toByte())
            }
        }
    }
}
