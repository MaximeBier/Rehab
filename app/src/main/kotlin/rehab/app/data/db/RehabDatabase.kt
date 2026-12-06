package rehab.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [UsageIntervalEntity::class, EventEntity::class, StreakRecordEntity::class],
    version = 2,
    exportSchema = true,
)
abstract class RehabDatabase : RoomDatabase() {
    abstract fun usageIntervals(): UsageIntervalDao
    abstract fun events(): EventDao
    abstract fun streakRecord(): StreakRecordDao

    companion object {
        /**
         * v1 → v2 (mode développeur) : colonne `test` des lignes écrites pendant une session de test. Aucune
         * donnée n'est modifiée ; les lignes existantes valent 0 (réelles).
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE usage_intervals ADD COLUMN test INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE events ADD COLUMN test INTEGER NOT NULL DEFAULT 0")
            }
        }

        // Jamais de fallbackToDestructiveMigration : la série, le journal et les réglages doivent survivre.
        fun create(context: Context): RehabDatabase =
            Room.databaseBuilder(context, RehabDatabase::class.java, "rehab.db").addMigrations(MIGRATION_1_2).build()

        fun inMemory(context: Context): RehabDatabase =
            Room.inMemoryDatabaseBuilder(context, RehabDatabase::class.java).allowMainThreadQueries().build()
    }
}
