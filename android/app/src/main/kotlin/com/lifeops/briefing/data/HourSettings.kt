package com.lifeops.briefing.data

import com.lifeops.briefing.taste.Choice
import com.lifeops.briefing.taste.remembering
import kotlinx.coroutines.flow.Flow
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.withTransaction
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.hourSets

/** One key of the scheduling hours; see [HourSets]. A blank value is kept, so that
 * a removal reaches other devices. */
@Entity(tableName = "hour_settings")
data class HourSettingEntity(
    @PrimaryKey val key: String,
    val value: String,
    /** When the value was set, here or on another device. */
    val changedAt: Long,
)

@Dao
interface HourSettingDao {
    @Query("SELECT * FROM hour_settings")
    suspend fun getAll(): List<HourSettingEntity>

    @Query("SELECT * FROM hour_settings")
    fun observeAll(): Flow<List<HourSettingEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(rows: List<HourSettingEntity>)
}

suspend fun LifeOpsDatabase.hourSets(): HourSets = hourSets(hourSettingDao().getAll().associate { it.key to it.value })

/** Writes what differs, stamped after what it replaces. */
suspend fun LifeOpsDatabase.setHourSettings(changes: Map<String, String>, now: Long = System.currentTimeMillis()) =
    withTransaction {
        val old = hourSettingDao().getAll().associateBy { it.key }
        val rows = changes.filter { (key, value) -> (old[key]?.value ?: "") != value }
            .map { (key, value) -> HourSettingEntity(key, value, maxOf(now, (old[key]?.changedAt ?: 0) + 1)) }
        if (rows.isNotEmpty()) hourSettingDao().put(rows)
    }

/** The synced settings as stored, the taste choices among them. */
suspend fun LifeOpsDatabase.tasteSettings(): Map<String, String> = hourSettingDao().getAll().associate { it.key to it.value }

suspend fun LifeOpsDatabase.remember(made: List<Choice>) = setHourSettings(remembering(tasteSettings(), made))
