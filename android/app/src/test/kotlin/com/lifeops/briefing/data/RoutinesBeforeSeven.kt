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
