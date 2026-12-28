package dev.iwut.fortress.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import dev.iwut.fortress.security.StrongBoxVault
import net.zetetic.database.sqlcipher.SQLiteConnection
import net.zetetic.database.sqlcipher.SQLiteDatabaseHook
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Database(
    entities = [
        UserProfileEntity::class,
        CourseEntity::class,
        GradeEntity::class,
        ExamEntity::class,
        AcademicNotificationEntity::class,
        PaletteEntity::class,
        AppSettingsEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class EncryptedDatabase : RoomDatabase() {
    abstract fun campusDao(): CampusDao

    companion object {
        const val DATABASE_NAME = "iwut_fortress.db"

        @Volatile
        private var instance: EncryptedDatabase? = null

        /** Must be called off the main thread (KeyStore IPC + SQLCipher native init). */
        fun getInstance(context: Context, vault: StrongBoxVault): EncryptedDatabase {
            return instance ?: synchronized(this) {
                instance ?: buildDatabase(context.applicationContext, vault).also { instance = it }
            }
        }

        fun closeAndResetInstance() {
            synchronized(this) {
                runCatching { instance?.close() }
                instance = null
            }
        }

        /**
         * Returns the raw SQLCipher key literal bytes (`x'<64 lowercase hex>'`) without zeroing.
         * Room opens SQLCipher lazily AFTER `buildDatabase()` returns; prematurely calling
         * `Arrays.fill(passphrase, 0)` would encrypt/open the database with an all-zero key!
         * `SupportOpenHelperFactory(..., clearPassphrase = true)` clears SQLCipher's copy on open.
         */
        internal fun buildRawPassphrase(vault: StrongBoxVault): ByteArray =
            vault.getOrCreateSqlCipherRawKey()

        internal fun createHook(): SQLiteDatabaseHook = object : SQLiteDatabaseHook {
            override fun preKey(connection: SQLiteConnection?) = Unit

            override fun postKey(connection: SQLiteConnection?) {
                connection ?: return
                connection.executeRaw("PRAGMA cipher_memory_security = ON;", null, null)
                connection.executeRaw("PRAGMA secure_delete = ON;", null, null)
                connection.executeForString("PRAGMA journal_mode = WAL;", null, null)
                connection.executeRaw("PRAGMA foreign_keys = ON;", null, null)
            }
        }

        private fun buildDatabase(context: Context, vault: StrongBoxVault): EncryptedDatabase {
            System.loadLibrary("sqlcipher")
            val rawPassphrase = buildRawPassphrase(vault)
            // Do NOT zero rawPassphrase here: Room opens lazily after buildDatabase() returns.
            // clearPassphrase = true tells SQLCipher to wipe its copy immediately upon opening.
            val factory = SupportOpenHelperFactory(
                rawPassphrase,
                createHook(),
                /* clearPassphrase = */ true,
            )
            return Room.databaseBuilder(context, EncryptedDatabase::class.java, DATABASE_NAME)
                .openHelperFactory(factory)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .fallbackToDestructiveMigration()
                .build()
        }
    }
}
