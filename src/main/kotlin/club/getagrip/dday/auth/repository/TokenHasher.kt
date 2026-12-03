package club.getagrip.dday.auth.repository

import java.security.MessageDigest

internal object TokenHasher {
    fun sha256(value: String): String {
        val digest =
            MessageDigest
                .getInstance("SHA-256")
                .digest(value.toByteArray(Charsets.UTF_8))
        val builder = StringBuilder(digest.size * 2)
        digest.forEach { byte ->
            builder.append("%02x".format(byte.toInt() and 0xff))
        }
        return builder.toString()
    }
}
