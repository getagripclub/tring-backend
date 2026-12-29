package club.getagrip.tring.crypto

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import java.nio.ByteBuffer
import java.util.HexFormat
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** A stable, independent HMAC key; changing the AES primary must not change equality. */
class DdayTagNameIndex private constructor(
    private val key: SecretKeySpec,
) {
    fun hash(
        owner: UUID,
        name: String,
    ): ByteArray {
        val bytes = name.toByteArray(Charsets.UTF_8)
        try {
            val mac = mac("tring:dday-tag:name-index:v1")
            mac.update(
                ByteBuffer
                    .allocate(16)
                    .putLong(owner.mostSignificantBits)
                    .putLong(owner.leastSignificantBits)
                    .array(),
            )
            return mac.doFinal(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    internal fun keyMarker(): ByteArray = mac("tring:dday-tag:name-index:key-check:v1").doFinal()

    private fun mac(domain: String): Mac =
        Mac.getInstance(ALGORITHM).apply {
            init(key)
            update(domain.toByteArray(Charsets.UTF_8))
            update(0.toByte())
        }

    companion object {
        private const val ALGORITHM = "HmacSHA256"
        private val KEY_PATTERN = Regex("[0-9a-fA-F]{64}")

        internal fun fromKey(configured: String): DdayTagNameIndex {
            check(KEY_PATTERN.matches(configured)) { "TRING_TAG_NAME_INDEX_KEY is required and must be 64 hex digits" }
            val bytes = HexFormat.of().parseHex(configured)
            try {
                return DdayTagNameIndex(SecretKeySpec(bytes, ALGORITHM))
            } finally {
                bytes.fill(0)
            }
        }
    }
}

@Configuration(proxyBeanMethods = false)
class DdayTagNameIndexConfiguration {
    @Bean
    fun ddayTagNameIndex(environment: Environment): DdayTagNameIndex {
        val configured = environment.getProperty("tring.crypto.tag-name-index-key").orEmpty()
        val aesKeys =
            environment
                .getProperty("tring.crypto.keyring")
                .orEmpty()
                .trim()
                .split(',')
        check(aesKeys.none { it.substringAfter(':', "").equals(configured, ignoreCase = true) && configured.isNotEmpty() }) {
            "TRING_TAG_NAME_INDEX_KEY must differ from the AES encryption keys"
        }
        return DdayTagNameIndex.fromKey(configured)
    }
}
