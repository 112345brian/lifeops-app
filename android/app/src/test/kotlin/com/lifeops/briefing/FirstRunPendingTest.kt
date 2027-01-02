package com.lifeops.briefing

import com.lifeops.briefing.data.LifeOpsDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Issue 13: the database's file is there before the callback that asks for setup has run. */
@RunWith(RobolectricTestRunner::class)
class FirstRunPendingTest {
    private val context = RuntimeEnvironment.getApplication()

    @Before
    fun newInstall() {
        closeDatabase()
        context.deleteDatabase(LifeOpsDatabase.DATABASE_NAME)
        context.getSharedPreferences("first_run", 0).edit().clear().commit()
    }

    @After
    fun closeDatabase() {
        LifeOpsDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.let { field ->
            (field.get(null) as LifeOpsDatabase?)?.close()
            field.set(null, null)
        }
    }

    /** An empty file: opened by something else, not yet made. */
    private fun emptyFile() = context.getDatabasePath(LifeOpsDatabase.DATABASE_NAME).run {
        parentFile!!.mkdirs()
        createNewFile()
    }

    @Test
    fun `a file not yet made does not skip setup`() {
        emptyFile()
        assertNull(FirstRun.known(context))
        assertEquals(true, FirstRun.pending(context))
        assertEquals(true, FirstRun.known(context))
    }

    @Test
    fun `once answered it is known without opening`() {
        FirstRun.pending(context)
        FirstRun.done(context)
        closeDatabase()
        assertEquals(false, FirstRun.known(context))
    }

    @Test
    fun `an existing install is asked nothing, and that is saved`() {
        FirstRun.pending(context)
        context.getSharedPreferences("first_run", 0).edit().clear().commit()
        assertNull(FirstRun.known(context))
        assertEquals(false, FirstRun.pending(context))
        assertEquals(false, FirstRun.known(context))
        assertEquals(true, FirstRun.wantsTasks(context))
    }
}
