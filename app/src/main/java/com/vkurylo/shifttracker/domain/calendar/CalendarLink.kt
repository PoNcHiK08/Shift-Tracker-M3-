package com.vkurylo.shifttracker.domain.calendar

import java.security.MessageDigest
import java.util.UUID

/**
 * How a shift remembers the phone calendar event it was imported from (calendar import): in its `externalUid`,
 * the field a .ics import keeps the event's UID in, so it reaches the cloud, the web app and backups as it is.
 *
 * - `gcal:<calendar key>:<event key>`: linked. Each import brings the event's day, times and job.
 * - `gcal-off:<calendar key>:<event key>`: detached. The user gave the shift another day, time or job by hand, or
 *   deleted it: the calendar no longer updates or deletes it, and the event is never imported again. A break, note or
 *   rate set by hand doesn't detach it: the calendar has none of these, and an import keeps them.
 *
 * Both keys are the same on every phone with the same Google calendar (see CalendarSource), so phones don't
 * double each other's imports. Anything else in `externalUid` (nothing, or a .ics UID) is not a calendar import's.
 */
object CalendarLink {
    const val LINKED = "gcal:"
    const val DETACHED = "gcal-off:"

    /** An event key longer than this is kept as its hash (the cloud limits the field's length). */
    private const val MAX_EVENT_KEY = 200

    data class Parsed(val calendarKey: String, val eventKey: String, val detached: Boolean)

    fun linked(calendarKey: String, eventKey: String): String = "$LINKED$calendarKey:${storedEventKey(eventKey)}"

    fun parse(externalUid: String?): Parsed? {
        if (externalUid == null) return null
        val (rest, detached) = when {
            externalUid.startsWith(LINKED) -> externalUid.removePrefix(LINKED) to false
            externalUid.startsWith(DETACHED) -> externalUid.removePrefix(DETACHED) to true
            else -> return null
        }
        val colon = rest.indexOf(':')
        if (colon <= 0 || colon == rest.lastIndex) return null
        return Parsed(rest.substring(0, colon), rest.substring(colon + 1), detached)
    }

    fun isLinked(externalUid: String?): Boolean = parse(externalUid)?.detached == false

    /** The same value detached; anything that isn't a linked calendar import stays as it is. */
    fun detach(externalUid: String?): String? =
        if (isLinked(externalUid)) DETACHED + externalUid!!.removePrefix(LINKED) else externalUid

    /**
     * Sync id of the shift an event becomes: derived from the event alone (not its times), so the same event
     * imported on two phones is one record, and a new time is an update of it.
     */
    fun syncId(calendarKey: String, eventKey: String): String =
        UUID.nameUUIDFromBytes("calendar-event:$calendarKey:${storedEventKey(eventKey)}".toByteArray(Charsets.UTF_8)).toString()

    /** The sync id for a shift's linked or detached [externalUid], or null for any other. */
    fun syncIdOf(externalUid: String?): String? = parse(externalUid)?.let { syncId(it.calendarKey, it.eventKey) }

    /** A short, stable key for [text] (hex of its SHA-256), e.g. a calendar's identity without the account's email. */
    fun hash(text: String, length: Int = 12): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(length)

    /** [eventKey] as a link stores it: as it is, or its hash when it is very long. Applying it twice changes nothing. */
    fun storedEventKey(eventKey: String): String =
        if (eventKey.length <= MAX_EVENT_KEY) eventKey else "h" + hash(eventKey, 40)
}
