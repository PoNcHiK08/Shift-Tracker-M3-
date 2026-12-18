package com.vkurylo.shifttracker.data.calendar

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow

/** The phone's calendars as a test sets them: what is there, and whether the app may read it. */
class FakeCalendarSource(var calendars: List<DeviceCalendar>) : CalendarSource {
    var granted = true
    var occurrences = listOf<EventOccurrence>()
    var lastRange: Pair<Long, Long>? = null

    /** How many times a sync was asked for. */
    var syncRequests = 0

    /** What a sync brings to the phone, e.g. a calendar just made on the web. */
    var onSync: () -> Unit = {}

    /** A test emits here when the phone's calendars change. */
    val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 16)

    override fun hasPermission() = granted
    override suspend fun calendars() = if (granted) calendars else emptyList()
    override suspend fun requestSync(): Int {
        syncRequests++
        onSync()
        return 1
    }

    override fun calendarChanges(): Flow<Unit> = changes
    override suspend fun occurrences(calendarId: Long, fromMillis: Long, toMillis: Long): List<EventOccurrence> {
        if (!granted) throw SecurityException("no")
        lastRange = fromMillis to toMillis
        return occurrences
    }
}
