package com.sam.phoneshield.data

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [SpamEntry::class, UserBlock::class, BlockedCall::class, TempAllow::class, Meta::class],
    version = 1,
    exportSchema = false,
)
abstract class PhoneShieldDatabase : RoomDatabase() {
    abstract fun spamDao(): SpamDao
    abstract fun userBlockDao(): UserBlockDao
    abstract fun blockedCallDao(): BlockedCallDao
    abstract fun tempAllowDao(): TempAllowDao
    abstract fun metaDao(): MetaDao

    companion object {
        val META_SETTINGS = "settings"
        val META_SEED_LOADED = "seed_loaded"
        val META_LAST_SYNC = "last_sync"
        fun sourceVersionKey(id: String) = "src_version_$id"
    }
}
