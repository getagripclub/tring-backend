package club.getagrip.tring.notification

import club.getagrip.tring.status.ConfigurationReason
import club.getagrip.tring.status.ConfigurationState
import club.getagrip.tring.status.ModuleId
import club.getagrip.tring.status.ModuleStatusRegistry
import club.getagrip.tring.status.RuntimeReason
import club.getagrip.tring.status.RuntimeState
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
    val available: Boolean get() = true

    // Credential refresh may block. Do it before revalidating the claim and its deadline.
    fun prepare(): Boolean = true

    fun send(
        claim: PushClaim,
        now: Instant,
    ): SendOutcome
}

@Component
@ConditionalOnProperty(prefix = "tring.push", name = ["enabled"], havingValue = "true")
internal class FcmPushTransport(
    environment: Environment,
    private val moduleStatus: ModuleStatusRegistry? = null,
) : PushTransport {
    private val project =
        environment.getProperty("TRING_FCM_PROJECT_ID")?.takeIf {
            it.matches(Regex("[a-z][a-z0-9-]{4,28}[a-z0-9]"))
        }
    private val credentials =
        if (project == null) {
            null
        } else {
            runCatching {
                Files.newInputStream(Path.of(requireNotNull(environment.getProperty("GOOGLE_APPLICATION_CREDENTIALS")))).use {
                    val account = ServiceAccountCredentials.fromStream(it)
                    require(account.tokenServerUri == URI.create("https://oauth2.googleapis.com/token"))
                    account
                        .createScoped(listOf("https://www.googleapis.com/auth/firebase.messaging"))
                        .createWithCustomRetryStrategy(false)
                }
            }.getOrNull()
        }
    override val available: Boolean = credentials != null

    init {
        when {
            available -> {
                moduleStatus?.configure(ModuleId.FCM, ConfigurationState.VALID, ConfigurationReason.VALIDATED)
            }

            environment.getProperty("TRING_FCM_PROJECT_ID").isNullOrBlank() ||
                environment.getProperty("GOOGLE_APPLICATION_CREDENTIALS").isNullOrBlank() -> {
                moduleStatus?.configure(ModuleId.FCM, ConfigurationState.MISSING, ConfigurationReason.MISSING_SETTING)
            }

            else -> {
                moduleStatus?.configure(ModuleId.FCM, ConfigurationState.INVALID, ConfigurationReason.INVALID_SETTING)
            }
        }
        if (!available) log.warn("Tring push system is not enabled; check TRING_FCM_PROJECT_ID and GOOGLE_APPLICATION_CREDENTIALS")
    }

    override fun prepare(): Boolean =
        try {
            val account = credentials
            account?.refreshIfExpired()
            (account?.accessToken?.tokenValue != null).also {
                if (!it) moduleStatus?.observe(ModuleId.FCM, RuntimeState.DOWN, RuntimeReason.AUTHORIZATION_FAILED)
            }
        } catch (_: Exception) {
            moduleStatus?.observe(ModuleId.FCM, RuntimeState.DOWN, RuntimeReason.AUTHORIZATION_FAILED)
            log.warn("Push authorization failed")
            false
        }

    private val http =
        HttpClient
            .newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build()
    private val mapper = JsonMapper.builder().build()
    private val uri = project?.let { URI.create("https://fcm.googleapis.com/v1/projects/$it/messages:send") }

    override fun send(
        claim: PushClaim,
        now: Instant,
    ): SendOutcome {
        val endpoint = uri ?: return SendOutcome.FAILED
        // Android/Web TTL is relative to provider acceptance; reserve the request timeout.
        val remaining = Duration.between(now, claim.expiresAt).seconds - 5
        if (remaining <= 0) return SendOutcome.FAILED
        return try {
            val token = credentials?.accessToken?.tokenValue ?: return SendOutcome.FAILED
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
                    .newBuilder(endpoint)
                    .timeout(Duration.ofSeconds(5))
                    .header("Authorization", "Bearer $token")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(mapOf("message" to message))))
                    .build()
            val response = http.send(request, HttpResponse.BodyHandlers.ofString())
            when (response.statusCode()) {
                in 200..299 -> moduleStatus?.observe(ModuleId.FCM, RuntimeState.UP, RuntimeReason.SUCCEEDED)
                401, 403 -> moduleStatus?.observe(ModuleId.FCM, RuntimeState.DOWN, RuntimeReason.AUTHORIZATION_FAILED)
                429, in 500..599 -> moduleStatus?.observe(ModuleId.FCM, RuntimeState.DOWN, RuntimeReason.PROVIDER_UNAVAILABLE)
            }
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
            moduleStatus?.observe(ModuleId.FCM, RuntimeState.DOWN, RuntimeReason.PROVIDER_UNAVAILABLE)
            log.warn("Push send failed")
            SendOutcome.FAILED
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(FcmPushTransport::class.java)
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
        if (!transport.available) return
        val jobs = delivery.due()
        if (jobs.isEmpty() || !transport.prepare()) return
        val deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos()
        for (job in jobs) {
            try {
                for (claim in delivery.claim(job.owner, job.dday)) {
                    val result =
                        if (delivery.stillCurrent(claim)) {
                            val now = clock.instant()
                            if (now < claim.expiresAt) transport.send(claim, now) else SendOutcome.FAILED
                        } else {
                            SendOutcome.FAILED
                        }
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
