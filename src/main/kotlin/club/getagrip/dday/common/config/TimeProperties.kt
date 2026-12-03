package club.getagrip.dday.common.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

@ConfigurationProperties(prefix = "app.time")
class TimeProperties {
    var storageZone: ZoneId = ZoneId.of("UTC")
    var displayZone: ZoneId = ZoneId.of("Asia/Seoul")
}

internal fun ZoneId.isUtc(): Boolean = rules.isFixedOffset && rules.getOffset(Instant.EPOCH) == ZoneOffset.UTC
