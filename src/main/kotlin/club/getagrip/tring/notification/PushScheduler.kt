package club.getagrip.tring.notification

import club.getagrip.tring.alert.DiscordErrorAlerts
import club.getagrip.tring.alert.ErrorAlertKind
import club.getagrip.tring.time.StorageClock
import io.micrometer.core.instrument.MeterRegistry
import org.postgresql.PGConnection
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.SmartLifecycle
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.util.EnumMap
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource

internal enum class DispatchTick { READY, CAPACITY, BACKOFF }

internal class PushScheduler(
    private val delivery: PushDelivery,
    private val transport: PushTransport,
    private val clock: StorageClock,
    private val results: Executor,
    private val maxInFlight: Int,
    private val metrics: MeterRegistry? = null,
    private val alerts: DiscordErrorAlerts? = null,
) {
    init {
        require(maxInFlight > 0)
    }

    private val inFlight = AtomicInteger()

    init {
        metrics?.gauge("tring.push.inflight", inFlight)
    }

    internal fun pendingCount(): Int = inFlight.get()

    // Called by exactly one scheduling loop per instance. DB claims still fence
    // concurrent schedulers during Blue-Green overlap or future horizontal scaling.
    fun tick(): DispatchTick {
        if (!transport.available) return DispatchTick.BACKOFF
        if (inFlight.get() >= maxInFlight) return DispatchTick.CAPACITY
        val jobs = delivery.due()
        if (jobs.isEmpty()) return DispatchTick.READY
        if (!transport.prepare()) return DispatchTick.BACKOFF
        var failed = false
        val claims = mutableListOf<PushClaim>()
        for (job in jobs) {
            val capacity = maxInFlight - inFlight.get() - claims.size
            if (capacity <= 0) break
            try {
                claims += delivery.claim(job.owner, job.dday, capacity)
            } catch (ex: Exception) {
                log.warn("Push claim failed ({})", ex.javaClass.simpleName)
                failed = true
            }
        }
        if (claims.isNotEmpty()) {
            inFlight.addAndGet(claims.size)
            val batch = PushBatch(claims.size, alerts)
            claims.forEachIndexed { index, claim -> dispatch(batch, index + 1, claim) }
        }
        return when {
            failed -> DispatchTick.BACKOFF
            inFlight.get() >= maxInFlight -> DispatchTick.CAPACITY
            else -> DispatchTick.READY
        }
    }

    private fun dispatch(
        batch: PushBatch,
        index: Int,
        claim: PushClaim,
    ) {
        // Both validation and result persistence use short DB transactions.
        // No connection is held across the external HTTP call.
        val future =
            try {
                if (!delivery.stillCurrent(claim)) {
                    CompletableFuture.completedFuture(SendOutcome.SKIPPED)
                } else {
                    val now = clock.instant()
                    if (now >= claim.expiresAt) {
                        CompletableFuture.completedFuture(SendOutcome.SKIPPED)
                    } else {
                        recordLag("tring.push.dispatch.lag", claim.scheduledAt, now)
                        transport.sendAsync(claim, now)
                    }
                }
            } catch (ex: Exception) {
                log.warn("Push dispatch failed ({})", ex.javaClass.simpleName)
                CompletableFuture.completedFuture(SendOutcome.FAILED)
            }
        future.whenComplete { outcome, error ->
            val response = if (error == null) outcome ?: SendOutcome.FAILED else SendOutcome.FAILED
            val completedAt = clock.instant()
            // Submit completion work explicitly so a rejected handoff during
            // shutdown is logged and its capacity is always released.
            try {
                results.execute {
                    var result = DeliveryResult.UNKNOWN
                    try {
                        if (response == SendOutcome.SENT) {
                            recordLag("tring.push.accepted.lag", claim.scheduledAt, completedAt)
                        }
                        result = delivery.finish(claim, response)
                        observeMetric { metrics?.counter("tring.push.result", "outcome", result.name)?.increment() }
                    } catch (ex: Exception) {
                        log.warn("Push result persistence failed ({})", ex.javaClass.simpleName)
                        observeMetric { metrics?.counter("tring.push.result.persistence.failed")?.increment() }
                    } finally {
                        try {
                            batch.record(index, claim.attempts, result)
                        } finally {
                            inFlight.decrementAndGet()
                        }
                    }
                }
            } catch (_: RejectedExecutionException) {
                try {
                    batch.record(index, claim.attempts, DeliveryResult.UNKNOWN)
                } finally {
                    inFlight.decrementAndGet()
                }
            }
        }
    }

    private fun recordLag(
        name: String,
        scheduled: Instant,
        now: Instant,
    ) {
        observeMetric { metrics?.timer(name)?.record(Duration.between(scheduled, now).coerceAtLeast(Duration.ZERO)) }
    }

    private fun observeMetric(record: () -> Unit) {
        try {
            record()
        } catch (_: RuntimeException) {
            // Observability must not prevent a send or the durable result.
            log.debug("Push metric could not be recorded")
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(PushScheduler::class.java)
    }
}

// The identifier correlates only local logs; it is not an account, schedule,
// device or provider identifier. Completion order can differ from batch order.
internal class PushBatch(
    private val total: Int,
    private val alerts: DiscordErrorAlerts?,
) {
    private val id = UUID.randomUUID()
    private val counts = EnumMap<DeliveryResult, Int>(DeliveryResult::class.java)
    private var completed = 0

    @Synchronized
    fun record(
        index: Int,
        attempts: Int,
        result: DeliveryResult,
    ) {
        counts.merge(result, 1, Int::plus)
        completed += 1
        if (result !in setOf(DeliveryResult.SENT, DeliveryResult.SKIPPED, DeliveryResult.STALE)) {
            log.warn("Push batch {} item {}/{} attempt={} outcome={}", id, index, total, attempts, result)
        }
        if (completed == total) {
            val sent = count(DeliveryResult.SENT)
            val retry = count(DeliveryResult.RETRY)
            val failed = count(DeliveryResult.FAILED) + count(DeliveryResult.INVALID) + count(DeliveryResult.UNKNOWN)
            val skipped = count(DeliveryResult.SKIPPED) + count(DeliveryResult.STALE)
            log.info("Push batch {} completed total={} sent={} retry={} failed={} skipped={}", id, total, sent, retry, failed, skipped)
            if (failed > 0) alerts?.notify(ErrorAlertKind.PUSH_DELIVERY_FAILED)
        }
    }

    private fun count(result: DeliveryResult): Int = counts[result] ?: 0

    private companion object {
        val log = LoggerFactory.getLogger(PushBatch::class.java)
    }
}

internal const val PUSH_WAKE_CHANNEL = "tring_push_wake"
internal const val PUSH_WAKE_FALLBACK_MS = 5_000

internal fun nextPushWaitMillis(
    next: Instant?,
    now: Instant,
): Int =
    next?.let {
        Duration
            .between(now, it)
            .toMillis()
            .coerceIn(1, PUSH_WAKE_FALLBACK_MS.toLong())
            .toInt()
    }
        ?: PUSH_WAKE_FALLBACK_MS

@Configuration
@EnableScheduling
@ConditionalOnProperty(prefix = "tring.push", name = ["enabled"], havingValue = "true")
internal class PushSchedulingConfiguration

@Component
@ConditionalOnProperty(prefix = "tring.push", name = ["enabled"], havingValue = "true")
internal class PushScheduleLoop(
    private val delivery: PushDelivery,
    private val transport: PushTransport,
    private val clock: StorageClock,
    private val dataSource: DataSource,
    metrics: MeterRegistry,
    alerts: DiscordErrorAlerts,
) : SmartLifecycle {
    private val running = AtomicBoolean()
    private val maxInFlight = 32
    private val results =
        ThreadPoolExecutor(
            2,
            2,
            0,
            TimeUnit.MILLISECONDS,
            ArrayBlockingQueue(maxInFlight),
            { task -> Thread(task, "tring-push-result").apply { isDaemon = true } },
        )
    private val executor =
        Executors.newSingleThreadExecutor { task -> Thread(task, "tring-push-scheduler").apply { isDaemon = true } }
    private val dispatcher = PushScheduler(delivery, transport, clock, results, maxInFlight, metrics, alerts)

    override fun isRunning(): Boolean = running.get()

    override fun start() {
        if (transport.available && running.compareAndSet(false, true)) {
            executor.execute(::runLoop)
        }
    }

    private fun runLoop() {
        while (running.get()) {
            try {
                dataSource.connection.use { connection ->
                    check(connection.autoCommit) { "Push listener requires autocommit" }
                    // LISTEN must complete before the first read, so a write
                    // between reading the next deadline and waiting cannot be lost.
                    connection.createStatement().use { it.execute("LISTEN $PUSH_WAKE_CHANNEL") }
                    try {
                        val pg = connection.unwrap(PGConnection::class.java)
                        while (running.get()) {
                            val next =
                                when (dispatcher.tick()) {
                                    DispatchTick.READY -> {
                                        nextPushWaitMillis(delivery.nextCheckAt(), clock.instant())
                                    }

                                    DispatchTick.CAPACITY -> {
                                        PUSH_WAKE_FALLBACK_MS
                                    }

                                    DispatchTick.BACKOFF -> {
                                        // Do not burn CPU repeatedly on an unavailable provider/DB row.
                                        Thread.sleep(PUSH_WAKE_FALLBACK_MS.toLong())
                                        continue
                                    }
                                }
                            if (running.get()) pg.getNotifications(next)
                        }
                    } finally {
                        connection.createStatement().use { it.execute("UNLISTEN $PUSH_WAKE_CHANNEL") }
                    }
                }
            } catch (ex: Exception) {
                if (running.get()) {
                    log.warn("Push scheduler reconnecting ({})", ex.javaClass.simpleName)
                    try {
                        Thread.sleep(PUSH_WAKE_FALLBACK_MS.toLong())
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return
                    }
                }
            }
        }
    }

    override fun stop() {
        running.set(false)
        executor.shutdown()
        try {
            // The listener blocks for at most the fallback interval. Allow
            // outstanding sends/results to finish before destroying the pool.
            if (!executor.awaitTermination(6, TimeUnit.SECONDS)) {
                executor.shutdownNow()
                log.warn("Push scheduler did not stop within its wait period")
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (dispatcher.pendingCount() > 0 && System.nanoTime() < deadline) {
                Thread.sleep(25)
            }
            if (dispatcher.pendingCount() > 0) log.warn("Push shutdown left uncertain in-flight claims")
            results.shutdown()
            if (!results.awaitTermination(2, TimeUnit.SECONDS)) results.shutdownNow()
        } catch (_: InterruptedException) {
            results.shutdownNow()
            Thread.currentThread().interrupt()
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(PushScheduleLoop::class.java)
    }
}
