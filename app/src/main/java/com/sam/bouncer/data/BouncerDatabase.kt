package com.sam.bouncer.data

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [SpamEntry::class, UserBlock::class, CallLog::class, TempAllow::class, Meta::class],
    version = 2,
    exportSchema = false,
)
abstract class BouncerDatabase : RoomDatabase() {
    abstract fun spamDao(): SpamDao
    abstract fun userBlockDao(): UserBlockDao
    abstract fun callLogDao(): CallLogDao
    abstract fun tempAllowDao(): TempAllowDao
    abstract fun metaDao(): MetaDao

    companion object {
        val META_SETTINGS = "settings"
        val META_SEED_LOADED = "seed_loaded"
        val META_LAST_SYNC = "last_sync"
        val META_DEVICE_UUID = "device_uuid"
        fun sourceVersionKey(id: String) = "src_version_$id"
        fun sourceErrorKey(id: String) = "src_err_$id"

        // v1: blocked_call stored only calls that were blocked. v2 renames it
        // to call_log (every received call, plus outbound voicemail forwards)
        // and adds blocked/direction; all legacy rows are blocked incoming
        // calls, so they copy over as blocked=1, direction='in'. minSdk 26
        // predates SQLite 3.25, so RENAME TO is unavailable — create + copy +
        // drop instead.
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE `call_log` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`number` TEXT NOT NULL, `ts` INTEGER NOT NULL, `reason` TEXT NOT NULL, " +
                        "`blocked` INTEGER NOT NULL DEFAULT 1, `direction` TEXT NOT NULL DEFAULT 'in')",
                )
                db.execSQL(
                    "INSERT INTO `call_log` (`id`, `number`, `ts`, `reason`, `blocked`, `direction`) " +
                        "SELECT `id`, `number`, `ts`, `reason`, 1, 'in' FROM `blocked_call`",
                )
                db.execSQL("DROP TABLE `blocked_call`")
            }
        }
    }
}
