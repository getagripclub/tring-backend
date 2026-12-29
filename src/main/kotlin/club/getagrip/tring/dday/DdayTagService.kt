package club.getagrip.tring.dday

import club.getagrip.tring.auth.AuthenticationRequiredException
import club.getagrip.tring.crypto.DdayCryptoException
import club.getagrip.tring.crypto.DdayNameCrypto
import club.getagrip.tring.crypto.DdayTagNameIndex
import org.postgresql.util.PSQLException
import org.postgresql.util.PSQLState
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

@Service
class DdayTagService(
    private val tags: DdayTagRepository,
    private val authenticatedScope: AuthenticatedDdayScope,
    private val crypto: DdayNameCrypto,
    private val nameIndex: DdayTagNameIndex,
) {
    @Transactional(readOnly = true)
    fun list(): List<DdayTagResponse> = tags.list(authenticatedScope.bind()).responses()

    @Transactional
    fun create(request: DdayTagCreateRequest): DdayTagResponse {
        val name = requireName(request.name)
        val color = requireColor(request.color)
        val owner = lockOwner()
        val id = UUID.randomUUID()
        rejectDuplicate {
            tags.insert(StoredDdayTag(id, owner, crypto.encryptTagName(owner, id, name), nameIndex.hash(owner, name), color))
        }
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
        val owner = lockOwner()
        val current = tags.findOwned(owner, id) ?: throw DdayTagNotFoundException()
        val existingName = current.verifiedName()
        val name = replacementName ?: existingName
        val color = replacementColor ?: current.color
        val nameChanged = name != existingName
        if (nameChanged || color != current.color) {
            val hash = if (nameChanged) nameIndex.hash(owner, name) else current.nameHash
            // Reject a committed occupied target before updating the unique index.
            // The constraint still decides races for previously unused names.
            if (nameChanged && tags.existsOtherName(owner, id, hash)) throw DuplicateDdayTagNameException()
            val updated =
                current.copy(
                    nameCiphertext = if (nameChanged) crypto.encryptTagName(owner, id, name) else current.nameCiphertext,
                    nameHash = hash,
                    color = color,
                )
            if (!rejectDuplicate { tags.update(updated, nameChanged) }) throw DdayTagNotFoundException()
        }
        return DdayTagResponse(id, name, color)
    }

    @Transactional
    fun delete(id: UUID) {
        if (!tags.delete(lockOwner(), id)) throw DdayTagNotFoundException()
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
        val owner = lockOwner()
        // Acquire owner, D-Day, then selected tag locks. DELETE of a tag waits for the
        // selected key lock, and concurrent replacements serialize on their D-Day row.
        if (!tags.existsDday(owner, dday, lock = true)) throw DdayNotFoundException()
        if (!tags.lockTags(owner, ids)) throw DdayTagNotFoundException()
        tags.replaceAssignments(owner, dday, ids)
        return tags.assigned(owner, dday).responses()
    }

    private fun lockOwner(): UUID {
        val owner = authenticatedScope.bind()
        if (!tags.lockOwner(owner)) throw AuthenticationRequiredException()
        return owner
    }

    private fun <T> rejectDuplicate(action: () -> T): T =
        try {
            action()
        } catch (ex: DataIntegrityViolationException) {
            val cause = ex.mostSpecificCause as? PSQLException
            if (cause != null && cause.sqlState == PSQLState.UNIQUE_VIOLATION.state &&
                cause.serverErrorMessage?.constraint == "uq_dday_tag_owner_name_hash"
            ) {
                throw DuplicateDdayTagNameException()
            }
            throw ex
        }

    private fun StoredDdayTag.verifiedName(): String {
        val name = crypto.decryptTagName(userId, id, nameCiphertext)
        if (!MessageDigest.isEqual(nameHash, nameIndex.hash(userId, name))) throw DdayCryptoException()
        return name
    }

    private fun List<StoredDdayTag>.responses(): List<DdayTagResponse> =
        map { DdayTagResponse(it.id, it.verifiedName(), it.color) }
            .sortedWith(compareBy({ it.name }, { it.id.toString() }))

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
