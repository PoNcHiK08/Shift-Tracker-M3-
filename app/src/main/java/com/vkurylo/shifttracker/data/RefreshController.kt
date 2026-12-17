package com.vkurylo.shifttracker.data

import com.vkurylo.shifttracker.data.calendar.CalendarImportController
import com.vkurylo.shifttracker.data.sync.SyncController
import com.vkurylo.shifttracker.di.ApplicationScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pull-to-refresh (Calendar and Summary): a calendar import, then a cloud sync, each if the user turned it on.
 * Without either there is nothing to refresh, and the screens don't offer it.
 */
@Singleton
class RefreshController @Inject constructor(
    private val calendarImport: CalendarImportController,
    private val sync: SyncController,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    private val running = MutableStateFlow(false)

    val refreshing: StateFlow<Boolean> = running.asStateFlow()

    val available: Flow<Boolean> =
        combine(calendarImport.settings.map { it.enabled }, sync.status.map { it.enabled }) { calendar, cloud -> calendar || cloud }
            .distinctUntilChanged()

    fun refresh() {
        if (!running.compareAndSet(expect = false, update = true)) return
        scope.launch {
            try {
                calendarImport.runNow()
                sync.syncNow()
            } finally {
                running.value = false
            }
        }
    }
}
