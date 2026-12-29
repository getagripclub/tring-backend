package club.getagrip.tring.dday

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.util.UUID

internal data class StoredDdayTag(
    val id: UUID,
    val userId: UUID,
    val nameCiphertext: String,
    val color: String,
) {
    override fun toString(): String = "StoredDdayTag([redacted])"
}

@Repository
class DdayTagRepository(
    private val jdbc: JdbcClient,
) {
    // A serialized name mutation compares decrypted names even across AES key rotation.
    // Other mutations lock the same owner first to avoid racing account withdrawal.
    internal fun lockOwner(
        owner: UUID,
        exclusiveNameMutation: Boolean,
    ): Boolean =
        jdbc
            .sql("SELECT id FROM app_user WHERE id = :owner " + if (exclusiveNameMutation) "FOR NO KEY UPDATE" else "FOR KEY SHARE")
            .param("owner", owner)
            .query(UUID::class.java)
            .optional()
            .isPresent

    internal fun list(owner: UUID): List<StoredDdayTag> =
        jdbc
            .sql("SELECT id, user_id, name_ciphertext, color FROM dday_tag WHERE user_id = :owner")
            .param("owner", owner)
            .query { rs, _ -> rs.toTag() }
            .list()

    internal fun findOwned(
        owner: UUID,
        id: UUID,
    ): StoredDdayTag? =
        jdbc
            .sql("SELECT id, user_id, name_ciphertext, color FROM dday_tag WHERE user_id = :owner AND id = :id FOR UPDATE")
            .param("owner", owner)
            .param("id", id)
            .query { rs, _ -> rs.toTag() }
            .optional()
            .orElse(null)

    internal fun insert(tag: StoredDdayTag) {
        jdbc
            .sql("INSERT INTO dday_tag (id, user_id, name_ciphertext, color) VALUES (:id, :owner, :name, :color)")
            .param("id", tag.id)
            .param("owner", tag.userId)
            .param("name", tag.nameCiphertext)
            .param("color", tag.color)
            .update()
    }

    internal fun update(tag: StoredDdayTag): Boolean =
        jdbc
            .sql("UPDATE dday_tag SET name_ciphertext = :name, color = :color WHERE user_id = :owner AND id = :id")
            .param("name", tag.nameCiphertext)
            .param("color", tag.color)
            .param("owner", tag.userId)
            .param("id", tag.id)
            .update() == 1

    internal fun delete(
        owner: UUID,
        id: UUID,
    ): Boolean =
        jdbc
            .sql("DELETE FROM dday_tag WHERE user_id = :owner AND id = :id")
            .param("owner", owner)
            .param("id", id)
            .update() == 1

    internal fun existsDday(
        owner: UUID,
        id: UUID,
        lock: Boolean,
    ): Boolean =
        jdbc
            .sql("SELECT id FROM dday WHERE user_id = :owner AND id = :id" + if (lock) " FOR UPDATE" else "")
            .param("owner", owner)
            .param("id", id)
            .query(UUID::class.java)
            .optional()
            .isPresent

    internal fun lockTags(
        owner: UUID,
        ids: List<UUID>,
    ): Boolean =
        ids.isEmpty() ||
            jdbc
                .sql("SELECT id FROM dday_tag WHERE user_id = :owner AND id IN (:ids) ORDER BY id FOR KEY SHARE")
                .param("owner", owner)
                .param("ids", ids)
                .query(UUID::class.java)
                .list()
                .size == ids.size

    internal fun assigned(
        owner: UUID,
        dday: UUID,
    ): List<StoredDdayTag> =
        jdbc
            .sql(
                """
                SELECT t.id, t.user_id, t.name_ciphertext, t.color
                FROM dday_tag t JOIN dday_tag_assignment a ON a.user_id = t.user_id AND a.tag_id = t.id
                WHERE t.user_id = :owner AND a.dday_id = :dday
                """.trimIndent(),
            ).param("owner", owner)
            .param("dday", dday)
            .query { rs, _ -> rs.toTag() }
            .list()

    internal fun replaceAssignments(
        owner: UUID,
        dday: UUID,
        ids: List<UUID>,
    ) {
        jdbc
            .sql("DELETE FROM dday_tag_assignment WHERE user_id = :owner AND dday_id = :dday")
            .param("owner", owner)
            .param("dday", dday)
            .update()
        for (id in ids) {
            jdbc
                .sql("INSERT INTO dday_tag_assignment (user_id, dday_id, tag_id) VALUES (:owner, :dday, :tag)")
                .param("owner", owner)
                .param("dday", dday)
                .param("tag", id)
                .update()
        }
    }

    private fun ResultSet.toTag(): StoredDdayTag =
        StoredDdayTag(
            id = getObject("id", UUID::class.java),
            userId = getObject("user_id", UUID::class.java),
            nameCiphertext = getString("name_ciphertext"),
            color = getString("color"),
        )
}
