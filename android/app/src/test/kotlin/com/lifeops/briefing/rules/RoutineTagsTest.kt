package com.lifeops.briefing.rules

import com.lifeops.briefing.ui.tagsOf
import com.lifeops.briefing.ui.withTags
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoutineTagsTest {
    @Test fun `tags are added beside the other constraints and read back`() {
        val json = withTags("""{"floor":3}""", " #chore, home chore ")
        assertEquals("chore, home", tagsOf(json))
        assertEquals(3, JSONObject(json).getInt("floor"))
    }

    @Test fun `no tags leaves nothing behind, and unreadable text is left alone`() {
        assertEquals("", withTags("", "  "))
        assertEquals("", withTags("""{"tags":["a"]}""", ""))
        assertEquals("{oops", withTags("{oops", "chore"))
        assertEquals("", tagsOf("{oops"))
    }
}
