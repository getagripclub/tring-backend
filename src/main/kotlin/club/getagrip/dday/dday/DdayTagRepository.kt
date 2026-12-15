package club.getagrip.dday.dday

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.util.UUID

@Repository
class DdayTagRepository(
    private val jdbc: JdbcClient,
) {
    fun list(owner: UUID): List<DdayTagResponse> = query("SELECT id, name FROM dday_tag WHERE user_id = :owner ORDER BY name, id", owner)

    fun assigned(
        owner: UUID,
        dday: UUID,
    ): List<DdayTagResponse> =
        query(
            """
            SELECT t.id, t.name FROM dday_tag t JOIN dday_tag_assignment a
                ON a.user_id = t.user_id AND a.tag_id = t.id
            WHERE t.user_id = :owner AND a.dday_id = :dday
            ORDER BY t.name, t.id
            """.trimIndent(),
            owner,
            dday,
        )

    fun insert(
        owner: UUID,
        id: UUID,
        name: String,
    ) {
        jdbc
            .sql("INSERT INTO dday_tag (user_id, id, name) VALUES (:owner, :id, :name)")
            .param("owner", owner)
            .param("id", id)
            .param("name", name)
            .update()
    }

    fun rename(
        owner: UUID,
        id: UUID,
        name: String,
    ): Boolean =
        jdbc
            .sql("UPDATE dday_tag SET name = :name WHERE user_id = :owner AND id = :id")
            .param("owner", owner)
            .param("id", id)
            .param("name", name)
            .update() == 1

    fun delete(
        owner: UUID,
        id: UUID,
    ): Boolean =
        jdbc
            .sql("DELETE FROM dday_tag WHERE user_id = :owner AND id = :id")
            .param("owner", owner)
            .param("id", id)
            .update() == 1

    fun existsDday(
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

    fun lockTag(
        owner: UUID,
        id: UUID,
    ): Boolean =
        jdbc
            .sql("SELECT id FROM dday_tag WHERE user_id = :owner AND id = :id FOR UPDATE")
            .param("owner", owner)
            .param("id", id)
            .query(UUID::class.java)
            .optional()
            .isPresent

    fun replaceAssignments(
        owner: UUID,
        dday: UUID,
        tags: List<UUID>,
    ) {
        jdbc
            .sql("DELETE FROM dday_tag_assignment WHERE user_id = :owner AND dday_id = :dday")
            .param("owner", owner)
            .param("dday", dday)
            .update()
        for (tag in tags) {
            jdbc
                .sql("INSERT INTO dday_tag_assignment (user_id, dday_id, tag_id) VALUES (:owner, :dday, :tag)")
                .param("owner", owner)
                .param("dday", dday)
                .param("tag", tag)
                .update()
        }
    }

    private fun query(
        sql: String,
        owner: UUID,
        dday: UUID? = null,
    ): List<DdayTagResponse> {
        val statement = jdbc.sql(sql).param("owner", owner)
        if (dday != null) statement.param("dday", dday)
        return statement.query { rs, _ -> DdayTagResponse(rs.getObject("id", UUID::class.java), rs.getString("name")) }.list()
    }
}
