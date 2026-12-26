package club.getagrip.tring.crypto

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.util.Base64
import java.util.UUID

class DdayNameCryptoTest {
    private val a = "1:" + "ab".repeat(32)
    private val b = "2:" + "cd".repeat(32)
    private val user = UUID.randomUUID()
    private val id = UUID.randomUUID()

    @Test
    fun `randomized authenticated ciphertext is bound to its owner and record`() {
        val crypto = DdayNameCrypto.fromKeyring(a)
        val name = "병원 예약 🗓️"
        val first = crypto.encrypt(user, id, name)
        val second = crypto.encrypt(user, id, name)
        assertThat(first).isNotEqualTo(second).doesNotContain(name)
        assertThat(crypto.decrypt(user, id, first)).isEqualTo(name)
        assertThatThrownBy { crypto.decrypt(UUID.randomUUID(), id, first) }.isInstanceOf(DdayCryptoException::class.java)
        assertThatThrownBy { crypto.decrypt(user, UUID.randomUUID(), first) }.isInstanceOf(DdayCryptoException::class.java)
        val bytes = Base64.getDecoder().decode(first)
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        for (invalid in listOf("plaintext", Base64.getEncoder().encodeToString(bytes))) {
            assertThatThrownBy { crypto.decrypt(user, id, invalid) }
                .isInstanceOf(DdayCryptoException::class.java)
                .hasMessage("D-Day cryptography failed")
        }
    }

    @Test
    fun `deploy retained key before primary switch and restore both versions after restart`() {
        val old = DdayNameCrypto.fromKeyring(a).encrypt(user, id, "old")
        val prepared = DdayNameCrypto.fromKeyring("$a,$b")
        val rotated = DdayNameCrypto.fromKeyring("$b,$a")
        val fresh = rotated.encrypt(user, id, "new")
        assertThat(prepared.decrypt(user, id, fresh)).isEqualTo("new")
        assertThat(rotated.decrypt(user, id, old)).isEqualTo("old")
        val restarted = DdayNameCrypto.fromKeyring("$b,$a")
        assertThat(restarted.decrypt(user, id, fresh)).isEqualTo("new")
        assertThat(restarted.decrypt(user, id, old)).isEqualTo("old")
        assertThatThrownBy { DdayNameCrypto.fromKeyring(b).decrypt(user, id, old) }.isInstanceOf(DdayCryptoException::class.java)
    }

    @Test
    fun `missing invalid and duplicate key configurations fail closed without showing secret`() {
        for (invalid in listOf("", "invalid-key-canary", "$a,$a", "$a,2:" + "ab".repeat(32), "2147483648:" + "cd".repeat(32))) {
            assertThatThrownBy { DdayNameCrypto.fromKeyring(invalid) }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("TRING_DDAY_KEYRING")
                .hasMessageNotContaining("invalid-key-canary")
                .hasMessageNotContaining("ab".repeat(32))
        }
    }
}
