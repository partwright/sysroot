package ink.partwright.sysroot

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.time.zone.ZoneOffsetTransition

/**
 * [zone] as a compiled zoneinfo file with no transitions, only [posixZone]'s rule in its footer
 * (docs/android.md): version 2 of RFC 8536, its first block repeated for 64-bit readers.
 */
internal fun zoneFile(zone: ZoneId, now: Instant = Instant.now()): ByteArray {
    val standard = zone.rules.getStandardOffset(now)
    val designation = name(standard).trim('<', '>').toByteArray() + 0
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).run {
        repeat(2) {
            write("TZif2".toByteArray())
            write(ByteArray(RESERVED))
            // No UT, standard or leap indicators and no transitions; one local time type.
            listOf(0, 0, 0, 0, 1, designation.size).forEach(::writeInt)
            writeInt(standard.totalSeconds)
            // Not daylight time; its designation starts at 0.
            write(ByteArray(2))
            write(designation)
        }
        write("\n${posixZone(zone, now)}\n".toByteArray())
    }
    return bytes.toByteArray()
}

/**
 * [zone] as a POSIX `TZ` rule: the offsets now and this year's daylight rule, so past years' history
 * is lost. Names are numeric, as `<+01>`: the letter abbreviations come from ICU on Android and vary
 * with locale.
 */
internal fun posixZone(zone: ZoneId, now: Instant = Instant.now()): String {
    val rules = zone.rules
    val standard = rules.getStandardOffset(now)
    val transitions = rules.transitionRules
    if (transitions.size != 2) return name(standard) + offset(standard)
    val year = now.atZone(zone).year
    val (start, end) = transitions.map { it.createTransition(year) }.partition { it.isGap }
    val into = start.singleOrNull() ?: return name(standard) + offset(standard)
    val out = end.single()
    val daylight = into.offsetAfter
    val daylightOffset = if (daylight.totalSeconds - standard.totalSeconds == HOUR) "" else offset(daylight)
    return name(standard) + offset(standard) + name(daylight) + daylightOffset + "," + rule(into) + "," + rule(out)
}

/** `<+0530>`: angle brackets let musl take a name with digits and signs. */
private fun name(offset: ZoneOffset): String {
    val seconds = offset.totalSeconds
    val sign = if (seconds < 0) "-" else "+"
    val hours = Math.abs(seconds) / HOUR
    val minutes = Math.abs(seconds) % HOUR / MINUTE
    return "<$sign" + "%02d".format(hours) + (if (minutes == 0) "" else "%02d".format(minutes)) + ">"
}

/** POSIX counts west of Greenwich as positive, the reverse of ISO. */
private fun offset(offset: ZoneOffset): String {
    val west = -offset.totalSeconds
    val sign = if (west < 0) "-" else ""
    return sign + clock(Math.abs(west))
}

/** `Mm.w.d/time` in the wall time before the change; week 5 is the month's last. */
private fun rule(transition: ZoneOffsetTransition): String {
    val before = transition.dateTimeBefore
    val date = before.toLocalDate()
    val last = date.plusWeeks(1).month != date.month
    val week = if (last) LAST_WEEK else (date.dayOfMonth - 1) / DAYS_IN_WEEK + 1
    val day = before.dayOfWeek.value % DAYS_IN_WEEK
    val time = before.toLocalTime().truncatedTo(ChronoUnit.SECONDS)
    val at = if (time == DEFAULT_TIME) "" else "/" + clock(time.toSecondOfDay())
    return "M${date.monthValue}.$week.$day$at"
}

/** `h[:mm[:ss]]`, the shortest that is exact. */
private fun clock(seconds: Int): String {
    val h = seconds / HOUR
    val m = seconds % HOUR / MINUTE
    val s = seconds % MINUTE
    return when {
        s != 0 -> "$h:%02d:%02d".format(m, s)
        m != 0 -> "$h:%02d".format(m)
        else -> "$h"
    }
}

/** Zero bytes after the version in a zoneinfo header. */
private const val RESERVED = 15

private const val MINUTE = 60
private const val HOUR = 3600
private const val DAYS_IN_WEEK = 7
private const val LAST_WEEK = 5
private val DEFAULT_TIME = LocalTime.of(2, 0)
