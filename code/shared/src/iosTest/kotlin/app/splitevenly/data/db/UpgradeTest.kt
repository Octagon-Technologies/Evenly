package app.splitevenly.data.db

import androidx.room.Room
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUUID
import platform.Foundation.stringWithContentsOfFile
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalForeignApi::class)
class UpgradeTest {
    @Test
    fun offlineLedgerSurvivesEveryUpgradeAndReopen() = runTest {
        for (version in LATEST_SCHEMA - 1 downTo 1) {
            val path = NSTemporaryDirectory() + NSUUID().UUIDString + ".db"
            try {
                val connection = BundledSQLiteDriver().open(path)
                try {
                    connection.seed(version)
                } finally {
                    connection.close()
                }
                repeat(2) {
                    val db = getRoomDatabase(Room.databaseBuilder<EvenlyDatabase>(name = path))
                    try {
                        val row = db.expenseDao().getById("expenses")
                        assertEquals(2400L, row?.amountSubunits, "from v$version, open $it")
                        assertEquals(7L, row?.rowVersion)
                        assertEquals(1900L, db.shareDao().observeByExpense("expenses").first().single().remainingSubunits)
                        assertEquals(42L, db.groupDao().getById("groups")?.deletedAt)
                        assertEquals(500L, db.settlementDao().allAllocationsForSync().single().appliedAmountSubunits)
                        assertEquals("groups", db.settlementDao().allAllocationsForSync().single().groupId)
                        if (version >= 7) assertEquals("camera.jpg", db.receiptUploadDao().all().single().localPath)
                        if (version >= 9) assertEquals(1L, db.expenseSyncStateDao().all().single().syncedVersion)
                        if (version >= 11) assertEquals(2400L, db.expenseItemDao().getByExpense("expenses").single().lineTotalSubunits)
                        if (version >= 17) assertEquals(1234L, db.rowSyncStateDao().forTable("members").single().syncedHash)
                        if (version >= 30) {
                            val draft = db.feedbackOutboxDao().pending().single()
                            assertEquals("draft", draft.message)
                            if (version < 39) assertEquals(null, draft.ownerUserId)
                        }
                    } finally {
                        db.close()
                    }
                }
            } finally {
                NSFileManager.defaultManager.removeItemAtPath(path, error = null)
            }
        }
    }

    // Populate each old table using only fields that existed at the time.
    private fun SQLiteConnection.seed(version: Int) {
        val source = requireNotNull(NSString.stringWithContentsOfFile("$SCHEMAS/$version.json", NSUTF8StringEncoding, null))
        val schema = Json.parseToJsonElement(source).jsonObject.getValue("database").jsonObject
        fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
        for (entry in schema.getValue("entities").jsonArray) {
            val entity = entry.jsonObject
            val name = entity.str("tableName")
            fun ddl(row: JsonObject) = execSQL(row.str("createSql").replace("${'$'}{TABLE_NAME}", name))
            ddl(entity)
            entity["indices"]?.jsonArray?.forEach { ddl(it.jsonObject) }
            val values = entity.getValue("fields").jsonArray.joinToString { field ->
                val f = field.jsonObject
                when (f.str("columnName")) {
                    "id" -> "'$name'"
                    "expense_id" -> "'expenses'"
                    "settlement_id" -> "'settlements'"
                    "share_id" -> "'shares'"
                    "group_id" -> "'groups'"
                    "row_version" -> "7"
                    "deleted_at" -> if (name == "groups") "42" else "NULL"
                    "synced_hash" -> "1234"
                    "share_owed_subunits", "amount_subunits", "line_total_subunits", "unit_price_subunits" -> "2400"
                    "applied_amount_subunits" -> "500"
                    "message" -> "'draft'"
                    "local_path" -> "'camera.jpg'"
                    "table_name" -> "'members'"
                    else -> when {
                        f["notNull"]?.jsonPrimitive?.content != "true" -> "NULL"
                        f.str("affinity") == "TEXT" -> "'test'"
                        else -> "1"
                    }
                }
            }
            execSQL("INSERT INTO `$name` VALUES ($values)")
        }
        schema.getValue("setupQueries").jsonArray.forEach { execSQL(it.jsonPrimitive.content) }
        execSQL("PRAGMA user_version = $version")
    }
}
