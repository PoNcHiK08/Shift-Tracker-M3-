package com.vkurylo.shifttracker.data.calendar

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Why the last calendar import didn't run (null: it did). */
enum class CalendarImportProblem {
    /** READ_CALENDAR isn't granted (any more). */
    NO_PERMISSION,

    /** No calendar chosen, or the chosen one is no longer on the phone. */
    NO_CALENDAR,

    /** No default job chosen, or it was deleted. */
    NO_JOB,

    /** Anything else; [CalendarImportStatus.detail] says what. */
    FAILED,
}

/** What the last import that changed something did. */
data class CalendarImportChange(
    val at: Long,
    val added: Int = 0,
    val updated: Int = 0,
    val removed: Int = 0,
)

/** The last import run: when, and what stopped it, if anything. */
data class CalendarImportStatus(
    val at: Long,
    val problem: CalendarImportProblem? = null,
    val detail: String? = null,
    /** Events that can't be shifts (all-day, no time, over 24 hours). */
    val skipped: Int = 0,
    /** Events not synced with their account yet: imported once they are. */
    val waiting: Int = 0,
)

/** Calendar import's settings on this phone. */
data class CalendarImportSettings(
    val enabled: Boolean = false,
    /** CalendarContract.Calendars._ID on this phone. */
    val calendarId: Long? = null,
    /** The chosen calendar's name, shown also when it is gone. */
    val calendarName: String? = null,
    val defaultJobId: Long? = null,
    /** Extra names per job id, as typed ("Burger King, BK"); see JobMatcher. */
    val aliases: Map<Long, String> = emptyMap(),
    val lastRun: CalendarImportStatus? = null,
    val lastChange: CalendarImportChange? = null,
)

/**
 * Calendar import's settings and last results, in their own DataStore file (datastore/calendar_import.preferences_pb),
 * kept out of backups (res/xml/backup_rules.xml, data_extraction_rules.xml): the calendar and job are this phone's
 * row ids, and the installation id must not move to another phone (see CalendarKeys). The settings don't sync
 * either: each phone chooses whether, and from which of its calendars, it imports.
 */
@Singleton
class CalendarImportPreferences internal constructor(private val store: DataStore<Preferences>) {

    @Inject constructor(@ApplicationContext context: Context) :
        this(PreferenceDataStoreFactory.create { context.preferencesDataStoreFile(FILE) })

    val settings: Flow<CalendarImportSettings> = store.data.map { it.toSettings() }

    suspend fun current(): CalendarImportSettings = settings.first()

    suspend fun update(transform: (CalendarImportSettings) -> CalendarImportSettings) {
        store.edit { prefs -> prefs.write(transform(prefs.toSettings())) }
    }

    /** A random id of this installation, made once. */
    suspend fun installId(): String {
        store.data.first()[INSTALL_ID]?.let { return it }
        var id = ""
        store.edit { prefs -> id = prefs[INSTALL_ID] ?: UUID.randomUUID().toString().also { prefs[INSTALL_ID] = it } }
        return id
    }

    private fun Preferences.toSettings() = CalendarImportSettings(
        enabled = this[ENABLED] ?: false,
        calendarId = this[CALENDAR_ID],
        calendarName = this[CALENDAR_NAME],
        defaultJobId = this[DEFAULT_JOB_ID],
        aliases = this[ALIASES]?.let(::decodeAliases).orEmpty(),
        lastRun = this[RUN_AT]?.let { at ->
            CalendarImportStatus(
                at = at,
                problem = this[RUN_PROBLEM]?.let { name -> CalendarImportProblem.entries.firstOrNull { it.name == name } },
                detail = this[RUN_DETAIL],
                skipped = this[RUN_SKIPPED] ?: 0,
                waiting = this[RUN_WAITING] ?: 0,
            )
        },
        lastChange = this[CHANGE_AT]?.let { at ->
            CalendarImportChange(at, this[CHANGE_ADDED] ?: 0, this[CHANGE_UPDATED] ?: 0, this[CHANGE_REMOVED] ?: 0)
        },
    )

    private fun MutablePreferences.write(settings: CalendarImportSettings) {
        this[ENABLED] = settings.enabled
        set(CALENDAR_ID, settings.calendarId)
        set(CALENDAR_NAME, settings.calendarName)
        set(DEFAULT_JOB_ID, settings.defaultJobId)
        set(ALIASES, settings.aliases.filterValues { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.let(::encodeAliases))
        val run = settings.lastRun
        set(RUN_AT, run?.at)
        set(RUN_PROBLEM, run?.problem?.name)
        set(RUN_DETAIL, run?.detail)
        set(RUN_SKIPPED, run?.skipped)
        set(RUN_WAITING, run?.waiting)
        val change = settings.lastChange
        set(CHANGE_AT, change?.at)
        set(CHANGE_ADDED, change?.added)
        set(CHANGE_UPDATED, change?.updated)
        set(CHANGE_REMOVED, change?.removed)
    }

    private fun <T> MutablePreferences.set(key: Preferences.Key<T>, value: T?) {
        if (value == null) remove(key) else this[key] = value
    }

    companion object {
        /** datastore/calendar_import.preferences_pb: excluded in res/xml/backup_rules.xml and data_extraction_rules.xml. */
        const val FILE = "calendar_import"

        private val ENABLED = booleanPreferencesKey("enabled")
        private val CALENDAR_ID = longPreferencesKey("calendar_id")
        private val CALENDAR_NAME = stringPreferencesKey("calendar_name")
        private val DEFAULT_JOB_ID = longPreferencesKey("default_job_id")
        private val ALIASES = stringPreferencesKey("aliases")
        private val INSTALL_ID = stringPreferencesKey("install_id")
        private val RUN_AT = longPreferencesKey("run_at")
        private val RUN_PROBLEM = stringPreferencesKey("run_problem")
        private val RUN_DETAIL = stringPreferencesKey("run_detail")
        private val RUN_SKIPPED = intPreferencesKey("run_skipped")
        private val RUN_WAITING = intPreferencesKey("run_waiting")
        private val CHANGE_AT = longPreferencesKey("change_at")
        private val CHANGE_ADDED = intPreferencesKey("change_added")
        private val CHANGE_UPDATED = intPreferencesKey("change_updated")
        private val CHANGE_REMOVED = intPreferencesKey("change_removed")

        private fun encodeAliases(aliases: Map<Long, String>): String =
            Json.encodeToString(aliases.mapKeys { it.key.toString() })

        private fun decodeAliases(text: String): Map<Long, String> =
            runCatching { Json.decodeFromString<Map<String, String>>(text) }.getOrDefault(emptyMap())
                .mapNotNull { (key, value) -> key.toLongOrNull()?.let { it to value } }
                .toMap()
    }
}
