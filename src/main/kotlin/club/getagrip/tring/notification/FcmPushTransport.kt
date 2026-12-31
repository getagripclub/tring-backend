package club.getagrip.tring.notification

import com.google.auth.oauth2.ServiceAccountCredentials
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant

internal interface PushTransport {
    fun send(
        claim: PushClaim,
        now: Instant,
    ): SendOutcome
}

@Component
@ConditionalOnProperty(prefix = "tring.push", name = ["enabled"], havingValue = "true")
internal class FcmPushTransport(
    environment: Environment,
) : PushTransport {
    private val project =
        requireNotNull(environment.getProperty("TRING_FCM_PROJECT_ID")).also {
            require(it.matches(Regex("[a-z][a-z0-9-]{4,28}[a-z0-9]"))) { "Invalid FCM project ID" }
        }
    private val credentials =
        runCatching {
            Files.newInputStream(Path.of(requireNotNull(environment.getProperty("GOOGLE_APPLICATION_CREDENTIALS")))).use {
                ServiceAccountCredentials.fromStream(it).createScoped(listOf("https://www.googleapis.com/auth/firebase.messaging"))
            }
        }.getOrElse { throw IllegalStateException("Invalid configured FCM credentials") }
    private val http =
        HttpClient
            .newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build()
    private val mapper = JsonMapper.builder().build()
    private val uri = URI.create("https://fcm.googleapis.com/v1/projects/$project/messages:send")

    override fun send(
        claim: PushClaim,
        now: Instant,
    ): SendOutcome {
        val remaining = Duration.between(now, claim.expiresAt).seconds
        if (remaining <= 0) return SendOutcome.FAILED
        return try {
            credentials.refreshIfExpired()
            val token = credentials.accessToken?.tokenValue ?: return SendOutcome.FAILED
            val message =
                mapOf(
                    (if (claim.kind == PushTargetKind.FID) "fid" else "token") to claim.target,
                    "notification" to mapOf("title" to "Tring", "body" to "오늘 예정된 일정이 있습니다."),
                    "android" to mapOf("ttl" to "${remaining}s"),
                    "apns" to mapOf("headers" to mapOf("apns-expiration" to claim.expiresAt.epochSecond.toString())),
                    "webpush" to mapOf("headers" to mapOf("TTL" to remaining.toString())),
                )
            val request =
                HttpRequest
                    .newBuilder(uri)
                    .timeout(Duration.ofSeconds(5))
                    .header("Authorization", "Bearer $token")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(mapOf("message" to message))))
                    .build()
            val response = http.send(request, HttpResponse.BodyHandlers.ofString())
            when {
                response.statusCode() in 200..299 -> SendOutcome.SENT

                response.statusCode() == 404 &&
                    runCatching {
                        mapper.readTree(response.body()).path("error").path("details").any {
                            it.path("@type").asString() == "type.googleapis.com/google.firebase.fcm.v1.FcmError" &&
                                it.path("errorCode").asString() == "UNREGISTERED"
                        }
                    }.getOrDefault(false)
                -> SendOutcome.INVALID

                response.statusCode() == 429 &&
                    response
                        .headers()
                        .firstValue(
                            "Retry-After",
                        ).orElse("60")
                        .toLongOrNull()
                        ?.let { it in 0..60 } == true -> SendOutcome.RETRY

                else -> SendOutcome.FAILED
            }
        } catch (_: Exception) {
            SendOutcome.FAILED
        }
    }
}

@Configuration
@EnableScheduling
@ConditionalOnProperty(prefix = "tring.push", name = ["enabled"], havingValue = "true")
internal class PushSchedulingConfiguration {
    @Bean
    fun pushTaskScheduler() =
        ThreadPoolTaskScheduler().apply {
            poolSize = 2
            setThreadNamePrefix("tring-push-")
        }
}

@Component
@ConditionalOnProperty(prefix = "tring.push", name = ["enabled"], havingValue = "true")
internal class PushScheduler(
    private val delivery: PushDelivery,
    private val transport: PushTransport,
    private val clock: club.getagrip.tring.time.StorageClock,
) {
    @Scheduled(fixedDelay = 5_000, scheduler = "pushTaskScheduler")
    fun tick() {
        val deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos()
        for (job in delivery.due()) {
            try {
                for (claim in delivery.claim(job.owner, job.dday)) {
                    val result = if (delivery.stillCurrent(claim)) transport.send(claim, clock.instant()) else SendOutcome.FAILED
                    delivery.finish(claim, result)
                }
            } catch (ex: Exception) {
                log.warn("Push job processing failed ({})", ex.javaClass.simpleName)
            }
            if (System.nanoTime() >= deadline) return
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(PushScheduler::class.java)
    }
}

@Component
internal class PushDeliveryCleanup(
    private val delivery: PushDelivery,
) {
    @Scheduled(cron = "0 10 3 * * *", zone = "Asia/Seoul")
    fun cleanup() = delivery.cleanup()
}
