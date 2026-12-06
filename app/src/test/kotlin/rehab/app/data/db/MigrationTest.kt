package rehab.app.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * v1 → v2 : une base créée exactement comme la v1 (schéma exporté `1.json`, hash d'identité compris) s'ouvre avec la
 * migration. Room valide le schéma obtenu contre les entités v2 à l'ouverture : une migration fausse lève ici.
 * Les lignes existantes sont conservées telles quelles, et marquées réelles (`test = 0`).
 */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun createV1(name: String) {
        val schema = Json.parseToJsonElement(File("schemas/rehab.app.data.db.RehabDatabase/1.json").readText()).jsonObject["database"]!!.jsonObject
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs(); it.delete() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            schema["entities"]!!.jsonArray.forEach { e ->
                val table = e.jsonObject["tableName"]!!.jsonPrimitive.content
                db.execSQL(e.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e.jsonObject["indices"]?.jsonArray?.forEach { i -> db.execSQL(i.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            }
            schema["setupQueries"]!!.jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
            db.execSQL("INSERT INTO usage_intervals (id, target_id, start_utc, end_utc, open) VALUES (1, 'InstagramApp', 1000, 61000, 0)")
            db.execSQL("INSERT INTO events (id, type, at_utc, unlock_until_utc) VALUES (7, 'RELAPSE', 2000, 902000)")
            db.execSQL("INSERT INTO streak_record (id, best_days, installed_at_utc) VALUES (1, 24, 500)")
            db.version = 1
        }
    }

    @Test fun migrate1To2KeepsRowsAsReal() {
        createV1("migration-test.db")
        val db = Room.databaseBuilder(context, RehabDatabase::class.java, "migration-test.db")
            .addMigrations(RehabDatabase.MIGRATION_1_2).allowMainThreadQueries().build()
        try {
            val interval = db.usageIntervals().since(0).single()
            assertEquals(UsageIntervalEntity(1, "InstagramApp", 1000, 61000, open = false, test = false), interval)
            val event = db.events().all().single()
            assertEquals(EventEntity(7, "RELAPSE", 2000, 902000, test = false), event)
            assertEquals(StreakRecordEntity(1, 24, 500), db.streakRecord().get())
            assertEquals(0, db.events().countTest() + db.usageIntervals().countTest())
            assertFalse(db.openHelper.readableDatabase.version != 2)
        } finally {
            db.close()
        }
    }
}
