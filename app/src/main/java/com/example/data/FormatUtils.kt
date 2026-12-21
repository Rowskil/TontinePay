package com.example.data

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

object FormatUtils {

    private val frenchSymbols = DecimalFormatSymbols(Locale.FRENCH).apply {
        groupingSeparator = ' '
        decimalSeparator = ','
    }

    /**
     * Formats monetary amounts cleanly: "100 000 XAF" (no ".0" or unspaced digits).
     */
    fun formatAmount(amount: Double, currency: String = ""): String {
        val isWhole = abs(amount - floor(amount)) < 0.005
        val formatter = if (isWhole) {
            DecimalFormat("#,##0", frenchSymbols)
        } else {
            DecimalFormat("#,##0.##", frenchSymbols)
        }
        val formattedNumber = formatter.format(amount)
        return if (currency.isNotBlank()) "$formattedNumber $currency" else formattedNumber
    }

    /**
     * Formats a timestamp into a human-friendly French relative label instead of raw minutes (e.g. "6446m").
     */
    fun formatRelativeTime(timestampMillis: Long, nowMillis: Long = System.currentTimeMillis()): String {
        if (timestampMillis <= 0L) return ""
        val diffMs = (nowMillis - timestampMillis).coerceAtLeast(0L)
        val minutes = diffMs / 60_000L
        return when {
            minutes < 1L -> "À l'instant"
            minutes < 60L -> "Il y a $minutes min"
            minutes < 24L * 60L -> "Il y a ${minutes / 60L} h"
            minutes < 7L * 24L * 60L -> "Il y a ${minutes / (24L * 60L)} j"
            minutes < 30L * 24L * 60L -> {
                val days = minutes / (24L * 60L)
                "Il y a $days j"
            }
            else -> {
                SimpleDateFormat("dd MMM", Locale.FRENCH).format(Date(timestampMillis))
            }
        }
    }

    /**
     * Cleans legacy unformatted monetary values embedded in already-stored Firestore messages
     * (e.g. "100000.0 XAF" -> "100 000 XAF", "100000 XAF" -> "100 000 XAF") and old jargon.
     */
    fun polishLegacyMessage(raw: String): String {
        if (raw.isBlank()) return raw
        val formattedAmounts = Regex("""\b(\d{4,})(?:\.0+)?\s+(XAF|XOF|EUR|USD|FCFA)\b""")
            .replace(raw) { match ->
                val num = match.groupValues[1].toDoubleOrNull()
                val cur = match.groupValues[2]
                if (num != null) formatAmount(num, cur) else match.value
            }
        return formattedAmounts
            .replace("Rappel ciblé : votre cotisation", "Votre part")
            .replace("Rappel ciblé :", "Rappel :")
            .replace("place désormais ", "passe maintenant à ")
            .replace(" en exergue", "")
            .replace("Bénéficiaire en exergue :", "Bénéficiaire :")
            .replace("receveur exempté", "bénéficiaire dispensé")
            .replace("NB : Veuillez ajouter les frais de retrait pour les dépôts Mobile Money", "Pensez à inclure les frais de retrait lors d'un envoi Mobile Money.")
    }
}
