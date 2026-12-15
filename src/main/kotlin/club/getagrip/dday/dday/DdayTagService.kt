package club.getagrip.dday.dday

import club.getagrip.dday.auth.AuthRejectedException
import club.getagrip.dday.auth.AuthService
import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class DdayTagService(
    private val tags: DdayTagRepository,
    private val auth: AuthService,
) {
    @Transactional(readOnly = true)
    fun list(): List<DdayTagResponse> = tags.list(auth.currentUser().id)

    @Transactional
    fun create(raw: String?): DdayTagResponse {
        val owner = auth.currentUser().id
        val tag = DdayTagResponse(UUID.randomUUID(), requireName(raw))
        rejectDuplicates { tags.insert(owner, tag.id, tag.name) }
        return tag
    }

    @Transactional
    fun rename(
        id: UUID,
        raw: String?,
    ): DdayTagResponse {
        val owner = auth.currentUser().id
        val name = requireName(raw)
        if (!rejectDuplicates { tags.rename(owner, id, name) }) throw tagNotFound()
        return DdayTagResponse(id, name)
    }

    @Transactional
    fun delete(id: UUID) {
        if (!tags.delete(auth.currentUser().id, id)) throw tagNotFound()
    }

    @Transactional(readOnly = true)
    fun assigned(dday: UUID): List<DdayTagResponse> {
        val owner = auth.currentUser().id
        if (!tags.existsDday(owner, dday, lock = false)) throw ddayNotFound()
        return tags.assigned(owner, dday)
    }

    @Transactional
    fun assign(
        dday: UUID,
        selection: List<UUID?>?,
    ): List<DdayTagResponse> {
        val owner = auth.currentUser().id
        if (!tags.existsDday(owner, dday, lock = true)) throw ddayNotFound()
        if (selection == null || selection.size > 10 || selection.any { it == null }) {
            throw AuthRejectedException(HttpStatus.BAD_REQUEST, "tagIds must contain up to 10 valid IDs")
        }
        val selected = selection.filterNotNull().distinct().sorted()
        if (selected.any { !tags.lockTag(owner, it) }) throw tagNotFound()
        tags.replaceAssignments(owner, dday, selected)
        return tags.assigned(owner, dday)
    }

    private fun requireName(raw: String?): String =
        raw?.trim()?.takeIf { it.isNotEmpty() && it.length <= 40 && it.none(Char::isISOControl) }
            ?: throw AuthRejectedException(HttpStatus.BAD_REQUEST, "name must contain 1 to 40 characters")

    private fun <T> rejectDuplicates(action: () -> T): T =
        try {
            action()
        } catch (_: DuplicateKeyException) {
            throw AuthRejectedException(HttpStatus.CONFLICT, "A tag with this name already exists")
        }

    private fun tagNotFound() = AuthRejectedException(HttpStatus.NOT_FOUND, "Tag was not found")

    private fun ddayNotFound() = AuthRejectedException(HttpStatus.NOT_FOUND, "D-Day was not found")
}
