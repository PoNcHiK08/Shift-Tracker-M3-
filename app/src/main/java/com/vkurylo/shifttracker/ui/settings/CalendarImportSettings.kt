package com.vkurylo.shifttracker.ui.settings

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.EventRepeat
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.WorkOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkurylo.shifttracker.R
import com.vkurylo.shifttracker.data.calendar.DeviceCalendar
import com.vkurylo.shifttracker.domain.model.Job
import com.vkurylo.shifttracker.ui.components.JobAvatar
import com.vkurylo.shifttracker.ui.components.SectionHeader

const val CALENDAR_IMPORT_SWITCH = "calendarImportSwitch"
const val CALENDAR_IMPORT_CALENDAR = "calendarImportCalendar"
const val CALENDAR_IMPORT_JOB = "calendarImportJob"
const val CALENDAR_IMPORT_NAMES = "calendarImportNames"
const val CALENDAR_IMPORT_NOW = "calendarImportNow"
const val CALENDAR_IMPORT_STATUS = "calendarImportStatus"
const val CALENDAR_IMPORT_GRANT = "calendarImportGrant"
const val CALENDAR_IMPORT_OPTION = "calendarImportOption:"
const val CALENDAR_IMPORT_REFRESH = "calendarImportRefresh"
const val CALENDAR_IMPORT_NAME_FIELD = "calendarImportNameField:"

/**
 * Settings → Calendar import: a switch (READ_CALENDAR is asked for only here, when it is turned on), then the
 * calendar, the default job, the jobs' names in the calendar and the last import.
 */
@Composable
fun CalendarImportSettings(viewModel: CalendarImportViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Denied with "don't ask again": the system no longer shows the question, only the app's settings can grant it.
    var deniedForGood by rememberSaveable { mutableStateOf(false) }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            deniedForGood = false
            viewModel.enable()
        } else {
            viewModel.checkPermission()
            val activity = context.findActivity()
            deniedForGood = activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.READ_CALENDAR)
        }
    }
    LifecycleResumeEffect(viewModel) {
        viewModel.checkPermission()
        onPauseOrDispose {}
    }
    fun grant() {
        if (deniedForGood) {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } else {
            askPermission.launch(Manifest.permission.READ_CALENDAR)
        }
    }

    val enabled = state.enabled
    // Until the settings and jobs are loaded the switch waits: it is not known yet whether it is on, or there are jobs.
    val loaded = !state.loading
    val canTurnOn = state.jobs.isNotEmpty()
    val switchEnabled = loaded && (enabled || canTurnOn)
    val count = if (enabled) 5 else 1
    Column {
        SectionHeader(stringResource(R.string.section_calendar_import))
        SettingsRow(
            index = 0,
            count = count,
            onClick = {
                when {
                    enabled -> viewModel.disable()
                    state.hasPermission -> viewModel.enable()
                    else -> grant()
                }
            },
            checked = enabled,
            enabled = switchEnabled,
        ) {
            ListItem(
                modifier = it.testTag(CALENDAR_IMPORT_SWITCH),
                colors = TransparentListItem,
                leadingContent = { Icon(Icons.Filled.EventRepeat, contentDescription = null) },
                headlineContent = { Text(stringResource(R.string.calendar_import)) },
                supportingContent = {
                    Column(Modifier.testTag(CALENDAR_IMPORT_STATUS)) {
                        when {
                            !enabled && loaded && !canTurnOn -> Text(stringResource(R.string.calendar_import_no_jobs))
                            !enabled -> Text(stringResource(R.string.calendar_import_summary))
                            else -> state.describe().forEach { line -> Text(line.text(context)) }
                        }
                        if (enabled && !state.hasPermission) {
                            TextButton(onClick = ::grant, modifier = Modifier.testTag(CALENDAR_IMPORT_GRANT)) {
                                Text(stringResource(if (deniedForGood) R.string.calendar_import_open_settings else R.string.calendar_import_grant))
                            }
                        }
                    }
                },
                trailingContent = { Switch(checked = enabled, onCheckedChange = null, enabled = switchEnabled) },
            )
        }
        if (enabled) {
            val calendarName = state.settings.calendarName
            SettingsRow(index = 1, count = count, onClick = viewModel::openCalendars, enabled = state.hasPermission) {
                ListItem(
                    modifier = it.testTag(CALENDAR_IMPORT_CALENDAR),
                    colors = TransparentListItem,
                    leadingContent = { CalendarDot(state.calendars?.firstOrNull { c -> c.id == state.settings.calendarId }?.color) },
                    headlineContent = { Text(stringResource(R.string.calendar_import_calendar)) },
                    supportingContent = { Text(calendarName ?: stringResource(R.string.calendar_import_choose_calendar)) },
                    trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) },
                )
            }
            val job = state.defaultJob
            SettingsRow(index = 2, count = count, onClick = viewModel::openJobs) {
                ListItem(
                    modifier = it.testTag(CALENDAR_IMPORT_JOB),
                    colors = TransparentListItem,
                    leadingContent = {
                        if (job != null) JobAvatar(job, size = 24.dp) else Icon(Icons.Filled.WorkOutline, contentDescription = null)
                    },
                    headlineContent = { Text(stringResource(R.string.calendar_import_default_job)) },
                    supportingContent = {
                        Text(
                            if (job != null) {
                                stringResource(R.string.calendar_import_default_job_summary, job.name)
                            } else {
                                stringResource(R.string.calendar_import_choose_job)
                            },
                        )
                    },
                    trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) },
                )
            }
            SettingsRow(index = 3, count = count, onClick = viewModel::openNames) {
                ListItem(
                    modifier = it.testTag(CALENDAR_IMPORT_NAMES),
                    colors = TransparentListItem,
                    leadingContent = { Icon(Icons.AutoMirrored.Filled.Label, contentDescription = null) },
                    headlineContent = { Text(stringResource(R.string.calendar_import_names)) },
                    supportingContent = { Text(stringResource(R.string.calendar_import_names_summary)) },
                    trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) },
                )
            }
            SettingsRow(index = 4, count = count, onClick = viewModel::importNow, enabled = !state.running && state.hasPermission) {
                ListItem(
                    modifier = it.testTag(CALENDAR_IMPORT_NOW),
                    colors = TransparentListItem,
                    leadingContent = { Icon(Icons.Filled.Sync, contentDescription = null) },
                    headlineContent = { Text(stringResource(R.string.calendar_import_now)) },
                    supportingContent = { Text(stringResource(R.string.calendar_import_now_summary)) },
                    trailingContent = { if (state.running) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) },
                )
            }
        }
    }

    when (state.dialog) {
        CalendarImportDialog.CALENDAR -> CalendarPicker(
            calendars = state.calendars,
            selected = state.settings.calendarId,
            refreshing = state.refreshing,
            onRefresh = viewModel::refreshCalendars,
            onPick = viewModel::pickCalendar,
            onDismiss = viewModel::closeDialog,
        )
        CalendarImportDialog.JOB -> JobPicker(
            jobs = state.jobs,
            selected = state.settings.defaultJobId,
            onPick = viewModel::pickDefaultJob,
            onDismiss = viewModel::closeDialog,
        )
        CalendarImportDialog.NAMES -> JobNamesDialog(
            jobs = state.jobs,
            aliases = state.settings.aliases,
            onSave = viewModel::saveNames,
            onDismiss = viewModel::closeDialog,
        )
        null -> Unit
    }
}

@Composable
private fun CalendarDot(color: Int?) {
    Box(
        Modifier
            .size(24.dp)
            .padding(4.dp)
            .clip(CircleShape)
            .background(if (color != null) Color(color) else MaterialTheme.colorScheme.outlineVariant),
    )
}

/**
 * The phone's calendars to import from. A calendar just made elsewhere (on the web) is on the phone only once Google
 * Calendar has synced it: the list follows the phone's calendars while it is open, and its refresh button asks for
 * that sync now.
 */
@Composable
private fun CalendarPicker(
    calendars: List<DeviceCalendar>?,
    selected: Long?,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onPick: (DeviceCalendar) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.calendar_import_choose_calendar), Modifier.weight(1f))
                IconButton(onClick = onRefresh, enabled = !refreshing, modifier = Modifier.testTag(CALENDAR_IMPORT_REFRESH)) {
                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.calendar_import_refresh_calendars))
                }
            }
        },
        text = {
            Column {
                Box(Modifier.weight(1f, fill = false)) {
                    when {
                        calendars == null -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        calendars.isEmpty() -> Text(stringResource(R.string.calendar_import_no_calendars))
                        else -> LazyColumn(Modifier.selectableGroup()) {
                            items(calendars, key = { it.id }) { calendar ->
                                Option(
                                    selected = calendar.id == selected,
                                    onClick = { onPick(calendar) },
                                    tag = CALENDAR_IMPORT_OPTION + calendar.name,
                                    leading = { CalendarDot(calendar.color) },
                                    title = calendar.name,
                                    subtitle = calendar.accountName.takeIf { it.isNotBlank() && it != calendar.name },
                                )
                            }
                        }
                    }
                }
                Text(
                    stringResource(R.string.calendar_import_calendar_sync_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun JobPicker(jobs: List<Job>, selected: Long?, onPick: (Job) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.calendar_import_choose_job)) },
        text = {
            Column {
                Text(stringResource(R.string.calendar_import_default_job_hint), style = MaterialTheme.typography.bodyMedium)
                LazyColumn(Modifier.selectableGroup().padding(top = 8.dp)) {
                    items(jobs, key = { it.id }) { job ->
                        Option(
                            selected = job.id == selected,
                            onClick = { onPick(job) },
                            tag = CALENDAR_IMPORT_OPTION + job.name,
                            leading = { JobAvatar(job, size = 24.dp) },
                            title = job.name,
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Option(selected: Boolean, onClick: () -> Unit, tag: String, leading: @Composable () -> Unit, title: String, subtitle: String? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .testTag(tag)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        leading()
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The extra names each job has in the calendar, e.g. "Burger King, BK". The job's own name always counts. */
@Composable
private fun JobNamesDialog(jobs: List<Job>, aliases: Map<Long, String>, onSave: (Map<Long, String>) -> Unit, onDismiss: () -> Unit) {
    val values = remember(jobs, aliases) { mutableStateMapOf<Long, String>().apply { jobs.forEach { put(it.id, aliases[it.id].orEmpty()) } } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.calendar_import_names)) },
        text = {
            Column {
                Text(stringResource(R.string.calendar_import_names_hint), style = MaterialTheme.typography.bodyMedium)
                LazyColumn(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(jobs, key = { it.id }) { job ->
                        OutlinedTextField(
                            value = values[job.id].orEmpty(),
                            onValueChange = { text -> values[job.id] = text.take(MAX_NAMES_LENGTH) },
                            label = { Text(job.name) },
                            placeholder = { Text(stringResource(R.string.calendar_import_names_placeholder)) },
                            leadingIcon = { JobAvatar(job, size = 24.dp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag(CALENDAR_IMPORT_NAME_FIELD + job.name),
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(values.toMap()) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

private const val MAX_NAMES_LENGTH = 500
