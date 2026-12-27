package club.getagrip.tring.error

import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import tools.jackson.databind.json.JsonMapper

@ExtendWith(OutputCaptureExtension::class)
class GlobalExceptionHandlerTest {
    private val mvc = MockMvcBuilders.standaloneSetup(FailingController()).setControllerAdvice(GlobalExceptionHandler()).build()
    private val mapper = JsonMapper.builder().build()

    @Test
    fun `public exception is returned using its deliberate status and message`() {
        val result = mvc.perform(get("/expected")).andReturn().response
        val body = mapper.readTree(result.contentAsString)
        assertThat(result.status).isEqualTo(409)
        assertThat(body.path("code").asString()).isEqualTo("EXPECTED")
        assertThat(body.path("message").asString()).isEqualTo("Please sign in again")
        assertThat(body.path("error").asString()).isEqualTo("Please sign in again")
    }

    @Test
    fun `unknown exception never publishes the exception or cause in response or log`(output: CapturedOutput) {
        val result = mvc.perform(get("/unexpected")).andReturn().response
        val body = mapper.readTree(result.contentAsString)
        assertThat(result.status).isEqualTo(500)
        assertThat(body.path("code").asString()).isEqualTo("INTERNAL_SERVER_ERROR")
        assertThat(body.path("message").asString()).isEqualTo("Internal server error")
        assertThat(body.path("error").asString()).isEqualTo("Internal server error")
        assertThat(result.contentAsString).doesNotContain("private-error-marker", "private-cause-marker", "IllegalStateException")
        assertThat(output.all).doesNotContain("private-error-marker", "private-cause-marker")
        assertThat(output.all).contains("Request processing failed (IllegalStateException)")
    }

    @Test
    fun `framework errors retain correct status and protocol headers`() {
        val missing = mvc.perform(get("/year")).andReturn().response
        assertThat(missing.status).isEqualTo(400)
        val malformed = mvc.perform(get("/year").param("year", "private-query-marker")).andReturn().response
        assertThat(malformed.status).isEqualTo(400)
        assertThat(malformed.contentAsString).doesNotContain("private-query-marker")
        val wrongMethod = mvc.perform(post("/year")).andReturn().response
        assertThat(wrongMethod.status).isEqualTo(405)
        assertThat(wrongMethod.getHeader("Allow")).contains("GET")
    }

    @Test
    fun `unapproved validation messages and framework reasons are never returned`() {
        val invalid =
            mvc
                .perform(post("/validate").contentType(MediaType.APPLICATION_JSON).content("""{"name":""}"""))
                .andReturn()
                .response
        assertThat(invalid.status).isEqualTo(400)
        assertThat(mapper.readTree(invalid.contentAsString).path("message").asString()).isEqualTo("name is invalid")
        assertThat(invalid.contentAsString).doesNotContain("private-validation-marker")

        val framework = mvc.perform(get("/framework-error")).andReturn().response
        assertThat(framework.status).isEqualTo(422)
        assertThat(framework.contentAsString).doesNotContain("private-framework-marker")
    }

    private class ExpectedException : ApiException(HttpStatus.CONFLICT, "Please sign in again", "EXPECTED")

    @RestController
    class FailingController {
        @GetMapping("/expected")
        fun expected(): String = throw ExpectedException()

        @GetMapping("/unexpected")
        fun unexpected(): String = throw IllegalStateException("private-error-marker", IllegalArgumentException("private-cause-marker"))

        @PostMapping("/validate")
        fun validate(
            @Valid @RequestBody input: ValidationInput,
        ): String = input.name

        @GetMapping("/framework-error")
        fun frameworkError(): String = throw ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "private-framework-marker")

        @GetMapping("/year")
        fun year(
            @RequestParam year: Int,
        ): Int = year
    }

    data class ValidationInput(
        @field:NotBlank(message = "private-validation-marker")
        val name: String,
    )
}
