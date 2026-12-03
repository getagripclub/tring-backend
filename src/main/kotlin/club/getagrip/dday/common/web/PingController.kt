package club.getagrip.dday.common.web

import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

@RestController
class PingController {
    @GetMapping("/ping")
    fun ping(): Map<String, String> = mapOf("status" to "ok")
}
