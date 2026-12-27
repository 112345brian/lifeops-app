package com.lifeops.briefing

import android.content.Context
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.rules.RuledRoutines
import java.time.LocalDateTime

/** The nudges this tick computes itself: social, meal, then the rule script's. */
internal suspend fun computedNudges(db: LifeOpsDatabase, now: LocalDateTime, rules: RuledRoutines?): List<String> {
    val silenced = rules?.silenced.orEmpty()
    return buildList {
        addAll(computeSocialNudges(db, now, silenced))
        computeMealNudge(db, now)?.takeUnless { "meal" in silenced }?.let { add(it) }
        addAll(rules?.nudges.orEmpty())
    }
}

/**
 * Every nudge as of [now]. Worked out afresh, so a routine logged on screen goes
 * quiet at once instead of at the next tick.
 */
internal suspend fun currentNudges(context: Context, db: LifeOpsDatabase, rules: RuledRoutines, now: LocalDateTime): List<String> =
    (computedNudges(db, now, rules) + StickyNudges.active(context, now.toLocalDate())).distinct()
