package app.nearby.core.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.OffsetDateTime

/** Postgres timestamptz arrives as `2026-12-08T05:17:22.319+00:00`; OffsetDateTime handles both offsets and `Z`. */
object InstantSerializer : KSerializer<Instant> {
    override val descriptor = PrimitiveSerialDescriptor("Instant", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: Instant) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): Instant = parseInstant(decoder.decodeString())
}

fun parseInstant(raw: String): Instant {
    val s = raw.trim().replace(' ', 'T')
    return runCatching { OffsetDateTime.parse(s).toInstant() }.getOrElse {
        // Postgres may send "+00" without minutes
        OffsetDateTime.parse(if (Regex("[+-]\\d{2}$").containsMatchIn(s)) "$s:00" else s).toInstant()
    }
}

val NearbyJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
    encodeDefaults = true
    isLenient = true
}
