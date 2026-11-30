package com.example.data

import com.example.model.Tontine
import com.example.model.TontineCycle
import com.example.model.TontineFrequency
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object TontineDateHelper {

    private val frenchMonths = mapOf(
        "janv" to Calendar.JANUARY, "jan" to Calendar.JANUARY, "janvier" to Calendar.JANUARY,
        "fevr" to Calendar.FEBRUARY, "févr" to Calendar.FEBRUARY, "feb" to Calendar.FEBRUARY, "fevrier" to Calendar.FEBRUARY, "février" to Calendar.FEBRUARY, "fev" to Calendar.FEBRUARY,
        "mars" to Calendar.MARCH, "mar" to Calendar.MARCH,
        "avr" to Calendar.APRIL, "avril" to Calendar.APRIL, "apr" to Calendar.APRIL,
        "mai" to Calendar.MAY, "may" to Calendar.MAY,
        "juin" to Calendar.JUNE, "jun" to Calendar.JUNE,
        "juil" to Calendar.JULY, "jul" to Calendar.JULY, "juillet" to Calendar.JULY,
        "aout" to Calendar.AUGUST, "août" to Calendar.AUGUST, "aug" to Calendar.AUGUST,
        "sept" to Calendar.SEPTEMBER, "sep" to Calendar.SEPTEMBER, "septembre" to Calendar.SEPTEMBER,
        "oct" to Calendar.OCTOBER, "octobre" to Calendar.OCTOBER,
        "nov" to Calendar.NOVEMBER, "novembre" to Calendar.NOVEMBER,
        "dec" to Calendar.DECEMBER, "déc" to Calendar.DECEMBER, "decembre" to Calendar.DECEMBER, "décembre" to Calendar.DECEMBER
    )

    fun formatTontineDate(millis: Long): String {
        val formatter = SimpleDateFormat("dd MMM yyyy", Locale.FRENCH)
        return formatter.format(Date(millis))
    }

    fun startOfDayMillis(millis: Long): Long {
        return Calendar.getInstance().apply {
            timeInMillis = millis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    fun parseTontineDate(
        dateStr: String?,
        referenceMillis: Long = System.currentTimeMillis()
    ): Calendar? {
        val raw = dateStr?.trim()?.lowercase(Locale.FRENCH) ?: return null
        if (raw.isBlank() || raw == "immédiat" || raw == "immediat") return null

        // Format "05 du mois" or "25 du mois"
        val dayOfMonthMatch = Regex("""^(\d{1,2})\s+du\s+mois$""").find(raw)
        if (dayOfMonthMatch != null) {
            val day = dayOfMonthMatch.groupValues[1].toIntOrNull() ?: return null
            val cal = Calendar.getInstance().apply {
                timeInMillis = startOfDayMillis(referenceMillis)
                val maxDay = getActualMaximum(Calendar.DAY_OF_MONTH)
                set(Calendar.DAY_OF_MONTH, day.coerceIn(1, maxDay))
            }
            return cal
        }

        // Format "dd MMM yyyy" (with or without trailing dot like "30 nov. 2026" or "01 Oct 2026")
        val textDateMatch = Regex("""^(\d{1,2})\s+([a-zàâçéèêëîïôûùüÿ.]+)\s+(\d{4})$""").find(raw)
        if (textDateMatch != null) {
            val day = textDateMatch.groupValues[1].toIntOrNull() ?: return null
            val monthToken = textDateMatch.groupValues[2].replace(".", "")
            val year = textDateMatch.groupValues[3].toIntOrNull() ?: return null
            val month = frenchMonths[monthToken]
            if (month != null) {
                return Calendar.getInstance().apply {
                    clear()
                    set(Calendar.YEAR, year)
                    set(Calendar.MONTH, month)
                    val maxDay = getActualMaximum(Calendar.DAY_OF_MONTH)
                    set(Calendar.DAY_OF_MONTH, day.coerceIn(1, maxDay))
                }
            }
        }

        // Format "dd/MM/yyyy" or "dd-MM-yyyy"
        val numericMatch = Regex("""^(\d{1,2})[/-](\d{1,2})[/-](\d{4})$""").find(raw)
        if (numericMatch != null) {
            val day = numericMatch.groupValues[1].toIntOrNull() ?: return null
            val month = (numericMatch.groupValues[2].toIntOrNull() ?: return null) - 1
            val year = numericMatch.groupValues[3].toIntOrNull() ?: return null
            if (month in 0..11) {
                return Calendar.getInstance().apply {
                    clear()
                    set(Calendar.YEAR, year)
                    set(Calendar.MONTH, month)
                    val maxDay = getActualMaximum(Calendar.DAY_OF_MONTH)
                    set(Calendar.DAY_OF_MONTH, day.coerceIn(1, maxDay))
                }
            }
        }

        // Format "yyyy-MM-dd"
        val isoMatch = Regex("""^(\d{4})-(\d{1,2})-(\d{1,2})$""").find(raw)
        if (isoMatch != null) {
            val year = isoMatch.groupValues[1].toIntOrNull() ?: return null
            val month = (isoMatch.groupValues[2].toIntOrNull() ?: return null) - 1
            val day = isoMatch.groupValues[3].toIntOrNull() ?: return null
            if (month in 0..11) {
                return Calendar.getInstance().apply {
                    clear()
                    set(Calendar.YEAR, year)
                    set(Calendar.MONTH, month)
                    val maxDay = getActualMaximum(Calendar.DAY_OF_MONTH)
                    set(Calendar.DAY_OF_MONTH, day.coerceIn(1, maxDay))
                }
            }
        }

        // Fallback via SimpleDateFormat
        val patterns = listOf("dd MMM yyyy", "d MMM yyyy", "dd/MM/yyyy")
        for (pattern in patterns) {
            for (locale in listOf(Locale.FRENCH, Locale.ENGLISH)) {
                try {
                    val sdf = SimpleDateFormat(pattern, locale)
                    sdf.isLenient = false
                    val parsed = sdf.parse(dateStr.trim())
                    if (parsed != null) {
                        return Calendar.getInstance().apply {
                            timeInMillis = startOfDayMillis(parsed.time)
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }

        return null
    }

    fun daysBetweenCalendarDays(fromMillis: Long, toMillis: Long): Long {
        val fromStart = startOfDayMillis(fromMillis)
        val toStart = startOfDayMillis(toMillis)
        return (toStart - fromStart) / 86_400_000L
    }

    fun advanceDate(
        baseDateStr: String?,
        frequency: TontineFrequency,
        fallbackMillis: Long = System.currentTimeMillis()
    ): String {
        val baseCal = parseTontineDate(baseDateStr, fallbackMillis) ?: Calendar.getInstance().apply {
            timeInMillis = startOfDayMillis(fallbackMillis)
        }
        when (frequency) {
            TontineFrequency.DAILY -> baseCal.add(Calendar.DAY_OF_MONTH, 1)
            TontineFrequency.WEEKLY -> baseCal.add(Calendar.DAY_OF_MONTH, 7)
            TontineFrequency.BIWEEKLY -> baseCal.add(Calendar.DAY_OF_MONTH, 14)
            TontineFrequency.MONTHLY -> baseCal.add(Calendar.MONTH, 1)
        }
        return formatTontineDate(baseCal.timeInMillis)
    }

    fun resolveTurnDateString(tontine: Tontine, activeCycle: TontineCycle?): String {
        val cycleDue = activeCycle?.dueDate?.trim().orEmpty()
        if (cycleDue.isNotBlank() && !cycleDue.equals("Immédiat", ignoreCase = true)) {
            return cycleDue
        }
        val nextStart = tontine.nextTurnStartDate?.trim().orEmpty()
        if (nextStart.isNotBlank() && !nextStart.equals("Immédiat", ignoreCase = true)) {
            return nextStart
        }
        return tontine.endDate.ifBlank { tontine.startDate }
    }

    fun isWithinContributionInterval(
        todayMillis: Long,
        startDateStr: String?,
        dueDateStr: String?
    ): Boolean {
        val today = startOfDayMillis(todayMillis)
        val dueCal = parseTontineDate(dueDateStr, todayMillis)
        val startCal = parseTontineDate(startDateStr, todayMillis)

        if (dueCal == null && startCal == null) return true
        if (startCal == null && dueCal != null) {
            return today <= startOfDayMillis(dueCal.timeInMillis)
        }
        if (startCal != null && dueCal == null) {
            return today >= startOfDayMillis(startCal.timeInMillis)
        }

        val start = startOfDayMillis(startCal!!.timeInMillis)
        val due = startOfDayMillis(dueCal!!.timeInMillis)
        return if (start <= due) {
            today in start..due
        } else {
            // Handles wrapped "XX du mois" like 25 du mois -> 05 du mois
            today >= start || today <= due
        }
    }
}
