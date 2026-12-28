package club.getagrip.tring.error

import org.springframework.http.HttpStatus

/**
 * A deliberately public API failure. Pass only a predefined, safe message;
 * never wrap an arbitrary exception message here.
 */
abstract class ApiException protected constructor(
    val status: HttpStatus,
    val publicMessage: String,
    val code: String,
) : RuntimeException(publicMessage)
