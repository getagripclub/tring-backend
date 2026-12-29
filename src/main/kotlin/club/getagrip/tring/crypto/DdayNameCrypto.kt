package club.getagrip.tring.crypto

import com.google.crypto.tink.Aead
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.aead.AeadConfig2026
import com.google.crypto.tink.aead.AesGcmKey
import com.google.crypto.tink.aead.AesGcmParameters
import com.google.crypto.tink.util.SecretBytes
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import java.security.GeneralSecurityException
import java.util.Base64
import java.util.HexFormat
import java.util.UUID

class DdayCryptoException : RuntimeException("D-Day cryptography failed")

/** The primary Tink key encrypts; all retained keys can decrypt. Never log key configuration. */
class DdayNameCrypto internal constructor(
    private val aead: Aead,
) {
    fun encrypt(
        userId: UUID,
        id: UUID,
        name: String,
    ): String = encryptName(name, aad(userId, id))

    fun decrypt(
        userId: UUID,
        id: UUID,
        ciphertext: String,
    ): String = decryptName(ciphertext, aad(userId, id))

    fun encryptTagName(
        userId: UUID,
        tagId: UUID,
        name: String,
    ): String = encryptName(name, tagAad(userId, tagId))

    fun decryptTagName(
        userId: UUID,
        tagId: UUID,
        ciphertext: String,
    ): String = decryptName(ciphertext, tagAad(userId, tagId))

    private fun encryptName(
        name: String,
        associatedData: ByteArray,
    ): String =
        safely {
            val bytes = name.toByteArray(Charsets.UTF_8)
            try {
                Base64.getEncoder().encodeToString(aead.encrypt(bytes, associatedData))
            } finally {
                bytes.fill(0)
            }
        }

    private fun decryptName(
        ciphertext: String,
        associatedData: ByteArray,
    ): String =
        safely {
            val bytes = aead.decrypt(Base64.getDecoder().decode(ciphertext), associatedData)
            try {
                bytes.toString(Charsets.UTF_8)
            } finally {
                bytes.fill(0)
            }
        }

    private fun aad(
        userId: UUID,
        id: UUID,
    ): ByteArray = "tring:dday:name:v1:$userId:$id".toByteArray(Charsets.UTF_8)

    private fun tagAad(
        userId: UUID,
        tagId: UUID,
    ): ByteArray = "tring:dday-tag:name:v1:$userId:$tagId".toByteArray(Charsets.UTF_8)

    private inline fun <T> safely(operation: () -> T): T =
        try {
            operation()
        } catch (_: GeneralSecurityException) {
            throw DdayCryptoException()
        } catch (_: IllegalArgumentException) {
            throw DdayCryptoException()
        }

    companion object {
        const val LEGACY = 0
        const val ENCRYPTED = 1

        /** Primary first: positive-key-id:64-hex-digits[,old-id:old-key]. No implicit key creation. */
        internal fun fromKeyring(configured: String): DdayNameCrypto {
            val configuration = AeadConfig2026.get()
            val parameters =
                AesGcmParameters
                    .builder()
                    .setKeySizeBytes(32)
                    .setIvSizeBytes(12)
                    .setTagSizeBytes(16)
                    .setVariant(AesGcmParameters.Variant.TINK)
                    .build()
            val keyPattern = Regex("([1-9][0-9]{0,9}):([0-9a-fA-F]{64})")
            val entries = configured.trim().split(',')
            val ids = mutableSetOf<Int>()
            val secrets = mutableSetOf<String>()
            val builder = KeysetHandle.newBuilder().setConfiguration(configuration)
            try {
                require(entries.size in 1..64)
                entries.forEachIndexed { index, value ->
                    val match = requireNotNull(keyPattern.matchEntire(value))
                    val id = requireNotNull(match.groupValues[1].toIntOrNull())
                    val hex = match.groupValues[2].lowercase()
                    require(ids.add(id) && secrets.add(hex))
                    val bytes = HexFormat.of().parseHex(hex)
                    try {
                        val key =
                            AesGcmKey
                                .builder()
                                .setParameters(parameters)
                                .setKeyBytes(SecretBytes.copyFrom(bytes, InsecureSecretKeyAccess.get()))
                                .setIdRequirement(id)
                                .build()
                        val entry = KeysetHandle.importKey(key).withFixedId(id)
                        if (index == 0) entry.makePrimary()
                        builder.addEntry(entry)
                    } finally {
                        bytes.fill(0)
                    }
                }
                return DdayNameCrypto(builder.build().getPrimitive(configuration, Aead::class.java))
            } catch (_: GeneralSecurityException) {
                throw IllegalStateException("TRING_DDAY_KEYRING is invalid")
            } catch (_: IllegalArgumentException) {
                throw IllegalStateException("TRING_DDAY_KEYRING is required and must contain valid unique key IDs and AES-256 keys")
            }
        }
    }
}

@Configuration(proxyBeanMethods = false)
class DdayNameCryptoConfiguration {
    @Bean
    fun ddayNameCrypto(environment: Environment): DdayNameCrypto =
        DdayNameCrypto.fromKeyring(environment.getProperty("tring.crypto.keyring").orEmpty())
}
