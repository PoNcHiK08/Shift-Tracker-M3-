package com.vkurylo.shifttracker.data.calendar

import android.Manifest
import android.accounts.Account
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.database.Cursor
import android.os.Bundle
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [CalendarSource] on the phone's calendar provider (CalendarContract): the calendars Google Calendar (or any
 * other calendar app) keeps on the phone. Only reads; nothing here asks Google, so no extra sign-in is needed.
 */
@Singleton
class AndroidCalendarSource internal constructor(
    private val resolver: ContentResolver,
    private val permission: () -> Boolean,
) : CalendarSource {

    @Inject constructor(@ApplicationContext context: Context) : this(
        context.contentResolver,
        { ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED },
    )

    override fun hasPermission(): Boolean = permission()

    override suspend fun calendars(): List<DeviceCalendar> = withContext(Dispatchers.IO) {
        if (!hasPermission()) return@withContext emptyList()
        val projection = arrayOf(
            Calendars._ID,
            Calendars.CALENDAR_DISPLAY_NAME,
            Calendars.ACCOUNT_NAME,
            Calendars.ACCOUNT_TYPE,
            Calendars.CALENDAR_COLOR,
            Calendars._SYNC_ID,
            Calendars.OWNER_ACCOUNT,
            Calendars.NAME,
        )
        // No selection: every calendar there is, visible or not, synced or not, whatever its account.
        resolver.query(Calendars.CONTENT_URI, projection, null, null, null).readAll { c ->
            val accountType = c.text(Calendars.ACCOUNT_TYPE).orEmpty()
            DeviceCalendar(
                id = c.getLong(c.getColumnIndexOrThrow(Calendars._ID)),
                name = c.text(Calendars.CALENDAR_DISPLAY_NAME) ?: c.text(Calendars.NAME).orEmpty(),
                accountName = c.text(Calendars.ACCOUNT_NAME).orEmpty(),
                accountType = accountType,
                color = c.int(Calendars.CALENDAR_COLOR) ?: 0,
                remoteId = if (accountType == ACCOUNT_TYPE_LOCAL) {
                    null
                } else {
                    listOf(Calendars._SYNC_ID, Calendars.OWNER_ACCOUNT, Calendars.NAME).firstNotNullOfOrNull { c.text(it)?.takeIf(String::isNotBlank) }
                },
            )
        }.sortedWith(compareBy({ it.accountName.lowercase() }, { it.name.lowercase() }, { it.id }))
    }

    override suspend fun requestSync(): Int = withContext(Dispatchers.IO) {
        if (!hasPermission()) return@withContext 0
        val accounts = resolver.query(Calendars.CONTENT_URI, arrayOf(Calendars.ACCOUNT_NAME, Calendars.ACCOUNT_TYPE), null, null, null)
            .readAll { c -> c.text(Calendars.ACCOUNT_NAME).orEmpty() to c.text(Calendars.ACCOUNT_TYPE).orEmpty() }
            .filter { (name, type) -> name.isNotBlank() && type.isNotBlank() && type != ACCOUNT_TYPE_LOCAL }
            .distinct()
        val extras = Bundle().apply {
            // Asked for by the user: now, whatever the phone's auto-sync setting and any back-off.
            putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
            putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
        }
        accounts.count { (name, type) ->
            // The system may refuse, or quietly skip, an account this app can't see; the list is read again either way.
            runCatching { ContentResolver.requestSync(Account(name, type), CalendarContract.AUTHORITY, extras) }.isSuccess
        }
    }

    override fun calendarChanges(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        // Without READ_CALENDAR the provider can't be watched (SecurityException): then nothing comes.
        val watching = hasPermission() && runCatching { resolver.registerContentObserver(Calendars.CONTENT_URI, true, observer) }.isSuccess
        awaitClose { if (watching) resolver.unregisterContentObserver(observer) }
    }.conflate()

    override suspend fun occurrences(calendarId: Long, fromMillis: Long, toMillis: Long): List<EventOccurrence> = withContext(Dispatchers.IO) {
        if (!hasPermission()) throw SecurityException("READ_CALENDAR not granted")
        val uri = Instances.CONTENT_URI.buildUpon().appendPath(fromMillis.toString()).appendPath(toMillis.toString()).build()
        val projection = arrayOf(Instances.EVENT_ID, Instances.BEGIN, Instances.END, Instances.TITLE, Instances.ALL_DAY, Instances.STATUS)
        val rows = resolver.query(uri, projection, "${Instances.CALENDAR_ID} = ?", arrayOf(calendarId.toString()), "${Instances.BEGIN} ASC")
            .readAll { c ->
                Row(
                    eventId = c.getLong(c.getColumnIndexOrThrow(Instances.EVENT_ID)),
                    begin = c.getLong(c.getColumnIndexOrThrow(Instances.BEGIN)),
                    end = c.getLong(c.getColumnIndexOrThrow(Instances.END)),
                    title = c.text(Instances.TITLE),
                    allDay = (c.int(Instances.ALL_DAY) ?: 0) != 0,
                    cancelled = c.int(Instances.STATUS) == Events.STATUS_CANCELED,
                )
            }
        val events = eventDetails(rows.map { it.eventId }.distinct())
        rows.map { row ->
            val event = events[row.eventId]
            EventOccurrence(
                eventId = row.eventId,
                remoteId = event?.remoteId,
                recurring = event?.recurring ?: false,
                title = row.title,
                beginMillis = row.begin,
                endMillis = row.end,
                allDay = row.allDay,
                // Without its details (not found), the event counts as waiting to sync, never as gone.
                gone = row.cancelled || event?.deleted == true,
            )
        }
    }

    private class Row(val eventId: Long, val begin: Long, val end: Long, val title: String?, val allDay: Boolean, val cancelled: Boolean)

    private class EventDetails(val remoteId: String?, val recurring: Boolean, val deleted: Boolean)

    /** Each event's remote id, whether it repeats and whether it is deleted (Instances doesn't have them all). */
    private fun eventDetails(ids: List<Long>): Map<Long, EventDetails> {
        val projection = arrayOf(Events._ID, Events._SYNC_ID, Events.RRULE, Events.RDATE, Events.DELETED)
        return ids.chunked(QUERY_CHUNK).flatMap { chunk ->
            val selection = "${Events._ID} IN (${chunk.joinToString(",") { "?" }})"
            resolver.query(Events.CONTENT_URI, projection, selection, chunk.map(Long::toString).toTypedArray(), null).readAll { c ->
                c.getLong(c.getColumnIndexOrThrow(Events._ID)) to EventDetails(
                    remoteId = c.text(Events._SYNC_ID)?.takeIf(String::isNotBlank),
                    recurring = !c.text(Events.RRULE).isNullOrBlank() || !c.text(Events.RDATE).isNullOrBlank(),
                    deleted = (c.int(Events.DELETED) ?: 0) != 0,
                )
            }
        }.toMap()
    }

    private fun <T> Cursor?.readAll(read: (Cursor) -> T): List<T> = this?.use { c ->
        buildList { while (c.moveToNext()) add(read(c)) }
    } ?: emptyList()

    private fun Cursor.text(column: String): String? = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let(::getString)

    private fun Cursor.int(column: String): Int? = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let(::getInt)

    private companion object {
        /** CalendarContract.ACCOUNT_TYPE_LOCAL: a calendar that lives only on this phone. */
        const val ACCOUNT_TYPE_LOCAL = "LOCAL"

        /** SQLite allows 999 arguments in a query. */
        const val QUERY_CHUNK = 500
    }
}
