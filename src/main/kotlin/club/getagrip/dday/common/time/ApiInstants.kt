package club.getagrip.dday.common.time

import tools.jackson.core.JsonGenerator
import tools.jackson.core.JsonParser
import tools.jackson.core.JsonToken
import tools.jackson.databind.DatabindException
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.SerializationContext
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.ValueSerializer
import tools.jackson.databind.module.SimpleModule
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

internal fun formatApiInstant(
    instant: Instant,
    displayZone: ZoneId,
): String = DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(instant.atZone(displayZone))

internal fun parseApiInstant(
    text: String,
    displayZone: ZoneId,
): Instant {
    val value = text.trim()
    if (value.isEmpty()) {
        throw DateTimeParseException("instant is blank", text, 0)
    }
    return if (hasZoneDesignator(value)) {
        OffsetDateTime.parse(normalizeZulu(value)).toInstant()
    } else {
        LocalDateTime.parse(value).atZone(displayZone).toInstant()
    }
}

internal fun hasZoneDesignator(value: String): Boolean {
    if (value.endsWith("Z", ignoreCase = true)) {
        return true
    }
    val separator = value.indexOf('T').takeIf { it >= 0 } ?: value.indexOf('t')
    val time = if (separator >= 0) value.substring(separator + 1) else value
    return time.indexOf('+') >= 0 || time.indexOf('-') > 0
}

private fun normalizeZulu(value: String): String = if (value.endsWith("z")) value.dropLast(1) + "Z" else value

internal class ApiInstantModule(
    displayZone: ZoneId,
) : SimpleModule() {
    init {
        addSerializer(Instant::class.java, ApiInstantSerializer(displayZone))
        addDeserializer(Instant::class.java, ApiInstantDeserializer(displayZone))
    }
}

private class ApiInstantSerializer(
    private val displayZone: ZoneId,
) : ValueSerializer<Instant>() {
    override fun serialize(
        value: Instant,
        gen: JsonGenerator,
        ctxt: SerializationContext,
    ) {
        gen.writeString(formatApiInstant(value, displayZone))
    }
}

private class ApiInstantDeserializer(
    private val displayZone: ZoneId,
) : ValueDeserializer<Instant>() {
    override fun deserialize(
        parser: JsonParser,
        ctxt: DeserializationContext,
    ): Instant {
        if (parser.currentToken() != JsonToken.VALUE_STRING) {
            throw DatabindException.from(parser, "An instant must be an ISO-8601 string")
        }
        return try {
            parseApiInstant(parser.getString(), displayZone)
        } catch (ex: DateTimeException) {
            throw DatabindException.from(parser, "An instant must be an ISO-8601 date-time", ex)
        }
    }
}
