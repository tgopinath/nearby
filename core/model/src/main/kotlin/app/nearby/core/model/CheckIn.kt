@file:UseSerializers(InstantSerializer::class)

package app.nearby.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.security.SecureRandom
import java.time.Instant

/** An attendee's paperless pass for one event: a short code, shown as text and as a QR code. */
@Serializable
data class EventPass(
    @SerialName("event_id") val eventId: String,
    val code: String,
    @SerialName("checked_in_at") val checkedInAt: Instant? = null,
    @SerialName("is_sample") val isSample: Boolean = false,
) {
    val payload get() = CheckIn.payload(eventId, code)
}

/** One person on the organizer's door list. */
@Serializable
data class Guest(
    val user: UserSummary,
    val status: RsvpStatus = RsvpStatus.GOING,
    @SerialName("checked_in_at") val checkedInAt: Instant? = null,
) {
    val isCheckedIn get() = checkedInAt != null
}

/** What a scanned or typed pass turned out to be. */
sealed interface PassInput {
    data class Valid(val eventId: String?, val code: String) : PassInput
    data object WrongEvent : PassInput
    data object Invalid : PassInput
}

/**
 * Paperless check-in. Codes use an alphabet without look-alike characters (no 0/O, 1/I/L) so they can be read
 * out or typed at the door. The QR code holds `nearby-pass:<eventId>:<code>`, so a host scanning a pass for a
 * different event is told so instead of seeing "not found".
 */
object CheckIn {
    const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    const val CODE_LENGTH = 8
    private const val PREFIX = "nearby-pass:"
    private val random = SecureRandom()

    fun newCode(): String = buildString { repeat(CODE_LENGTH) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }

    fun payload(eventId: String, code: String) = "$PREFIX$eventId:$code"

    /** "ABCD2345" → "ABCD-2345", easier to read aloud. */
    fun format(code: String) = if (code.length == CODE_LENGTH) "${code.take(4)}-${code.drop(4)}" else code

    /** Upper-cases and drops spaces and dashes. */
    fun normalise(raw: String): String = raw.uppercase().filter { !it.isWhitespace() && it != '-' }

    fun isWellFormed(code: String) = code.length == CODE_LENGTH && code.all { it in ALPHABET }

    /** Reads a scanned QR payload or a typed code for [forEvent]. */
    fun parse(raw: String, forEvent: String): PassInput {
        val text = raw.trim()
        if (text.startsWith(PREFIX)) {
            val rest = text.removePrefix(PREFIX)
            val eventId = rest.substringBeforeLast(':', "")
            val code = normalise(rest.substringAfterLast(':'))
            if (eventId.isEmpty() || !isWellFormed(code)) return PassInput.Invalid
            if (eventId != forEvent) return PassInput.WrongEvent
            return PassInput.Valid(eventId, code)
        }
        val code = normalise(text)
        return if (isWellFormed(code)) PassInput.Valid(null, code) else PassInput.Invalid
    }

    /** Door-list summary, e.g. "12 of 30 checked in". */
    fun progress(guests: List<Guest>): String {
        val going = guests.count { it.status == RsvpStatus.GOING }
        return "${guests.count { it.isCheckedIn && it.status == RsvpStatus.GOING }} of $going checked in"
    }

    /** Checked-in guests sink to the bottom so the people still to arrive stay at the top. */
    fun order(guests: List<Guest>): List<Guest> =
        guests.filter { it.status == RsvpStatus.GOING }.sortedWith(compareBy<Guest> { it.isCheckedIn }.thenBy { it.user.fullName.lowercase() })
}
