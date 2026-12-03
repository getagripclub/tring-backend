package club.getagrip.dday.auth.service

import club.getagrip.dday.auth.domain.OAuthProvider
import club.getagrip.dday.auth.domain.OAuthProviderUnavailableException
import com.nimbusds.jose.JOSEException
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import java.security.interfaces.RSAPublicKey
import java.text.ParseException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

interface JwksKeySource {
    fun rsaKey(
        provider: OAuthProvider,
        kid: String,
        refresh: Boolean,
    ): RSAPublicKey?
}

class HttpJwksKeySource(
    private val restClient: RestClient,
    private val clock: Clock = Clock.systemUTC(),
    private val ttl: Duration = Duration.ofHours(1),
) : JwksKeySource {
    private val cache = ConcurrentHashMap<OAuthProvider, CacheEntry>()

    override fun rsaKey(
        provider: OAuthProvider,
        kid: String,
        refresh: Boolean,
    ): RSAPublicKey? {
        val url = provider.jwksUrl ?: return null
        val now = clock.instant()
        if (!refresh) {
            val current = cache[provider]
            if (current != null && current.expiresAt.isAfter(now)) {
                return current.keys[kid]
            }
        }
        val keys = fetch(url)
        cache[provider] = CacheEntry(keys, now.plus(ttl))
        return keys[kid]
    }

    private fun fetch(url: String): Map<String, RSAPublicKey> {
        val body =
            try {
                restClient
                    .get()
                    .uri(url)
                    .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                    .retrieve()
                    .body(String::class.java)
                    ?: throw OAuthProviderUnavailableException("JWKS response was empty")
            } catch (ex: RestClientResponseException) {
                throw OAuthProviderUnavailableException("JWKS request failed (${ex.statusCode.value()})")
            } catch (ex: OAuthProviderUnavailableException) {
                throw ex
            } catch (ex: RestClientException) {
                throw OAuthProviderUnavailableException("JWKS request failed (${ex.javaClass.simpleName})")
            }
        val parsed =
            try {
                JWKSet.parse(body)
            } catch (_: ParseException) {
                throw OAuthProviderUnavailableException("JWKS response was not a key set")
            }
        val keys = linkedMapOf<String, RSAPublicKey>()
        for (jwk in parsed.keys) {
            if (jwk !is RSAKey) {
                continue
            }
            val keyId = jwk.keyID?.takeIf { it.isNotBlank() } ?: continue
            val publicKey =
                try {
                    jwk.toRSAPublicKey()
                } catch (_: JOSEException) {
                    continue
                }
            keys[keyId] = publicKey
        }
        if (keys.isEmpty()) {
            throw OAuthProviderUnavailableException("JWKS contained no RSA keys")
        }
        return keys
    }

    private data class CacheEntry(
        val keys: Map<String, RSAPublicKey>,
        val expiresAt: Instant,
    )
}
