package com.sam.bouncer.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert

/** A number known to be spam, from a downloaded feed or the community snapshot. */
@Entity(tableName = "spam_entry")
data class SpamEntry(
    @PrimaryKey val number: String, // digits, no leading '+'
    val type: String = "spam",
    val reports: Int = 1,
    val origin: String = ORIGIN_CALLSHIELD, // feed id, e.g. "callshield", "community", user feed slugs
) {
    companion object {
        const val ORIGIN_CALLSHIELD = "callshield"
        /** Signed community-report snapshot: labels calls, never blocks. */
        const val ORIGIN_COMMUNITY = "community"
    }
}

/** A number the user added to their personal block list. */
@Entity(tableName = "user_block")
data class UserBlock(
    @PrimaryKey val number: String, // digits, no leading '+'
    val note: String = "",
    val addedAt: Long = 0L,
)

/**
 * One row per call the app made a verdict on, for the Ledger screen.
 * Every received call gets a row — blocked, silenced, rang, or unknown —
 * and an outbound call forwarded to voicemail is logged with [direction]
 * "out".
 */
@Entity(tableName = "call_log")
data class CallLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val number: String, // digits without '+', or NumberNormalizer.UNKNOWN
    val ts: Long,
    val reason: String, // blocked rows: "Your block list" | "Known spam number" | …; rang rows: "" or a "Suspected spam (…)" label
    val blocked: Boolean = true,
    val direction: String = "in", // "in" received | "out" redirected to voicemail
)

/** Temporary exemption so a false positive can call back; checked before feeds. */
@Entity(tableName = "temp_allow")
data class TempAllow(
    @PrimaryKey val number: String,
    val expiresAt: Long,
)

/** Simple key/value store (settings blob, feed versions, last sync). */
@Entity(tableName = "meta")
data class Meta(
    @PrimaryKey val key: String,
    val value: String,
)

@Dao
interface SpamDao {
    @Query("SELECT * FROM spam_entry")
    suspend fun all(): List<SpamEntry>

    @Query("SELECT * FROM spam_entry")
    fun allSync(): List<SpamEntry>

    @Query("SELECT * FROM spam_entry WHERE origin = :origin")
    suspend fun byOrigin(origin: String): List<SpamEntry>

    @Query("SELECT COUNT(*) FROM spam_entry WHERE origin = :origin")
    suspend fun countByOrigin(origin: String): Int

    @Query("DELETE FROM spam_entry WHERE origin = :origin")
    suspend fun deleteByOrigin(origin: String)

    // IGNORE: the same number can appear in several lists (e.g. the
    // community snapshot and a CallShield live sync). First writer keeps the
    // row; the number blocks either way, so nothing is lost that matters.
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(entries: List<SpamEntry>)
}

@Dao
interface UserBlockDao {
    @Query("SELECT * FROM user_block ORDER BY addedAt DESC")
    suspend fun all(): List<UserBlock>

    @Query("SELECT * FROM user_block ORDER BY addedAt DESC")
    fun allSync(): List<UserBlock>

    @Query("SELECT * FROM user_block WHERE number = :number")
    suspend fun byNumber(number: String): UserBlock?

    // @Upsert, not @Insert: re-blocking an already-blocked number updates
    // the row in place; a plain insert throws a UNIQUE constraint
    // violation (and crashes the UI coroutine that called it).
    @Upsert
    suspend fun upsert(block: UserBlock)

    @Query("DELETE FROM user_block WHERE number = :number")
    suspend fun delete(number: String)
}

@Dao
interface CallLogDao {
    @Query("SELECT * FROM call_log ORDER BY ts DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<CallLog>

    @Insert
    suspend fun insert(call: CallLog)

    @Query("DELETE FROM call_log")
    suspend fun clear()
}

@Dao
interface TempAllowDao {
    @Query("SELECT * FROM temp_allow")
    suspend fun all(): List<TempAllow>

    @Query("SELECT * FROM temp_allow")
    fun allSync(): List<TempAllow>

    // @Upsert, not @Insert: re-permitting refreshes expiresAt; a plain
    // insert throws a UNIQUE constraint violation (crashes the UI).
    @Upsert
    suspend fun upsert(allow: TempAllow)

    @Query("DELETE FROM temp_allow WHERE number = :number")
    suspend fun delete(number: String)

    @Query("DELETE FROM temp_allow WHERE expiresAt < :now")
    suspend fun purge(now: Long)
}

@Dao
interface MetaDao {
    @Query("SELECT * FROM meta WHERE key = :key")
    suspend fun get(key: String): Meta?

    @Upsert
    suspend fun upsert(meta: Meta)

    @Query("DELETE FROM meta WHERE key = :key")
    suspend fun delete(key: String)
}
