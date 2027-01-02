package com.lifeops.briefing.views

import com.lifeops.briefing.sync.SyncTask
import java.time.Instant
import java.time.ZoneId

/** For tests of what shows views. It filters, groups and sorts nothing: every task is in one
 * group, and a status is what the test says, else from whether the task is finished. */
class FakeTaskViews(private val statuses: Map<String, Status> = emptyMap()) : TaskViews {
    override fun status(task: SyncTask, tasks: List<SyncTask>, now: Instant): Status =
        statuses[task.id] ?: if (task.completed) Status.DONE else Status.READY

    override fun apply(view: SavedView, tasks: List<SyncTask>, now: Instant, zone: ZoneId): List<TaskGroup> =
        if (tasks.isEmpty()) emptyList() else listOf(TaskGroup("", tasks))
}

class InMemorySavedViewStore : SavedViewStore {
    private val views = mutableMapOf<String, SavedView>()
    override fun all(): List<SavedView> = views.values.sortedWith(compareBy<SavedView> { it.name }.thenBy { it.id })
    override fun save(view: SavedView) { views[view.id] = view }
    override fun delete(id: String) { views.remove(id) }
}
