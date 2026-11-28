package club.getagrip.dday.auth

import java.time.Duration
import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "dday.auth")
class AuthProperties {
    var jwtSecret: String = ""
    var accessTtl: Duration = Duration.ofMinutes(30)
    var refreshTtl: Duration = Duration.ofDays(14)
}

internal fun requirePositiveTtl(value: Duration, name: String) {
    if (value.isNegative || value.isZero || value.toSeconds() < 1) {
        throw IllegalStateException("$name must be at least 1 second")
    }
}
