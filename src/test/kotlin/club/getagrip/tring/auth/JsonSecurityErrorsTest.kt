package club.getagrip.tring.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.InsufficientAuthenticationException
import tools.jackson.databind.json.JsonMapper

class JsonSecurityErrorsTest {
    @Test
    fun `unauthorized and forbidden are json`() {
        val mapper = JsonMapper.builder().build()
        val request = MockHttpServletRequest()
        val unauthorized = MockHttpServletResponse()
        JsonSecurityErrors.unauthorized.commence(
            request,
            unauthorized,
            InsufficientAuthenticationException("none"),
        )
        assertThat(unauthorized.status).isEqualTo(401)
        assertThat(unauthorized.contentType).contains("application/json")
        val unauthorizedBody = mapper.readTree(unauthorized.contentAsString)
        assertThat(unauthorizedBody.path("code").asString()).isEqualTo("AUTHENTICATION_REQUIRED")
        assertThat(unauthorizedBody.path("message").asString()).isEqualTo("Authentication is required")
        assertThat(unauthorizedBody.path("error").asString()).isEqualTo("Authentication is required")

        val forbidden = MockHttpServletResponse()
        JsonSecurityErrors.forbidden.handle(request, forbidden, AccessDeniedException("no"))
        assertThat(forbidden.status).isEqualTo(403)
        assertThat(forbidden.contentType).contains("application/json")
        val forbiddenBody = mapper.readTree(forbidden.contentAsString)
        assertThat(forbiddenBody.path("code").asString()).isEqualTo("FORBIDDEN")
        assertThat(forbiddenBody.path("message").asString()).isEqualTo("Forbidden")
        assertThat(forbiddenBody.path("error").asString()).isEqualTo("Forbidden")
    }
}
