package com.lifeops.briefing.data

import com.lifeops.briefing.toEntity
import com.lifeops.briefing.toSync
import java.time.ZoneId

fun nextInstance(task: OwnedTaskEntity, now: Long, zone: ZoneId = ZoneId.systemDefault()): OwnedTaskEntity? =
    nextInstance(task.toSync(), now, zone)?.toEntity()

fun isUntouchedSuccessor(previous: OwnedTaskEntity, successor: OwnedTaskEntity): Boolean =
    isUntouchedSuccessor(previous.toSync(), successor.toSync())
