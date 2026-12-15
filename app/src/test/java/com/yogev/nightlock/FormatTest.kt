package com.yogev.nightlock

import com.yogev.nightlock.ui.Fmt
import org.junit.Assert.assertEquals
import org.junit.Test

class FormatTest {
    @Test fun hours() {
        assertEquals("Off", Fmt.hours(0))
        assertEquals("3 h", Fmt.hours(3))
        assertEquals("1 day", Fmt.hours(24))
        assertEquals("1 day 12 h", Fmt.hours(36))
        assertEquals("7 days", Fmt.hours(168))
    }
}
