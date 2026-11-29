package com.loki.agent.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

data class CalEvent(val id: Long, val title: String, val begin: Long, val allDay: Boolean)

/** Reads event instances from every calendar synced to the phone (Google Calendar etc). */
object CalendarReader {
    fun events(context: Context, from: Long, to: Long): List<CalEvent> {
        if (context.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            return emptyList()
        }
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, from)
            ContentUris.appendId(it, to)
        }.build()
        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS,
        )
        val selection = "${CalendarContract.Instances.VISIBLE} = 1"
        val out = mutableListOf<CalEvent>()
        try {
            context.contentResolver.query(uri, projection, selection, null, null)?.use { c ->
                while (c.moveToNext()) {
                    if (c.getInt(4) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                    val allDay = c.getInt(3) == 1
                    var begin = c.getLong(2)
                    if (allDay) {
                        // all-day events are stored at UTC midnight; move to local midnight of that date
                        val date = Instant.ofEpochMilli(begin).atZone(ZoneOffset.UTC).toLocalDate()
                        begin = date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                    }
                    out += CalEvent(c.getLong(0), c.getString(1) ?: "(no title)", begin, allDay)
                }
            }
        } catch (e: Exception) {
            // provider missing or permission revoked mid-way; treat as no events
        }
        return out.sortedBy { it.begin }
    }
}
