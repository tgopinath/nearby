package app.nearby.core.designsystem.component

import java.text.NumberFormat
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Currency
import java.util.Locale

object Format {
    private val zone get() = ZoneId.systemDefault()
    private val time get() = DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault())
    private val dayMonth get() = DateTimeFormatter.ofPattern("EEE, d MMM", Locale.getDefault())
    private val full get() = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.getDefault())

    fun dayTime(i: Instant, now: Instant = Instant.now()): String {
        val d = LocalDate.ofInstant(i, zone); val today = LocalDate.ofInstant(now, zone)
        val day = when (d) { today -> "Today"; today.plusDays(1) -> "Tomorrow"; else -> d.format(dayMonth) }
        return "$day · ${i.atZone(zone).format(time)}"
    }

    fun timeRange(start: Instant, end: Instant?): String =
        if (end == null) start.atZone(zone).format(time) else "${start.atZone(zone).format(time)} – ${end.atZone(zone).format(time)}"

    fun fullDate(i: Instant): String = i.atZone(zone).format(full)

    fun price(amount: Double, currency: String): String = runCatching {
        NumberFormat.getCurrencyInstance(Locale.forLanguageTag("en-IN")).apply {
            this.currency = Currency.getInstance(currency); maximumFractionDigits = if (amount % 1.0 == 0.0) 0 else 2
        }.format(amount)
    }.getOrElse { "$currency ${"%.0f".format(amount)}" }

    fun compact(n: Int): String = when {
        n >= 1_000_000 -> "%.1fM".format(n / 1_000_000.0).replace(".0", "")
        n >= 1_000 -> "%.1fK".format(n / 1_000.0).replace(".0", "")
        else -> n.toString()
    }

    fun relative(i: Instant, now: Instant = Instant.now()): String {
        val d = Duration.between(i, now)
        return when {
            d.toMinutes() < 1 -> "now"
            d.toMinutes() < 60 -> "${d.toMinutes()}m"
            d.toHours() < 24 -> "${d.toHours()}h"
            d.toDays() < 7 -> "${d.toDays()}d"
            else -> i.atZone(zone).format(DateTimeFormatter.ofPattern("d MMM", Locale.getDefault()))
        }
    }

    fun messageTime(i: Instant): String = i.atZone(zone).format(time)

    fun providerName(source: String) = when (source) { "ticketmaster" -> "Ticketmaster"; "nearby" -> "Nearby"; else -> source.replaceFirstChar { it.uppercase() } }
}
