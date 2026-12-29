package club.getagrip.tring.crypto

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.mock.env.MockEnvironment
import java.util.HexFormat
import java.util.UUID

class DdayTagNameIndexTest {
    private val owner = UUID.fromString("11111111-1111-4111-8111-111111111111")
    private val key = "ab".repeat(32)

    @Test
    fun `blind index is stable and domain and owner separated`() {
        val index = DdayTagNameIndex.fromKey(key)
        val hash = index.hash(owner, "Tag")
        assertThat(HexFormat.of().formatHex(hash)).isEqualTo("43044ea95181fe677fd2511a635ba066fc71fbebd17eff4adc3fa6ebfca9e3a4")
        assertThat(
            HexFormat.of().formatHex(index.keyMarker()),
        ).isEqualTo("3572643a178368e09a5619239fbd362af317feefcc3e38dd9b3db194f4c05983")
        assertThat(index.hash(owner, "Tag")).isEqualTo(DdayTagNameIndex.fromKey(key.uppercase()).hash(owner, "Tag"))
        assertThat(index.hash(owner, "Tag")).isNotEqualTo(index.hash(UUID.randomUUID(), "Tag"))
        assertThat(hash).isNotEqualTo(index.hash(owner, "tag")).isNotEqualTo(index.keyMarker())
        assertThat(hash).isNotEqualTo(DdayTagNameIndex.fromKey("ef".repeat(32)).hash(owner, "Tag"))
    }

    @Test
    fun `invalid missing and AES reused index keys fail without revealing key material`() {
        for (invalid in listOf("", "invalid-key-canary", "ab".repeat(31), "ab".repeat(33))) {
            assertThatThrownBy { DdayTagNameIndex.fromKey(invalid) }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("TRING_TAG_NAME_INDEX_KEY")
                .hasMessageNotContaining("invalid-key-canary")
                .hasMessageNotContaining("ab".repeat(31))
        }
        val environment =
            MockEnvironment()
                .withProperty("tring.crypto.keyring", "1:" + "cd".repeat(32) + ",2:" + key + "\n")
                .withProperty("tring.crypto.tag-name-index-key", key.uppercase())
        assertThatThrownBy { DdayTagNameIndexConfiguration().ddayTagNameIndex(environment) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("must differ")
            .hasMessageNotContaining(key)
    }
}
