package com.lifeops.briefing.data

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Events
import com.lifeops.briefing.calendar.CalEvent
import com.lifeops.briefing.scheduling.TimeSpan
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PhoneCalendarDeleteTest {
    private val context = RuntimeEnvironment.getApplication()

    class Fake : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            inserted += uri to values!!
            return uri
        }
        override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int { deleted += uri; return 1 }
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?): Int = error("not used")

        companion object {
            val inserted = mutableListOf<Pair<Uri, ContentValues>>()
            val deleted = mutableListOf<Uri>()
        }
    }

    @Before
    fun setUp() {
        Robolectric.setupContentProvider(Fake::class.java, CalendarContract.AUTHORITY)
        Fake.inserted.clear()
        Fake.deleted.clear()
    }

    private fun event(repeats: Boolean) = CalEvent(
        "7@1000", 1, "Lunch", TimeSpan(Instant.ofEpochMilli(1000), Instant.ofEpochMilli(2000)), editable = true,
        repeats = repeats,
    )

    @Test
    fun aSingleEventIsDeleted() {
        assertTrue(PhoneCalendar.delete(context, event(false)))
        assertEquals(listOf("7"), Fake.deleted.map { it.lastPathSegment })
        assertTrue(Fake.inserted.isEmpty())
    }

    @Test
    fun oneOccurrenceOfARepeatIsCancelledAndTheSeriesStays() {
        assertTrue(PhoneCalendar.delete(context, event(true)))
        assertTrue(Fake.deleted.isEmpty())
        val (uri, values) = Fake.inserted.single()
        assertEquals("7", uri.lastPathSegment)
        assertEquals(1000L, values.getAsLong(Events.ORIGINAL_INSTANCE_TIME))
        assertEquals(Events.STATUS_CANCELED, values.getAsInteger(Events.STATUS))
    }
}
