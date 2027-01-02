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
    fun onStartup(event: ModuleStartupSummary) {
        val modules = event.snapshot.modules
        val kinds =
            buildList {
                add(ErrorAlertKind.MODULE_STARTUP_SUMMARY)
                modules.forEach { module ->
                    if (module.module == ModuleId.EMAIL && module.configuration != ConfigurationState.VALID) {
                        add(ErrorAlertKind.MAIL_SYSTEM_DISABLED)
                    } else if (module.unhealthy()) {
                        add(kind(ModuleTransition(module.module, false, module.configuration != ConfigurationState.VALID)))
                    }
                }
            }
        val content =
            modules.joinToString("\n", prefix = "[Tring] Startup module summary\n") {
                "${it.module}: ${it.configuration}/${it.configurationReason}; ${it.runtime}/${it.runtimeReason}"
            }
        alerts.notifyStartup(kinds, content)
    }

    @EventListener
    fun onTransition(event: ModuleTransition) {
        // A failed webhook cannot notify itself; persist its transition in alert history, without recursion.
        alerts.notifyModule(kind(event), sendDiscord = event.module != ModuleId.DISCORD)
    }

    private fun kind(event: ModuleTransition): ErrorAlertKind =
        if (event.module == ModuleId.HOLIDAY_SYNC && !event.recovered && !event.configurationFailure) {
            ErrorAlertKind.HOLIDAY_SYNC
        } else {
            ErrorAlertKind.valueOf("MODULE_${event.module.name}_${if (event.recovered) "RECOVERED" else "UNAVAILABLE"}")
        }
}
