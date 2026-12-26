package com.lifeops.briefing.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface OwnedTaskDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(task: OwnedTaskEntity)

    /** Imports never overwrite local edits or progress on a repeated import. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(tasks: List<OwnedTaskEntity>): List<Long>

    @Update
    suspend fun update(task: OwnedTaskEntity): Int

    @Query("SELECT * FROM owned_tasks WHERE id = :id")
    suspend fun getById(id: String): OwnedTaskEntity?

    @Query("SELECT * FROM owned_tasks ORDER BY deadlineEpochMillis IS NULL, deadlineEpochMillis, id")
    suspend fun getAll(): List<OwnedTaskEntity>

    @Query("SELECT * FROM owned_tasks ORDER BY deadlineEpochMillis IS NULL, deadlineEpochMillis, id")
    fun observeAll(): Flow<List<OwnedTaskEntity>>

    @Query("SELECT * FROM owned_tasks WHERE completed = 0 AND completedDurationMillis < estimatedDurationMillis ORDER BY priority DESC, deadlineEpochMillis IS NULL, deadlineEpochMillis, id")
    suspend fun getOutstanding(): List<OwnedTaskEntity>

    @Query("DELETE FROM owned_tasks WHERE id = :id")
    suspend fun deleteById(id: String): Int
}
