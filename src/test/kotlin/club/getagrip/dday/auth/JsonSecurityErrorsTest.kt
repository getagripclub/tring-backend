package club.getagrip.dday.auth

import club.getagrip.dday.auth.config.JsonSecurityErrors
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.InsufficientAuthenticationException

class JsonSecurityErrorsTest {
    @Test
    fun `unauthorized and forbidden are json`() {
        val request = MockHttpServletRequest()
        val unauthorized = MockHttpServletResponse()
        JsonSecurityErrors.unauthorized.commence(
            request,
            unauthorized,
            InsufficientAuthenticationException("none"),
        )
        assertThat(unauthorized.status).isEqualTo(401)
        assertThat(unauthorized.contentType).contains("application/json")
        assertThat(unauthorized.contentAsString).isEqualTo("""{"error":"Authentication is required"}""")

        val forbidden = MockHttpServletResponse()
        JsonSecurityErrors.forbidden.handle(request, forbidden, AccessDeniedException("no"))
        assertThat(forbidden.status).isEqualTo(403)
        assertThat(forbidden.contentType).contains("application/json")
        assertThat(forbidden.contentAsString).isEqualTo("""{"error":"Forbidden"}""")
    }
}
