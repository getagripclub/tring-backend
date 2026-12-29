package club.getagrip.tring.dday

import club.getagrip.tring.auth.AuthenticationRequiredException
import club.getagrip.tring.crypto.DdayNameCrypto
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.util.Locale
import java.util.UUID

@Service
class DdayTagService(
    private val tags: DdayTagRepository,
    private val authenticatedScope: AuthenticatedDdayScope,
    private val crypto: DdayNameCrypto,
) {
    @Transactional(readOnly = true)
    fun list(): List<DdayTagResponse> = tags.list(authenticatedScope.bind()).responses()

    @Transactional
    fun create(request: DdayTagCreateRequest): DdayTagResponse {
        val name = requireName(request.name)
        val color = requireColor(request.color)
        val owner = lockOwner(exclusiveNameMutation = true)
        requireUniqueName(owner, name)
        val id = UUID.randomUUID()
        tags.insert(StoredDdayTag(id, owner, crypto.encryptTagName(owner, id, name), color))
        return DdayTagResponse(id, name, color)
    }

    @Transactional
    fun update(
        id: UUID,
        request: DdayTagPatchRequest,
    ): DdayTagResponse {
        if (!request.nameSpecified && !request.colorSpecified) throw EmptyDdayTagPatchException()
        val replacementName = if (request.nameSpecified) requireName(request.name) else null
        val replacementColor = if (request.colorSpecified) requireColor(request.color) else null
        val owner = lockOwner(exclusiveNameMutation = request.nameSpecified)
        val current = tags.findOwned(owner, id) ?: throw DdayTagNotFoundException()
        val existingName = crypto.decryptTagName(owner, id, current.nameCiphertext)
        if (replacementName != null && replacementName != existingName) {
            requireUniqueName(owner, replacementName, except = id)
        }
        val name = replacementName ?: existingName
        val color = replacementColor ?: current.color
        val updated =
            current.copy(
                nameCiphertext = if (name == existingName) current.nameCiphertext else crypto.encryptTagName(owner, id, name),
                color = color,
            )
        if (updated != current && !tags.update(updated)) throw DdayTagNotFoundException()
        return DdayTagResponse(id, name, color)
    }

    @Transactional
    fun delete(id: UUID) {
        if (!tags.delete(lockOwner(exclusiveNameMutation = false), id)) throw DdayTagNotFoundException()
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun assigned(dday: UUID): List<DdayTagResponse> {
        val owner = authenticatedScope.bind()
        if (!tags.existsDday(owner, dday, lock = false)) throw DdayNotFoundException()
        return tags.assigned(owner, dday).responses()
    }

    @Transactional
    fun assign(
        dday: UUID,
        selection: List<UUID?>?,
    ): List<DdayTagResponse> {
        if (selection == null || selection.size > MAX_ASSIGNMENTS || selection.any { it == null }) {
            throw InvalidDdayTagAssignmentException()
        }
        val ids = selection.filterNotNull().distinct()
        val owner = lockOwner(exclusiveNameMutation = false)
        // Acquire owner, D-Day, then selected tag locks. DELETE of a tag waits for the
        // selected key lock, and concurrent replacements serialize on their D-Day row.
        if (!tags.existsDday(owner, dday, lock = true)) throw DdayNotFoundException()
        if (!tags.lockTags(owner, ids)) throw DdayTagNotFoundException()
        tags.replaceAssignments(owner, dday, ids)
        return tags.assigned(owner, dday).responses()
    }

    private fun lockOwner(exclusiveNameMutation: Boolean): UUID {
        val owner = authenticatedScope.bind()
        if (!tags.lockOwner(owner, exclusiveNameMutation)) throw AuthenticationRequiredException()
        return owner
    }

    private fun requireUniqueName(
        owner: UUID,
        name: String,
        except: UUID? = null,
    ) {
        if (tags.list(owner).any { it.id != except && crypto.decryptTagName(owner, it.id, it.nameCiphertext) == name }) {
            throw DuplicateDdayTagNameException()
        }
    }

    private fun List<StoredDdayTag>.responses(): List<DdayTagResponse> =
        map {
            DdayTagResponse(it.id, crypto.decryptTagName(it.userId, it.id, it.nameCiphertext), it.color)
        }.sortedWith(compareBy({ it.name }, { it.id.toString() }))

    private fun requireName(raw: String?): String =
        raw?.trim()?.takeIf {
            it.isNotEmpty() && it.length <= MAX_NAME_LENGTH && it.none(Char::isISOControl) &&
                Charsets.UTF_8.newEncoder().canEncode(it)
        } ?: throw InvalidDdayTagNameException()

    private fun requireColor(raw: String?): String =
        raw?.takeIf(COLOR_PATTERN::matches)?.uppercase(Locale.ROOT) ?: throw InvalidDdayTagColorException()

    private companion object {
        const val MAX_NAME_LENGTH = 40
        const val MAX_ASSIGNMENTS = 10
        val COLOR_PATTERN = Regex("#[0-9A-Fa-f]{6}")
    }
}
