package com.vkurylo.shifttracker.data.calendar

/** The phone's calendars as a test sets them: what is there, and whether the app may read it. */
class FakeCalendarSource(var calendars: List<DeviceCalendar>) : CalendarSource {
    var granted = true
    var occurrences = listOf<EventOccurrence>()
    var lastRange: Pair<Long, Long>? = null
    override fun hasPermission() = granted
    override suspend fun calendars() = if (granted) calendars else emptyList()
    override suspend fun occurrences(calendarId: Long, fromMillis: Long, toMillis: Long): List<EventOccurrence> {
        if (!granted) throw SecurityException("no")
        lastRange = fromMillis to toMillis
        return occurrences
    }
}
