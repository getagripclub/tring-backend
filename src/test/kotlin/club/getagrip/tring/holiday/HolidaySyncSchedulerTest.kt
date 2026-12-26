package club.getagrip.tring.holiday

import club.getagrip.tring.alert.DiscordErrorAlerts
import club.getagrip.tring.alert.ErrorAlertKind
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

class HolidaySyncSchedulerTest {
    private val syncService = mock(HolidaySyncService::class.java)
    private val alerts = mock(DiscordErrorAlerts::class.java)
    private val scheduler = HolidaySyncScheduler(syncService, alerts, HolidayProperties().apply { serviceKey = "test" })

    @Test
    fun `partial failure alerts even when sync service catches upstream failure`() {
        `when`(syncService.syncUpcomingYears()).thenReturn(
            listOf(HolidayYearSync(2026, HolidaySyncStatus.UPDATED), HolidayYearSync(2027, HolidaySyncStatus.FAILED)),
        )
        scheduler.syncUpcomingYears()
        verify(alerts).notify(ErrorAlertKind.HOLIDAY_SYNC)
    }

    @Test
    fun `successful or unchanged sync does not alert`() {
        `when`(syncService.syncUpcomingYears()).thenReturn(listOf(HolidayYearSync(2026, HolidaySyncStatus.UNCHANGED)))
        scheduler.syncUpcomingYears()
        verifyNoInteractions(alerts)
    }
}
