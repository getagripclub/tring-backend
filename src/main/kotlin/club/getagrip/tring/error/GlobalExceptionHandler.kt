package club.getagrip.tring.error

import club.getagrip.tring.holiday.KasiApiException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.AuthenticationException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.context.request.WebRequest
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler

@RestControllerAdvice
class GlobalExceptionHandler : ResponseEntityExceptionHandler() {
    @ExceptionHandler(ApiException::class)
    fun expected(ex: ApiException): ResponseEntity<ApiError> = ResponseEntity.status(ex.status).body(ApiError(ex.code, ex.publicMessage))

    @ExceptionHandler(KasiApiException::class)
    fun upstream(ex: KasiApiException): ResponseEntity<ApiError> {
        logFailure(ex)
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(ApiError("UPSTREAM_UNAVAILABLE", "Holiday service is unavailable"))
    }

    @ExceptionHandler(Exception::class)
    fun unexpected(
        ex: Exception,
        request: WebRequest,
    ): ResponseEntity<Any>? {
        // Security exceptions must reach Spring Security's entry point / access-denied handler.
        if (ex is AuthenticationException || ex is AccessDeniedException) throw ex
        return handleExceptionInternal(ex, null, HttpHeaders.EMPTY, HttpStatus.INTERNAL_SERVER_ERROR, request)
    }

    // Preserve framework statuses and protocol headers (e.g. 405 Allow),
    // but never return its exception details / rejected input.
    override fun handleExceptionInternal(
        ex: Exception,
        body: Any?,
        headers: HttpHeaders,
        statusCode: HttpStatusCode,
        request: WebRequest,
    ): ResponseEntity<Any>? {
        val error =
            if (statusCode.is5xxServerError) {
                logFailure(ex)
                systemError
            } else {
                when (ex) {
                    is MethodArgumentNotValidException -> {
                        ApiError("INVALID_REQUEST", validationMessage(ex))
                    }

                    is HttpMessageNotReadableException -> {
                        ApiError("INVALID_REQUEST", "Request body is invalid")
                    }

                    is MethodArgumentTypeMismatchException -> {
                        ApiError("INVALID_REQUEST", "${safeField(ex.name)} is invalid")
                    }

                    else -> {
                        val status = HttpStatus.resolve(statusCode.value())
                        ApiError(status?.name ?: "REQUEST_REJECTED", status?.reasonPhrase ?: "Request was rejected")
                    }
                }
            }
        return super.handleExceptionInternal(ex, error, headers, statusCode, request)
    }

    private fun validationMessage(ex: MethodArgumentNotValidException): String =
        ex.bindingResult.fieldErrors
            .joinToString("; ") { error ->
                val message = error.defaultMessage?.takeIf { it in safeValidationMessages } ?: "is invalid"
                "${safeField(error.field)} $message"
            }.ifBlank { "Request is invalid" }

    private fun safeField(name: String): String = name.takeIf { it in publicFields } ?: "value"

    private fun logFailure(ex: Exception) {
        // The exception or cause may contain credentials, SQL parameters or user data.
        // Record only the exception category. The 5xx filter still sends its sanitized alert.
        log.error("Request processing failed ({})", ex.javaClass.simpleName)
    }

    private companion object {
        val log = LoggerFactory.getLogger(GlobalExceptionHandler::class.java)
        val systemError = ApiError("INTERNAL_SERVER_ERROR", "Internal server error")

        // Fail closed for future DTO fields and interpolated validation messages.
        val publicFields =
            setOf("name", "date", "id", "year", "month", "page", "size", "sort", "provider", "token", "nonce", "idToken", "refreshToken")
        val safeValidationMessages = setOf("is required", "is invalid", "must be at most 100 characters")
    }
}
