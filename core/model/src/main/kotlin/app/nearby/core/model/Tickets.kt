@file:UseSerializers(InstantSerializer::class)

package app.nearby.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// ===================================================================== tickets
/** A ticket type the organizer offers for a Nearby event (e.g. "General", "Early bird"). */
@Serializable
data class TicketType(
    val id: String,
    @SerialName("event_id") val eventId: String,
    val name: String,
    val description: String? = null,
    val price: Double = 0.0,
    val currency: String = "INR",
    val quantity: Int? = null,
    @SerialName("sold_count") val soldCount: Int = 0,
    @SerialName("sales_end") val salesEnd: Instant? = null,
    @SerialName("sort_order") val sortOrder: Int = 0,
) {
    val isFree get() = price <= 0.0
    val remaining get() = quantity?.let { (it - soldCount).coerceAtLeast(0) }
    val isSoldOut get() = quantity != null && soldCount >= quantity
}

/** What the organizer types in the create form for one ticket type. */
data class TicketTypeDraft(val id: String? = null, val name: String, val price: Double = 0.0, val quantity: Int? = null, val salesEnd: Instant? = null)

@Serializable
data class TicketResult(
    val status: RsvpStatus,
    @SerialName("ticket_type_id") val ticketTypeId: String? = null,
    @SerialName("going_count") val goingCount: Int = 0,
    val duplicate: Boolean = false,
)

/** One of my tickets: the event, which ticket type, and the pass code shown as a QR code at the door. */
@Serializable
data class MyTicket(
    val event: EventSummary,
    @SerialName("ticket_name") val ticketName: String? = null,
    val price: Double = 0.0,
    val currency: String = "INR",
    val code: String,
    @SerialName("checked_in_at") val checkedInAt: Instant? = null,
    @SerialName("is_sample") val isSample: Boolean = false,
) {
    val pass get() = EventPass(event.id, code, checkedInAt, isSample)
}

enum class TicketBlock(val message: String) {
    SoldOut("Sold out"),
    SalesEnded("Sales have ended"),
    /** Paid tickets need a payment provider, which isn't connected yet. */
    PaymentRequired("Paying in the app isn't available yet. Contact the organizer to pay for this ticket."),
}

object Tickets {
    const val MAX_TYPES = 6

    /** Why a ticket type can't be claimed in the app right now, or null if it can. Mirrors claim_ticket() on the server. */
    fun claimBlock(t: TicketType, now: Instant = Instant.now()): TicketBlock? = when {
        t.salesEnd != null && now.isAfter(t.salesEnd) -> TicketBlock.SalesEnded
        t.isSoldOut -> TicketBlock.SoldOut
        !t.isFree -> TicketBlock.PaymentRequired
        else -> null
    }

    /** "Free · 12 left", "₹499 · Sold out". */
    fun label(t: TicketType, now: Instant = Instant.now()): String {
        val price = if (t.isFree) "Free" else priceText(t.price, t.currency)
        val state = when {
            t.salesEnd != null && now.isAfter(t.salesEnd) -> "Sales ended"
            t.isSoldOut -> "Sold out"
            t.remaining != null -> "${t.remaining} left"
            else -> null
        }
        return listOfNotNull(price, state).joinToString(" · ")
    }

    fun validate(drafts: List<TicketTypeDraft>): String? = when {
        drafts.size > MAX_TYPES -> "Up to $MAX_TYPES ticket types"
        drafts.any { it.name.isBlank() || it.name.trim().length > 60 } -> "Give each ticket type a name (up to 60 characters)"
        drafts.any { it.price < 0 } -> "Ticket prices can't be negative"
        drafts.any { (it.quantity ?: 1) <= 0 } -> "Ticket quantities must be at least 1"
        drafts.map { it.name.trim().lowercase() }.distinct().size != drafts.size -> "Each ticket type needs a different name"
        else -> null
    }

    private fun priceText(p: Double, currency: String) =
        (if (currency == "INR") "₹" else "$currency ") + (if (p % 1.0 == 0.0) p.toLong().toString() else String.format(Locale.US, "%.2f", p))
}

// ===================================================================== online events
object OnlineEvents {
    /** Join links must be https and have a real host (no IPs or localhost). */
    fun isValidUrl(raw: String): Boolean {
        val u = raw.trim()
        if (u.length > 500 || !u.startsWith("https://", ignoreCase = true)) return false
        val host = runCatching { URI(u).host }.getOrNull() ?: return false
        return host.contains('.') && !host.equals("localhost", true) && !host.all { it.isDigit() || it == '.' }
    }

    fun isValidZone(id: String?): Boolean = id != null && runCatching { ZoneId.of(id) }.isSuccess && id.length <= 64

    /** A short list of common zones for the picker; the device zone is always offered first. */
    fun commonZones(device: ZoneId = ZoneId.systemDefault()): List<String> = (listOf(device.id) + listOf(
        "Asia/Kolkata", "Asia/Dubai", "Asia/Singapore", "Asia/Tokyo", "Australia/Sydney", "Europe/London", "Europe/Berlin",
        "Africa/Nairobi", "America/New_York", "America/Chicago", "America/Los_Angeles", "America/Sao_Paulo", "UTC",
    )).distinct()

    /**
     * Start time in the event's time zone, plus the viewer's own time when it differs:
     * "Sat 7:00 PM IST · 2:30 PM your time".
     */
    fun timeLabel(start: Instant, eventZone: String?, viewer: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val f = DateTimeFormatter.ofPattern("EEE h:mm a", locale)
        val z = eventZone?.takeIf { isValidZone(it) }?.let { ZoneId.of(it) } ?: viewer
        val there = start.atZone(z)
        val tz = java.util.TimeZone.getTimeZone(z)
        val label = "${f.format(there)} ${tz.getDisplayName(tz.inDaylightTime(java.util.Date.from(start)), java.util.TimeZone.SHORT, locale)}"
        val here = start.atZone(viewer)
        return if (here.offset == there.offset) label else "$label · ${DateTimeFormatter.ofPattern("h:mm a", locale).format(here)} your time"
    }

}

// ===================================================================== friends going
/** Who can see that I'm going to an event (Settings → Privacy). */
@Serializable
enum class AttendanceVisibility(val label: String) {
    @SerialName("everyone") EVERYONE("Everyone"),
    @SerialName("following") FOLLOWING("People I follow"),
    @SerialName("nobody") NOBODY("Only me"),
}

object FriendsGoing {
    /** "Asha is going", "Asha and Meera are going", "Asha, Meera and 3 others are going". */
    fun summary(names: List<String>, total: Int = names.size): String {
        val n = maxOf(total, names.size)
        val shown = names.take(2)
        return when {
            n == 0 -> ""
            shown.isEmpty() -> "$n ${if (n == 1) "person" else "people"} you follow ${if (n == 1) "is" else "are"} going"
            n == 1 -> "${shown[0]} is going"
            n == 2 && shown.size == 2 -> "${shown[0]} and ${shown[1]} are going"
            else -> "${shown.joinToString(", ")} and ${n - shown.size} other${if (n - shown.size == 1) "" else "s"} are going"
        }
    }

    /**
     * Whether [viewer] may see that [attendee] is going, given the attendee's setting.
     * Mirrors public.attendance_visible_to() on the server.
     */
    fun visible(setting: AttendanceVisibility, attendeeFollowsViewer: Boolean, isSelf: Boolean = false): Boolean = isSelf || when (setting) {
        AttendanceVisibility.EVERYONE -> true
        AttendanceVisibility.FOLLOWING -> attendeeFollowsViewer
        AttendanceVisibility.NOBODY -> false
    }
}
