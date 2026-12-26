package club.getagrip.tring.alert

import jakarta.servlet.DispatcherType
import jakarta.servlet.RequestDispatcher
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class DiscordErrorAlertsTest {
    @Test
    fun `filter alerts on 5xx but not on 4xx and never sends request data`() {
        val messages = LinkedBlockingQueue<Map<String, Any>>()
        val alerts = DiscordErrorAlerts({ messages.add(it) })
        try {
            val filter = requireNotNull(DiscordErrorAlertsConfiguration().errorAlertFilter(alerts).filter)
            val request = MockHttpServletRequest("POST", "/secret-user-calendar")
            request.addHeader("Authorization", "secret-auth")
            request.setParameter("data", "secret-body")
            filter.doFilter(request, MockHttpServletResponse()) { _, res -> (res as MockHttpServletResponse).status = 401 }
            assertNull(messages.poll(50, TimeUnit.MILLISECONDS))
            request.dispatcherType = DispatcherType.ERROR
            request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 503)
            filter.doFilter(request, MockHttpServletResponse()) { _, _ -> }
            assertEquals(
                mapOf(
                    "content" to "[Tring] 서버 API에서 5xx 응답이 발생했어요. 자세한 로컬 로그는 운영 서버에서 확인하세요.",
                    "allowed_mentions" to mapOf("parse" to emptyList<String>()),
                ),
                messages.poll(2, TimeUnit.SECONDS),
            )
        } finally {
            alerts.close()
        }
    }

    @Test
    fun `cooldown suppresses duplicates without suppressing other alert categories`() {
        var now = 0L
        val messages = LinkedBlockingQueue<Map<String, Any>>()
        val alerts = DiscordErrorAlerts({ messages.add(it) }, { now })
        try {
            alerts.notify(ErrorAlertKind.HTTP_5XX)
            alerts.notify(ErrorAlertKind.HTTP_5XX)
            alerts.notify(ErrorAlertKind.HOLIDAY_SYNC)
            assertNotNull(messages.poll(2, TimeUnit.SECONDS))
            assertNotNull(messages.poll(2, TimeUnit.SECONDS))
            assertNull(messages.poll(50, TimeUnit.MILLISECONDS))
            now = Duration.ofMinutes(5).toNanos()
            alerts.notify(ErrorAlertKind.HTTP_5XX)
            assertNotNull(messages.poll(2, TimeUnit.SECONDS))
        } finally {
            alerts.close()
        }
    }
}
