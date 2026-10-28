package com.sam.bouncer.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert

/** A number known to be spam, from a downloaded feed or a bundled seed. */
@Entity(tableName = "spam_entry")
data class SpamEntry(
    @PrimaryKey val number: String, // digits, no leading '+'
    val type: String = "spam",
    val reports: Int = 1,
    val origin: String = ORIGIN_CALLSHIELD, // feed id, e.g. "callshield", "sa", user feed slugs
) {
    companion object {
        const val ORIGIN_CALLSHIELD = "callshield"
        const val ORIGIN_SA = "sa"
    }
}

/** A number the user added to their personal block list. */
@Entity(tableName = "user_block")
data class UserBlock(
    @PrimaryKey val number: String, // digits, no leading '+'
    val note: String = "",
    val addedAt: Long = 0L,
)

/** A call the app blocked or silenced, for the log screen. */
@Entity(tableName = "blocked_call")
data class BlockedCall(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val number: String,
    val ts: Long,
    val reason: String, // "Your block list" | "Known spam number" | "Premium-rate number"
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

    // IGNORE: the same number can appear in several lists (e.g. the SA
    // snapshot and a CallShield live sync). First writer keeps the row; the
    // number blocks either way, so nothing is lost that matters.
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

    @Insert
    suspend fun upsert(block: UserBlock)

    @Query("DELETE FROM user_block WHERE number = :number")
    suspend fun delete(number: String)
}

@Dao
interface BlockedCallDao {
    @Query("SELECT * FROM blocked_call ORDER BY ts DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<BlockedCall>

    @Insert
    suspend fun insert(call: BlockedCall)

    @Query("DELETE FROM blocked_call")
    suspend fun clear()
}

@Dao
interface TempAllowDao {
    @Query("SELECT * FROM temp_allow")
    suspend fun all(): List<TempAllow>

    @Query("SELECT * FROM temp_allow")
    fun allSync(): List<TempAllow>

    @Insert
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
