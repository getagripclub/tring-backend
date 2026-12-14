package club.getagrip.dday.auth

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties(prefix = "dday.auth")
class AuthProperties {
    var jwtSecret: String = ""
    var accessTtl: Duration = Duration.ofMinutes(30)
    var refreshTtl: Duration = Duration.ofDays(14)
    var webOrigin: String = ""
}

internal fun requirePositiveTtl(
    value: Duration,
    name: String,
) {
    if (value.isNegative || value.isZero || value.toSeconds() < 1) {
        throw IllegalStateException("$name must be at least 1 second")
    }
}
