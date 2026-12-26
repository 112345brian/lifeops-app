package com.lifeops.briefing

/**
 * Base for shared tests that touch org.json. Android ships its own org.json,
 * which differs from the Maven artifact desktop uses, so these run on both: the
 * Android actual runs them under Robolectric to get the real Android classes.
 */
expect abstract class PlatformTest()
