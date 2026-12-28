package com.lifeops.briefing.data

import android.database.sqlite.SQLiteDatabase

/** Puts `routines` back to what it was up to version 6, for migration tests. */
fun routinesBeforeSeven(db: SQLiteDatabase) {
    db.execSQL("DROP TABLE routines")
    db.execSQL(
        "CREATE TABLE routines (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `timesPerWindow` INTEGER NOT NULL, " +
            "`perDays` INTEGER NOT NULL, `anchor` TEXT NOT NULL, `onDue` TEXT NOT NULL, " +
            "`constraintsJson` TEXT, PRIMARY KEY(`id`))",
    )
}

/** Puts `routines` back to what it was in versions 7 to 10, without rows. */
fun routinesBeforeEleven(db: SQLiteDatabase) {
    routinesBeforeSeven(db)
    db.execSQL("ALTER TABLE `routines` ADD COLUMN `endsOn` TEXT")
    db.execSQL("ALTER TABLE `routines` ADD COLUMN `endAfter` INTEGER")
    db.execSQL("ALTER TABLE `routines` ADD COLUMN `endCountFrom` INTEGER")
}

/** Puts `owned_tasks` back to what it was in versions 6 and 7. */
fun ownedTasksBeforeEight(db: SQLiteDatabase) {
    db.execSQL("DROP TABLE owned_tasks")
    db.execSQL(
        "CREATE TABLE owned_tasks (`id` TEXT NOT NULL, `title` TEXT NOT NULL, " +
            "`estimatedDurationMillis` INTEGER NOT NULL, `completedDurationMillis` INTEGER NOT NULL, " +
            "`earliestStartEpochMillis` INTEGER NOT NULL, `deadlineEpochMillis` INTEGER, " +
            "`priority` INTEGER NOT NULL, `completed` INTEGER NOT NULL, `splittable` INTEGER NOT NULL, " +
            "`minimumBlockMillis` INTEGER NOT NULL, `dependenciesJson` TEXT NOT NULL, " +
            "`pinnedBlocksJson` TEXT NOT NULL, `recurrenceJson` TEXT, `sourceProvider` TEXT, " +
            "`sourceId` TEXT, `sourceJson` TEXT, `spentJson` TEXT NOT NULL DEFAULT '{}', " +
            "`partsJson` TEXT NOT NULL DEFAULT '{}', `kind` TEXT, " +
            "`estimateGuessed` INTEGER NOT NULL DEFAULT 0, `shape` TEXT, " +
            "`itemsJson` TEXT NOT NULL DEFAULT '{}', `claudeMillis` INTEGER NOT NULL DEFAULT 0, " +
            "`claudeWhy` TEXT, `sheet` TEXT, PRIMARY KEY(`id`))",
    )
}

/** The columns v8 added to `owned_tasks`, on top of [ownedTasksBeforeEight]. */
fun ownedTasksAtEight(db: SQLiteDatabase) {
    db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `listName` TEXT")
    db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `hoursSpec` TEXT")
    db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `wholeBlock` INTEGER NOT NULL DEFAULT 0")
    db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `dropIfMissed` INTEGER NOT NULL DEFAULT 0")
}
