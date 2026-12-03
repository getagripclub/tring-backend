package club.getagrip.dday.common.error

import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException

@RestControllerAdvice
class RequestExceptionHandler {
    @ExceptionHandler(RequestRejectedException::class)
    fun rejected(ex: RequestRejectedException): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(ex.status).body(mapOf("error" to (ex.message ?: "Request was rejected")))

    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun invalid(ex: MethodArgumentNotValidException): ResponseEntity<Map<String, String>> {
        val message =
            ex.bindingResult.fieldErrors
                .joinToString("; ") { error ->
                    "${error.field} ${error.defaultMessage ?: "is invalid"}"
                }.ifBlank { "Request is invalid" }
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(mapOf("error" to message))
    }

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun unreadable(): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(HttpStatus.BAD_REQUEST).body(mapOf("error" to "Request body is invalid"))

    @ExceptionHandler(MethodArgumentTypeMismatchException::class)
    fun typeMismatch(ex: MethodArgumentTypeMismatchException): ResponseEntity<Map<String, String>> {
        val name = ex.name.takeIf { it.isNotBlank() } ?: "value"
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(mapOf("error" to "$name is invalid"))
    }
}
