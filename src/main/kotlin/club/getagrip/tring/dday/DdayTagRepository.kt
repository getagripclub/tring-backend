package club.getagrip.tring.dday

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.util.UUID

internal data class StoredDdayTag(
    val id: UUID,
    val userId: UUID,
    val nameCiphertext: String,
    val nameHash: ByteArray,
    val color: String,
) {
    override fun toString(): String = "StoredDdayTag([redacted])"
}

@Repository
class DdayTagRepository(
    private val jdbc: JdbcClient,
) {
    // Lock the identity before child rows, matching the withdrawal cascade order.
    // The unique blind index, not an exclusive account lock, serializes equal names.
    internal fun lockOwner(owner: UUID): Boolean =
        jdbc
            .sql("SELECT id FROM app_user WHERE id = :owner FOR KEY SHARE")
            .param("owner", owner)
            .query(UUID::class.java)
            .optional()
            .isPresent

    internal fun list(owner: UUID): List<StoredDdayTag> =
        jdbc
            .sql("SELECT id, user_id, name_ciphertext, name_hash, color FROM dday_tag WHERE user_id = :owner")
            .param("owner", owner)
            .query { rs, _ -> rs.toTag() }
            .list()

    internal fun findOwned(
        owner: UUID,
        id: UUID,
    ): StoredDdayTag? =
        jdbc
            .sql("SELECT id, user_id, name_ciphertext, name_hash, color FROM dday_tag WHERE user_id = :owner AND id = :id FOR UPDATE")
            .param("owner", owner)
            .param("id", id)
            .query { rs, _ -> rs.toTag() }
            .optional()
            .orElse(null)

    // Plain MVCC read using the owner/name_hash unique index: do not take the
    // competing tag's row lock while this transaction already holds its own.
    internal fun existsOtherName(
        owner: UUID,
        id: UUID,
        nameHash: ByteArray,
    ): Boolean =
        jdbc
            .sql("SELECT EXISTS (SELECT 1 FROM dday_tag WHERE user_id = :owner AND name_hash = :hash AND id <> :id)")
            .param("owner", owner)
            .param("hash", nameHash)
            .param("id", id)
            .query(Boolean::class.java)
            .single()

    internal fun insert(tag: StoredDdayTag) {
        jdbc
            .sql("INSERT INTO dday_tag (id, user_id, name_ciphertext, name_hash, color) VALUES (:id, :owner, :name, :hash, :color)")
            .param("id", tag.id)
            .param("owner", tag.userId)
            .param("name", tag.nameCiphertext)
            .param("hash", tag.nameHash)
            .param("color", tag.color)
            .update()
    }

    internal fun update(
        tag: StoredDdayTag,
        nameChanged: Boolean,
    ): Boolean {
        val nameUpdate = if (nameChanged) ", name_ciphertext = :name, name_hash = :hash" else ""
        val statement =
            jdbc
                .sql("UPDATE dday_tag SET color = :color$nameUpdate WHERE user_id = :owner AND id = :id")
                .param("color", tag.color)
                .param("owner", tag.userId)
                .param("id", tag.id)
        if (nameChanged) statement.param("name", tag.nameCiphertext).param("hash", tag.nameHash)
        return statement.update() == 1
    }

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
                SELECT t.id, t.user_id, t.name_ciphertext, t.name_hash, t.color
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
            nameHash = getBytes("name_hash"),
            color = getString("color"),
        )
}
