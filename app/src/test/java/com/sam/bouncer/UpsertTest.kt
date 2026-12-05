package com.sam.bouncer

import androidx.room.Room
import com.sam.bouncer.data.BouncerDatabase
import com.sam.bouncer.data.TempAllow
import com.sam.bouncer.data.UserBlock
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Regression test against the real Room DAOs: the methods named `upsert`
 * must really upsert. They were once plain `@Insert`s (ABORT conflict
 * strategy), so re-blocking a number that was already blocked threw a
 * UNIQUE constraint violation and crashed the app on the ledger's Block
 * button (and "Permit 24 h" had the same latent bug). The hand-written
 * fakes in [SpamStoreTest] model map-put (replace) semantics and cannot
 * see this, so the generated DAOs are exercised here instead.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpsertTest {

    private fun db() =
        Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(), BouncerDatabase::class.java,
        ).allowMainThreadQueries().build()

    @Test
    fun reblockingAnAlreadyBlockedNumberUpdatesTheRow() = runBlocking {
        val db = db()
        db.userBlockDao().upsert(UserBlock("27825550134", "first block", 1L))
        db.userBlockDao().upsert(UserBlock("27825550134", "From call log", 2L))
        val rows = db.userBlockDao().allSync()
        assertEquals(1, rows.size)
        assertEquals("From call log", rows[0].note)
        assertEquals(2L, rows[0].addedAt)
        db.close()
    }

    @Test
    fun repermittingANumberRefreshesTheAllow() = runBlocking {
        val db = db()
        db.tempAllowDao().upsert(TempAllow("27825550134", 1000L))
        db.tempAllowDao().upsert(TempAllow("27825550134", 2000L))
        val rows = db.tempAllowDao().allSync()
        assertEquals(1, rows.size)
        assertEquals(2000L, rows[0].expiresAt)
        db.close()
    }
}
