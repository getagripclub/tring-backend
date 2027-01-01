package club.getagrip.tring.status

import club.getagrip.tring.alert.DiscordErrorAlerts
import club.getagrip.tring.alert.ErrorAlertKind
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

@Component
internal class ModuleAlertListener(
    private val alerts: DiscordErrorAlerts,
) {
    @EventListener
    fun onTransition(event: ModuleTransition) {
        // Keep the existing EmailStartupAlert's explicit disabled/misconfigured notification only once.
        if (event.module == ModuleId.EMAIL && event.configurationFailure && !event.recovered) return
        val kind =
            if (event.module == ModuleId.HOLIDAY_SYNC && !event.recovered && !event.configurationFailure) {
                ErrorAlertKind.HOLIDAY_SYNC
            } else {
                ErrorAlertKind.valueOf("MODULE_${event.module.name}_${if (event.recovered) "RECOVERED" else "UNAVAILABLE"}")
            }
        // A failed webhook cannot notify itself; persist its transition in alert history, without recursion.
        alerts.notifyModule(kind, sendDiscord = event.module != ModuleId.DISCORD)
    }
}
