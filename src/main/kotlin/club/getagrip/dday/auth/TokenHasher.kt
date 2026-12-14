package club.getagrip.dday.auth

import java.security.MessageDigest
import java.util.Base64

internal object TokenHasher {
    fun sha256(value: String): String {
        val digest = digest(value)
        val builder = StringBuilder(digest.size * 2)
        digest.forEach { byte ->
            builder.append("%02x".format(byte.toInt() and 0xff))
        }
        return builder.toString()
    }

    fun s256(value: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(digest(value))

    private fun digest(value: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
}
