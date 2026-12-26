package tring.testsupport

import club.getagrip.tring.auth.OAuthIdentityVerifier
import club.getagrip.tring.auth.StubOAuthIdentityVerifier
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean

/**
 * Registered from the test classpath so SpringApplicationBuilder runs pick up the stub
 * even when component scanning does not see test classes. The bean method is conditional,
 * and the verifier component is not also a @Component, so this is the only registration.
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "tring.auth.oauth", name = ["verifier"], havingValue = "stub")
class StubOAuthAutoConfiguration {
    @Bean
    fun oauthIdentityVerifier(): OAuthIdentityVerifier = StubOAuthIdentityVerifier()
}
