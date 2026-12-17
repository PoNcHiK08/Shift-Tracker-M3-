package com.vkurylo.shifttracker.data.calendar

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/** Reading the phone's calendar provider: which columns, which rows, and what they become. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class AndroidCalendarSourceTest {

    /** A calendar provider with a few calendars, instances and events; it records what it was asked. */
    class FakeCalendarProvider : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = error("the app never writes to a calendar")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("the app never writes to a calendar")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
            error("the app never writes to a calendar")

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sortOrder: String?): Cursor {
            queries += "${uri.pathSegments.firstOrNull()}|$selection|${args?.joinToString(",")}"
            val rows: List<Map<String, Any?>> = when (uri.pathSegments.firstOrNull()) {
                "calendars" -> calendars
                "instances" -> {
                    val (from, to) = uri.pathSegments.takeLast(2).map(String::toLong)
                    instances.filter { it[Instances.CALENDAR_ID] == args!![0].toLong() && (it[Instances.BEGIN] as Long) < to && (it[Instances.END] as Long) > from }
                }
                "events" -> events.filter { (it[Events._ID] as Long).toString() in args.orEmpty() }
                else -> emptyList()
            }
            return MatrixCursor(projection).apply { rows.forEach { row -> addRow(projection!!.map { row[it] }) } }
        }
    }

    companion object {
        val queries = mutableListOf<String>()
        var calendars = listOf<Map<String, Any?>>()
        var instances = listOf<Map<String, Any?>>()
        var events = listOf<Map<String, Any?>>()
    }

    private var granted = true
    private lateinit var source: AndroidCalendarSource

    @Before
    fun setUp() {
        Robolectric.setupContentProvider(FakeCalendarProvider::class.java, CalendarContract.AUTHORITY)
        queries.clear()
        source = AndroidCalendarSource(ApplicationProvider.getApplicationContext<Context>().contentResolver) { granted }
        calendars = listOf(
            calendarRow(1, "Zmiany", "me@gmail.com", "com.google", syncId = "abc@group.calendar.google.com"),
            calendarRow(2, "Moje", "me@gmail.com", "com.google", syncId = null, owner = "me@gmail.com"),
            calendarRow(3, "Telefon", "Phone", CalendarContract.ACCOUNT_TYPE_LOCAL, syncId = null),
            calendarRow(4, "Arbeit", "work@example.com", "com.android.exchange", syncId = "AAMk"),
        )
        instances = listOf(
            instanceRow(10, 1, 1_000, 2_000, "BK"),
            instanceRow(11, 1, 3_000, 4_000, "Biuro"),
            instanceRow(12, 1, 5_000, 6_000, "Odwołana", status = Events.STATUS_CANCELED),
            instanceRow(13, 1, 7_000, 8_000, "Usunięta"),
            instanceRow(14, 1, 9_000, 10_000, "Nowa"),
            instanceRow(15, 1, 11_000, 12_000, "Bez szczegółów"),
            instanceRow(16, 1, 13_000, 14_000, "Cały dzień", allDay = 1),
            instanceRow(20, 2, 1_000, 2_000, "Inny kalendarz"),
            instanceRow(17, 1, 50_000, 60_000, "Później"),
        )
        events = listOf(
            eventRow(10, "evt10"),
            eventRow(11, "series11", rrule = "FREQ=WEEKLY"),
            eventRow(12, "evt12"),
            eventRow(13, "evt13", deleted = 1),
            eventRow(14, null),
            eventRow(16, "evt16"),
            eventRow(20, "evt20"),
            eventRow(17, "evt17"),
        )
    }

    private fun calendarRow(id: Long, name: String, account: String, type: String, syncId: String?, owner: String? = null) = mapOf(
        Calendars._ID to id,
        Calendars.CALENDAR_DISPLAY_NAME to name,
        Calendars.ACCOUNT_NAME to account,
        Calendars.ACCOUNT_TYPE to type,
        Calendars.CALENDAR_COLOR to 0xFF336699.toInt(),
        Calendars._SYNC_ID to syncId,
        Calendars.OWNER_ACCOUNT to owner,
        Calendars.NAME to null,
    )

    private fun instanceRow(eventId: Long, calendarId: Long, begin: Long, end: Long, title: String, status: Int = Events.STATUS_CONFIRMED, allDay: Int = 0) = mapOf(
        Instances.EVENT_ID to eventId,
        Instances.CALENDAR_ID to calendarId,
        Instances.BEGIN to begin,
        Instances.END to end,
        Instances.TITLE to title,
        Instances.ALL_DAY to allDay,
        Instances.STATUS to status,
    )

    private fun eventRow(id: Long, syncId: String?, rrule: String? = null, deleted: Int = 0) =
        mapOf(Events._ID to id, Events._SYNC_ID to syncId, Events.RRULE to rrule, Events.RDATE to null, Events.DELETED to deleted)

    @Test
    fun calendarsWithTheirIdentityAtTheirAccount() = runBlocking {
        val result = source.calendars()

        assertEquals(listOf("Moje", "Zmiany", "Telefon", "Arbeit"), result.map { it.name })
        val byName = result.associateBy { it.name }
        assertEquals("abc@group.calendar.google.com", byName.getValue("Zmiany").remoteId)
        // No sync id: the calendar's owner account is its id at Google.
        assertEquals("me@gmail.com", byName.getValue("Moje").remoteId)
        assertTrue(byName.getValue("Telefon").isLocal)
        assertEquals(0xFF336699.toInt(), byName.getValue("Zmiany").color)
    }

    @Test
    fun occurrencesOfOneCalendarInTheRangeWithTheirEventsDetails() = runBlocking {
        val result = source.occurrences(1, 0, 20_000).associateBy { it.eventId }

        assertEquals(setOf(10L, 11L, 12L, 13L, 14L, 15L, 16L), result.keys)
        assertEquals("evt10", result.getValue(10).remoteId)
        assertFalse(result.getValue(10).recurring)
        assertTrue(result.getValue(11).recurring)
        assertTrue("cancelled", result.getValue(12).gone)
        assertTrue("deleted, waiting to sync", result.getValue(13).gone)
        assertEquals(null, result.getValue(14).remoteId)
        // Not found among the events: waiting, never gone.
        assertFalse(result.getValue(15).gone)
        assertEquals(null, result.getValue(15).remoteId)
        assertTrue(result.getValue(16).allDay)
        assertEquals(1_000L to 2_000L, result.getValue(10).let { it.beginMillis to it.endMillis })
        assertEquals("BK", result.getValue(10).title)
        // One query for the occurrences of calendar 1, one for their events.
        assertEquals(listOf("instances|calendar_id = ?|1", "events|_id IN (?,?,?,?,?,?,?)|10,11,12,13,14,15,16"), queries)
    }

    @Test
    fun withoutPermissionNothingIsRead() = runBlocking {
        granted = false

        assertTrue(source.calendars().isEmpty())
        try {
            source.occurrences(1, 0, 20_000)
            fail("expected a SecurityException")
        } catch (_: SecurityException) {
        }
        assertTrue(queries.isEmpty())
    }
}
