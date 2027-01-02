package com.lifeops.briefing.data

import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.adopted
import com.lifeops.briefing.tasks.settled
import com.lifeops.briefing.tags.decodeTags
import com.lifeops.briefing.tags.encodeTags
import com.lifeops.briefing.tags.tagsFromNames
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import android.content.Context
import androidx.room.Database
import androidx.room.Room
import com.lifeops.briefing.FirstRun
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.lifeops.briefing.availability.WeeklyWindows
import com.lifeops.briefing.scheduling.migratedSetId
import com.lifeops.briefing.scheduling.migratedSetName
import com.lifeops.briefing.scheduling.nameChange
import com.lifeops.briefing.scheduling.weekChange

/**
 * The app's single Room database -- the on-device replacement for the
 * home-server Python backend's SQLite-backed persistence (`lifeops/db.py`'s
 * `history_events` table, `routine_store.py`'s `routines.json`, and
 * FlowSavvy's remote task list) that the data-gather layer, WorkManager
 * compute tick, chore/social re-derivation, and native UI work all build on
 * (see this file's originating task). Cached remote tasks and locally owned
 * tasks are separate tables; refreshing the cache cannot overwrite local edits.
 * No
 * relational joins between them are declared here, since [HistoryEventEntity.domain]
 * is intentionally a loose string key rather than a strict foreign key
 * (see that entity's kdoc), and [BlockedDayEntity] has no foreign key into
 * anything either (see its own kdoc).
 *
 * Version history:
 * - v1: the very first Room schema in this app (no prior on-device
 *   relational store to migrate from -- confirmed via grep, zero Room/SQLite
 *   usage existed before that change), so there was nothing to migrate away
 *   from yet: [RoutineEntity], [HistoryEventEntity], [TaskCacheEntity].
 * - v2: adds [BlockedDayEntity] (`blocked_days` table) for the on-device
 *   "block day" quick action (`ui/PanelActionsClient.blockDay`). Unlike v1,
 *   this IS a real schema change on top of a version that may already be
 *   installed, so [MIGRATION_1_2] is a real (not destructive) migration --
 *   just `CREATE TABLE IF NOT EXISTS`, since a new additive table can't lose
 *   data from any existing table.
 * - v3: adds [ChoreCycleStateEntity] (`chore_cycle_state` table) for the
 *   on-device chore-cycle write-back (`LifeOpsComputeWorker`'s `runChoreCycle`,
 *   ported from `lifeops/runner.py`'s `run_chore`/`chore_state.json`) --
 *   same additive, non-destructive `CREATE TABLE IF NOT EXISTS` shape as
 *   v1->v2.
 * - v4: adds [OwnedTaskEntity] for explicit local capture/import. Existing
 *   tasks are not automatically copied or switched away from FlowSavvy.
 * - v5: adds the timed sessions, their marked portions, the kind and whether
 *   the estimate was guessed to `owned_tasks`. Existing progress stays in
 *   completedDurationMillis and existing estimates count as given.
 * - v6: adds the steps or items of a task, Claude's revision and the worksheet.
 * - v7: adds when a routine ends; existing routines never do.
 * - v8: adds a task's list, scheduling hours and the whole-block and
 *   drop-if-missed flags.
 * - v9: adds named scheduling hours and moves each task's own weekly hours into
 *   one.
 * - v10: adds a task's notes, location, colour and buffers.
 * - v13: gives every list a task names its own colour, see [MIGRATION_12_13].
 * - v14: turns a task's list into its first tag, see [MIGRATION_13_14].
 * - v15: "fresh each repeat" is a setting of the task, see [MIGRATION_14_15].
 * - v16: adds a task's parts and their order, "in order", no work of its own,
 *   waiting on, created and completed times and reminders.
 * - v18: adds a task's AI assessment.
 */
@Database(
    entities = [
        RoutineEntity::class, HistoryEventEntity::class, TaskCacheEntity::class,
        BlockedDayEntity::class, ChoreCycleStateEntity::class, OwnedTaskEntity::class,
        HourSettingEntity::class,
    ],
    version = 20,
    exportSchema = false,
)
@TypeConverters(TagConverter::class)
abstract class LifeOpsDatabase : RoomDatabase() {
    abstract fun routineDao(): RoutineDao
    abstract fun historyEventDao(): HistoryEventDao
    abstract fun taskCacheDao(): TaskCacheDao
    abstract fun blockedDayDao(): BlockedDayDao
    abstract fun choreCycleStateDao(): ChoreCycleStateDao
    abstract fun ownedTaskDao(): OwnedTaskDao
    abstract fun hourSettingDao(): HourSettingDao

    companion object {
        internal const val DATABASE_NAME = "lifeops.db"

        /** v1 -> v2: adds the `blocked_days` table (see this class's kdoc).
         * Matches [BlockedDayEntity]'s Room-generated column set exactly
         * (`date` TEXT primary key, `reason`/`source` nullable TEXT). */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `blocked_days` (" +
                        "`date` TEXT NOT NULL, `reason` TEXT, `source` TEXT, " +
                        "PRIMARY KEY(`date`))"
                )
            }
        }

        /** v2 -> v3: adds the `chore_cycle_state` table (see this class's
         * kdoc). Matches [ChoreCycleStateEntity]'s Room-generated column set
         * exactly (`id` INTEGER primary key, `processedIdsJoined` TEXT NOT
         * NULL, `lastRunEpochMillis` INTEGER NOT NULL). */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `chore_cycle_state` (" +
                        "`id` INTEGER NOT NULL, `processedIdsJoined` TEXT NOT NULL, " +
                        "`lastRunEpochMillis` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
            }
        }

        /** Additive only: existing caches and history remain untouched. */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `owned_tasks` (" +
                        "`id` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                        "`estimatedDurationMillis` INTEGER NOT NULL, `completedDurationMillis` INTEGER NOT NULL, " +
                        "`earliestStartEpochMillis` INTEGER NOT NULL, `deadlineEpochMillis` INTEGER, " +
                        "`priority` INTEGER NOT NULL, `completed` INTEGER NOT NULL, `splittable` INTEGER NOT NULL, " +
                        "`minimumBlockMillis` INTEGER NOT NULL, `dependenciesJson` TEXT NOT NULL, " +
                        "`pinnedBlocksJson` TEXT NOT NULL, `recurrenceJson` TEXT, `sourceProvider` TEXT, " +
                        "`sourceId` TEXT, `sourceJson` TEXT, PRIMARY KEY(`id`))"
                )
            }
        }

        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `spentJson` TEXT NOT NULL DEFAULT '{}'")
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `partsJson` TEXT NOT NULL DEFAULT '{}'")
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `kind` TEXT")
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `estimateGuessed` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `shape` TEXT")
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `itemsJson` TEXT NOT NULL DEFAULT '{}'")
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `claudeMillis` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `claudeWhy` TEXT")
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `sheet` TEXT")
            }
        }

        /** v6 -> v7: when a routine ends. */
        val MIGRATION_6_7: Migration = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `routines` ADD COLUMN `endsOn` TEXT")
                db.execSQL("ALTER TABLE `routines` ADD COLUMN `endAfter` INTEGER")
                db.execSQL("ALTER TABLE `routines` ADD COLUMN `endCountFrom` INTEGER")
            }
        }

        /** v7 -> v8: lists, scheduling hours and two task flags. */
        val MIGRATION_7_8: Migration = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `listName` TEXT")
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `hoursSpec` TEXT")
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `wholeBlock` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `dropIfMissed` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v8 -> v9: named scheduling hours. Tasks with the same weekly hours share
         * one set; hours that cannot be read stay as they are. Stamped 1, so a set
         * renamed elsewhere is never renamed back. */
        val MIGRATION_8_9: Migration = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `hour_settings` (" +
                        "`key` TEXT NOT NULL, `value` TEXT NOT NULL, `changedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`key`))"
                )
                val specs = mutableListOf<String>()
                db.query("SELECT DISTINCT hoursSpec FROM owned_tasks WHERE hoursSpec IS NOT NULL").use {
                    while (it.moveToNext()) specs += it.getString(0)
                }
                for (spec in specs) {
                    if (spec.startsWith("@")) continue
                    val weekly = WeeklyWindows.read(spec)?.text() ?: continue
                    val id = migratedSetId(weekly)
                    val rows = nameChange(id, migratedSetName(weekly)) + weekChange(id, weekly)
                    rows.forEach { (key, value) ->
                        db.execSQL("INSERT OR REPLACE INTO hour_settings VALUES (?, ?, 1)", arrayOf<Any>(key, value))
                    }
                    db.execSQL("UPDATE owned_tasks SET hoursSpec = ? WHERE hoursSpec = ?", arrayOf<Any>("@$id", spec))
                }
            }
        }

        /** v9 -> v10: task notes, location, colour and buffers. */
        val MIGRATION_9_10: Migration = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `notes` TEXT")
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `location` TEXT")
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `colour` TEXT")
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `bufferBeforeMinutes` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `bufferAfterMinutes` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v10 -> v11: built-in routines can be switched off. */
        val MIGRATION_10_11: Migration = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `routines` ADD COLUMN `off` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v11 -> v12: a task moved by hand keeps its place. */
        val MIGRATION_11_12: Migration = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `placedAfter` TEXT")
            }
        }

        /** v12 -> v13: lists become things of their own. Every name a task is filed
         * under, or that has default hours, gets a colour among the synced settings;
         * see [com.lifeops.briefing.tags]. No table changes and nothing is removed. */
        val MIGRATION_12_13: Migration = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val stored = mutableMapOf<String, String>()
                db.query("SELECT `key`, `value` FROM `hour_settings`").use {
                    while (it.moveToNext()) stored[it.getString(0)] = it.getString(1)
                }
                val names = mutableListOf<String>()
                db.query("SELECT DISTINCT `listName` FROM `owned_tasks` WHERE `listName` IS NOT NULL").use {
                    while (it.moveToNext()) names += it.getString(0)
                }
                // Stamped as old as can be, so that a choice made on any device wins.
                tagsFromNames(stored, names).forEach { (key, value) ->
                    db.execSQL(
                        "INSERT OR IGNORE INTO `hour_settings` (`key`, `value`, `changedAt`) VALUES (?, ?, 1)",
                        arrayOf<Any>(key, value),
                    )
                }
            }
        }

        /** v13 -> v14: a task has tags instead of one list. Its list is its first
         * tag; the list's colour and hours are the settings the tag reads, so they
         * stay as they are. The table is made again, SQLite here having no way to
         * rename or drop a column. */
        val MIGRATION_13_14: Migration = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val kept = listOf(
                    "id", "title", "estimatedDurationMillis", "completedDurationMillis", "earliestStartEpochMillis",
                    "deadlineEpochMillis", "priority", "completed", "splittable", "minimumBlockMillis",
                    "dependenciesJson", "pinnedBlocksJson", "recurrenceJson", "sourceProvider", "sourceId", "sourceJson",
                    "spentJson", "partsJson", "kind", "estimateGuessed", "shape", "itemsJson", "claudeMillis",
                    "claudeWhy", "sheet", "hoursSpec", "wholeBlock", "dropIfMissed", "notes", "location", "colour",
                    "bufferBeforeMinutes", "bufferAfterMinutes", "placedAfter",
                ).joinToString(", ") { "`$it`" }
                db.execSQL(
                    "CREATE TABLE `owned_tasks_new` (" +
                        "`id` TEXT NOT NULL, `title` TEXT NOT NULL, `estimatedDurationMillis` INTEGER NOT NULL, " +
                        "`completedDurationMillis` INTEGER NOT NULL, `earliestStartEpochMillis` INTEGER NOT NULL, " +
                        "`deadlineEpochMillis` INTEGER, `priority` INTEGER NOT NULL, `completed` INTEGER NOT NULL, " +
                        "`splittable` INTEGER NOT NULL, `minimumBlockMillis` INTEGER NOT NULL, " +
                        "`dependenciesJson` TEXT NOT NULL, `pinnedBlocksJson` TEXT NOT NULL, `recurrenceJson` TEXT, " +
                        "`sourceProvider` TEXT, `sourceId` TEXT, `sourceJson` TEXT, " +
                        "`spentJson` TEXT NOT NULL DEFAULT '{}', `partsJson` TEXT NOT NULL DEFAULT '{}', `kind` TEXT, " +
                        "`estimateGuessed` INTEGER NOT NULL DEFAULT 0, `shape` TEXT, " +
                        "`itemsJson` TEXT NOT NULL DEFAULT '{}', `claudeMillis` INTEGER NOT NULL DEFAULT 0, " +
                        "`claudeWhy` TEXT, `sheet` TEXT, `tags` TEXT NOT NULL DEFAULT '', " +
                        "`prioritySource` INTEGER NOT NULL DEFAULT 0, `hoursSpec` TEXT, " +
                        "`wholeBlock` INTEGER NOT NULL DEFAULT 0, `dropIfMissed` INTEGER NOT NULL DEFAULT 0, " +
                        "`notes` TEXT, `location` TEXT, `colour` TEXT, " +
                        "`bufferBeforeMinutes` INTEGER NOT NULL DEFAULT 0, " +
                        "`bufferAfterMinutes` INTEGER NOT NULL DEFAULT 0, `placedAfter` TEXT, PRIMARY KEY(`id`))"
                )
                db.execSQL(
                    "INSERT INTO `owned_tasks_new` ($kept, `tags`) " +
                        "SELECT $kept, trim(replace(replace(ifnull(`listName`, ''), char(10), ' '), char(13), ' ')) " +
                        "FROM `owned_tasks`"
                )
                db.execSQL("DROP TABLE `owned_tasks`")
                db.execSQL("ALTER TABLE `owned_tasks_new` RENAME TO `owned_tasks`")
            }
        }

        /** v14 -> v15: subtasks, which were told by their id, carry the setting. */
        val MIGRATION_14_15: Migration = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `freshEachRepeat` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE `owned_tasks` SET `freshEachRepeat` = 1 WHERE `id` LIKE 'local:sub-%'")
            }
        }

        /** v15 -> v16: new attributes, all empty on the tasks already there. */
        val MIGRATION_15_16: Migration = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                listOf(
                    "`partOrderJson` TEXT NOT NULL DEFAULT '{}'",
                    "`partsInOrder` INTEGER NOT NULL DEFAULT 0",
                    "`noOwnWork` INTEGER NOT NULL DEFAULT 0",
                    "`waitingOn` TEXT",
                    "`checkAgainEpochMillis` INTEGER",
                    "`createdAtEpochMillis` INTEGER",
                    "`completedAtEpochMillis` INTEGER",
                    "`remindersJson` TEXT NOT NULL DEFAULT '[]'",
                ).forEach { db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN $it") }
            }
        }

        /** v16 -> v17: a task's own calendar choice, unset on the tasks already there. */
        val MIGRATION_16_17: Migration = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `syncCalendar` TEXT")
            }
        }

        /** v17 -> v18: the AI's assessment of a task, none for the tasks already there. */
        val MIGRATION_17_18: Migration = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `assessment` TEXT")
            }
        }

        /** v19 -> v20: a subtask names its parent; parts kept the older way become subtasks. */
        val MIGRATION_19_20: Migration = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `parentId` TEXT")
                val rows = db.query(
                    "SELECT `id`, `dependenciesJson`, `partOrderJson`, `createdAtEpochMillis`, `completed`, " +
                        "`completedAtEpochMillis` FROM `owned_tasks`"
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            add(
                                SyncTask(
                                    id = cursor.getString(0), title = "row", estimatedDurationMillis = 1,
                                    earliestStartEpochMillis = 0, dependenciesJson = cursor.getString(1),
                                    partOrderJson = cursor.getString(2),
                                    createdAtEpochMillis = if (cursor.isNull(3)) null else cursor.getLong(3),
                                    completed = cursor.getInt(4) != 0,
                                    completedAtEpochMillis = if (cursor.isNull(5)) null else cursor.getLong(5),
                                ),
                            )
                        }
                    }
                }
                val before = rows.associateBy { it.id }
                settled(adopted(rows)).filter { it != before[it.id] }.forEach { task ->
                    db.execSQL(
                        "UPDATE `owned_tasks` SET `parentId` = ?, `dependenciesJson` = ?, `partOrderJson` = ?, " +
                            "`completed` = ?, `completedAtEpochMillis` = ? WHERE `id` = ?",
                        arrayOf<Any?>(
                            task.parentId, task.dependenciesJson, task.partOrderJson, if (task.completed) 1 else 0,
                            task.completedAtEpochMillis, task.id,
                        ),
                    )
                }
            }
        }

        /** v18 -> v19: the days a repeating task was done, and a routine's settings. */
        val MIGRATION_18_19: Migration = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `daysJson` TEXT NOT NULL DEFAULT '{}'")
                db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `routineJson` TEXT")
            }
        }

        /** Every step, oldest first; the upgrade tests open with this same list. */
        val MIGRATIONS = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6,
            MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11,
            MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14,
            MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17,
            MIGRATION_17_18, MIGRATION_18_19,
            MIGRATION_19_20)

        @Volatile
        private var instance: LifeOpsDatabase? = null

        /** Standard double-checked-locking singleton -- same pattern this
         * app already uses elsewhere for shared, expensive-to-create
         * resources (see e.g. `WidgetConfigStore.kt`'s
         * EncryptedSharedPreferences accessor), applied to Room's own
         * documented `Room.databaseBuilder(...)` construction. */
        fun getInstance(context: Context): LifeOpsDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    LifeOpsDatabase::class.java,
                    DATABASE_NAME,
                ).addMigrations(*MIGRATIONS)
                    .addCallback(FirstRun.databaseCallback(context.applicationContext))
                    .build().also { instance = it }
            }
        }
    }
}

/** [OwnedTaskEntity.tags] as its column holds them, one to a line. */
class TagConverter {
    @TypeConverter
    fun toText(tags: List<String>): String = encodeTags(tags).orEmpty()

    @TypeConverter
    fun fromText(text: String): List<String> = decodeTags(text)
}
