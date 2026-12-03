package dday.testsupport

import club.getagrip.dday.auth.StubOAuthIdentityVerifier
import club.getagrip.dday.auth.domain.OAuthIdentityVerifier
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean

@AutoConfiguration
@ConditionalOnProperty(prefix = "dday.auth.oauth", name = ["verifier"], havingValue = "stub")
class StubOAuthAutoConfiguration {
    @Bean
    fun oauthIdentityVerifier(): OAuthIdentityVerifier = StubOAuthIdentityVerifier()
}
