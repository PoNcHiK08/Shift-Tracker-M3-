package com.vkurylo.shifttracker.data.calendar

import com.vkurylo.shifttracker.domain.calendar.CalendarInstance
import com.vkurylo.shifttracker.domain.calendar.CalendarLink
import kotlinx.coroutines.flow.Flow

/** A calendar on the phone (CalendarContract.Calendars). */
data class DeviceCalendar(
    val id: Long,
    val name: String,
    val accountName: String,
    val accountType: String,
    /** ARGB. */
    val color: Int,
    /**
     * The calendar's identity at its provider (Google: the calendar's id), the same on every phone with the account;
     * null for a calendar that lives only on this phone.
     */
    val remoteId: String?,
) {
    val isLocal: Boolean get() = remoteId == null
}

/** One occurrence of an event as the calendar provider has it (CalendarContract.Instances and Events). */
data class EventOccurrence(
    /** The event's row on this phone (CalendarContract.Events._ID). */
    val eventId: Long,
    /** The event's id at its provider (Events._SYNC_ID; Google: the event's id), null until it has synced. */
    val remoteId: String?,
    /** The event repeats (RRULE or RDATE): each occurrence is a shift of its own. */
    val recurring: Boolean,
    val title: String?,
    val beginMillis: Long,
    val endMillis: Long,
    val allDay: Boolean,
    /** Cancelled, or deleted on the phone and waiting to sync. */
    val gone: Boolean = false,
)

/**
 * The phone's calendars, read-only (READ_CALENDAR). Nothing is ever written to a calendar.
 */
interface CalendarSource {
    fun hasPermission(): Boolean

    /**
     * The phone's calendars, or an empty list without permission. Read afresh on every call, all of them: hidden ones
     * and ones whose events don't sync too, of every account type.
     */
    suspend fun calendars(): List<DeviceCalendar>

    /**
     * Asks the phone to sync the calendars of each account that has one here (for a Google account, Google Calendar's
     * sync), so that a calendar just made elsewhere comes down to the phone; returns how many accounts were asked.
     * The sync runs later, in the background, and the system may skip it: [calendarChanges] tells when it lands.
     */
    suspend fun requestSync(): Int

    /** Emits each time the phone's calendars change (a sync added, renamed or removed one), while it is collected. */
    fun calendarChanges(): Flow<Unit>

    /** The occurrences in calendar [calendarId] that overlap [fromMillis, toMillis). Throws SecurityException without permission. */
    suspend fun occurrences(calendarId: Long, fromMillis: Long, toMillis: Long): List<EventOccurrence>
}

/**
 * The keys a link stores (see CalendarLink), chosen so that every phone with the same Google calendar gets the same
 * ones: a calendar's local row id and an event's local row id differ from phone to phone.
 *
 * - Calendar: a hash of its account and remote id (no email in the clear). A calendar only on this phone: a hash of
 *   this installation's id and its row id, so another phone's never matches it.
 * - Event: its remote id; for a repeating event, plus the occurrence's start. Until an event has synced (no remote
 *   id yet) it is left for a later import, so its key never changes under it. In a calendar only on this phone: its
 *   row id.
 */
object CalendarKeys {

    fun calendarKey(calendar: DeviceCalendar, installId: String): String =
        if (calendar.isLocal) {
            CalendarLink.hash("local|$installId|${calendar.id}")
        } else {
            CalendarLink.hash("${calendar.accountType}|${calendar.accountName}|${calendar.remoteId}")
        }

    /** The event's key, or null while it can't have one yet (not synced). */
    fun eventKey(calendar: DeviceCalendar, occurrence: EventOccurrence): String? {
        val base = if (calendar.isLocal) "e${occurrence.eventId}" else occurrence.remoteId?.takeIf { it.isNotBlank() } ?: return null
        return if (occurrence.recurring) "$base@${occurrence.beginMillis}" else base
    }

    /**
     * The occurrences that can be shifts, as the import planner takes them; and how many are waiting to sync. While
     * any is waiting, an import removes nothing: a shift whose event merely has no key yet must not go.
     */
    fun instances(calendar: DeviceCalendar, occurrences: List<EventOccurrence>): Pair<List<CalendarInstance>, Int> {
        var waiting = 0
        val instances = occurrences.filter { !it.gone }.mapNotNull { occurrence ->
            val key = eventKey(calendar, occurrence)
            if (key == null) {
                waiting++
                null
            } else {
                CalendarInstance(key, occurrence.title, occurrence.beginMillis, occurrence.endMillis, occurrence.allDay)
            }
        }
        return instances to waiting
    }
}
