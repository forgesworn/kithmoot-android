package dev.forgesworn.kithmoot.ui.room

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.protocol.DisplayName
import dev.forgesworn.kithmoot.protocol.WeeklyMeeting
import dev.forgesworn.kithmoot.ui.share
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date

private val meetingTime = DateTimeFormatter.ofPattern("HH:mm")

@Composable
internal fun WeeklyMeetingEditor(
    roomName: String,
    create: suspend (WeeklyMeeting.Schedule) -> WeeklyMeeting.Invitation,
    canShare: () -> Boolean,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf(DisplayName.sanitise(roomName) ?: "Weekly meeting") }
    var date by remember { mutableStateOf(LocalDate.now()) }
    var time by remember { mutableStateOf(LocalTime.of(20, 0)) }
    var zone by remember { mutableStateOf(ZoneId.systemDefault().id) }
    var minutes by remember { mutableStateOf("60") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var created by remember { mutableStateOf<WeeklyMeeting.Invitation?>(null) }
    val result = created
    if (result != null) {
        WeeklyMeetingInvitationDialog(result, onDismiss, onShare = {
            if (canShare()) share(context, result.weeklyLink, "Send weekly meeting link")
            else onDismiss()
        })
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Schedule a weekly meeting") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it }, enabled = !busy, label = { Text("Meeting name") }, singleLine = true)
                TextButton(enabled = !busy, onClick = {
                    DatePickerDialog(context, { _, year, month, day -> date = LocalDate.of(year, month + 1, day) },
                        date.year, date.monthValue - 1, date.dayOfMonth).show()
                }) { Text("First date · $date") }
                TextButton(enabled = !busy, onClick = {
                    TimePickerDialog(context, { _, hour, minute -> time = LocalTime.of(hour, minute) },
                        time.hour, time.minute, DateFormat.is24HourFormat(context)).show()
                }) { Text("Meeting time · ${time.format(meetingTime)}") }
                OutlinedTextField(zone, { zone = it }, enabled = !busy, label = { Text("Time zone") },
                    singleLine = true, supportingText = { Text("For example, Europe/London") })
                OutlinedTextField(minutes, { minutes = it }, enabled = !busy, label = { Text("Duration in minutes") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
                error?.let { Text(it) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                error = null
                scope.launch {
                    try {
                        val duration = minutes.toIntOrNull() ?: throw IllegalArgumentException("Enter a duration in minutes.")
                        created = create(WeeklyMeeting.Schedule(DisplayName.sanitise(title).orEmpty(),
                            "${date}T${time.format(meetingTime)}", zone.trim(), duration))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: IllegalArgumentException) {
                        error = failure.message ?: "The weekly invitation could not be created."
                    } catch (_: Exception) {
                        error = "The weekly invitation could not be created. Check the room and try again."
                    } finally {
                        busy = false
                    }
                }
            }) { Text(if (busy) "Creating…" else "Create weekly link") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun WeeklyMeetingInvitationDialog(
    invitation: WeeklyMeeting.Invitation,
    onDismiss: () -> Unit,
    onJoin: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
) {
    val schedule = invitation.schedule
    val context = LocalContext.current
    val upcoming = remember(invitation) { schedule.upcoming(Instant.now()) }
    var includeLink by remember(invitation) { mutableStateOf(false) }
    var calendarError by remember(invitation) { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(schedule.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Next meeting in your time zone")
                Text("${DateFormat.getLongDateFormat(context).format(Date.from(upcoming))} · " +
                    DateFormat.getTimeFormat(context).format(Date.from(upcoming)))
                Text("Every week at ${schedule.first.substringAfter('T')} in ${schedule.zone}, for ${schedule.minutes} minutes.")
                Text("Include the private meeting link in the calendar")
                Switch(checked = includeLink, onCheckedChange = { includeLink = it })
                TextButton(onClick = {
                    try { context.startActivity(weeklyCalendarIntent(invitation, includeLink, Instant.now())) }
                    catch (_: ActivityNotFoundException) { calendarError = "No calendar app is available. Download a calendar file in your browser." }
                }) { Text("Add to calendar") }
                TextButton(onClick = {
                    try { context.startActivity(weeklyCalendarDownloadIntent(invitation)) }
                    catch (_: ActivityNotFoundException) { calendarError = "No browser is available to download the calendar file." }
                }) { Text("Download calendar file in browser") }
                calendarError?.let { Text(it) }
            }
        },
        confirmButton = {
            when {
                onJoin != null -> TextButton(onClick = onJoin) { Text("Join room") }
                onShare != null -> TextButton(onClick = onShare) { Text("Share weekly link") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

internal fun weeklyCalendarIntent(invitation: WeeklyMeeting.Invitation, includeLink: Boolean, now: Instant): Intent {
    val schedule = invitation.schedule
    val begin = schedule.upcoming(now)
    return Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.Events.TITLE, schedule.title)
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin.toEpochMilli())
        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, begin.plusSeconds(schedule.minutes * 60L).toEpochMilli())
        .putExtra(CalendarContract.Events.EVENT_TIMEZONE, schedule.zone)
        .putExtra(CalendarContract.Events.RRULE, "FREQ=WEEKLY")
        .apply { if (includeLink) putExtra(CalendarContract.Events.DESCRIPTION, invitation.weeklyLink) }
}

/** The browser generates the same local .ics file as KithMoot Web. */
internal fun weeklyCalendarDownloadIntent(invitation: WeeklyMeeting.Invitation): Intent {
    val download = Uri.parse(invitation.weeklyLink).buildUpon().path("/n/weekly-calendar.html").build()
    return Intent(Intent.ACTION_VIEW, download).addCategory(Intent.CATEGORY_BROWSABLE)
}
