package ru.itmo.orb.service

import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.orm.ObjectOptimisticLockingFailureException
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.multipart.MultipartFile
import ru.itmo.orb.api.*
import ru.itmo.orb.model.*
import ru.itmo.orb.repository.*
import java.time.Instant

@Service
class ImportHistoryService(private val operations: ImportOperationRepository, private val users: AppUserRepository) {
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    fun start(fileName: String): Long {
        val user = users.findByUsername(currentActor()) ?: throw NotFound("Пользователь не найден")
        return requireNotNull(operations.saveAndFlush(ImportOperation(user = user, fileName = fileName)).id)
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    fun fail(id: Long, message: String): ImportResponse {
        val op = operations.findById(id).orElseThrow { NotFound("Операция не найдена") }
        if (op.status == ImportStatus.IN_PROGRESS) {
            op.status = ImportStatus.FAILED; op.importedCount = null
            op.finishedAt = Instant.now(); op.errorMessage = message.take(1000)
        }
        return op.toResponse()
    }

    @Transactional(readOnly = true)
    fun history(page: Int, size: Int): ImportHistoryResponse {
        if (page < 0 || size !in 1..100) throw InvalidInput("Некорректные параметры страницы")
        val admin =
            SecurityContextHolder.getContext().authentication?.authorities?.any { it.authority == "ROLE_ADMIN" } == true
        val p = PageRequest.of(page, size)
        val data = if (admin) operations.findAllByOrderByIdDesc(p) else operations.findByUserUsernameOrderByIdDesc(
            currentActor(),
            p
        )
        return ImportHistoryResponse(admin, data.map { it.toResponse() }.toPageResponse())
    }

    @Transactional
    fun recoverInterrupted() {
        operations.findByStatus(ImportStatus.IN_PROGRESS).forEach {
            it.status = ImportStatus.FAILED; it.importedCount = null; it.finishedAt = Instant.now()
            it.errorMessage = "Операция прервана перезапуском сервера"
        }
    }
}

@Service
class ImportService(
    private val parser: ImportParser, private val history: ImportHistoryService,
    private val operations: ImportOperationRepository, private val people: PersonRepository,
    private val locations: LocationRepository, private val uniqueness: PersonUniquenessService,
    private val mutations: MutationTransactions, private val events: ChangePublisher
) {
    private val log = LoggerFactory.getLogger(javaClass)
    fun preview(file: MultipartFile) = parser.parse(file)
    data class Execution(val operation: ImportResponse, val httpStatus: Int)

    fun execute(file: MultipartFile): Execution {
        val filename = file.originalFilename.orEmpty().replace('\\', '/').substringAfterLast('/').take(255)
            .ifBlank { "import.toml" }
        val id = history.start(filename)
        return try {
            val parsed = parser.parse(file)
            Execution(mutations.write { persist(id, parsed) }, 201)
        } catch (ex: Exception) {
            // The write transaction has already rolled back, including newly created locations.
            val msg = when (ex) {
                is Conflict, is InvalidInput, is NotFound -> ex.message ?: "Ошибка импорта"
                is DataIntegrityViolationException, is ObjectOptimisticLockingFailureException -> "Конфликт сохранения данных"
                else -> {
                    log.error("Import #{} failed", id, ex); "Не удалось сохранить данные"
                }
            }
            val code = when (ex) {
                is Conflict, is DataIntegrityViolationException, is ObjectOptimisticLockingFailureException -> 409; is InvalidInput, is NotFound -> 422; else -> 500
            }
            Execution(history.fail(id, msg), code)
        }
    }

    private fun persist(id: Long, parsed: ImportPreview): ImportResponse {
        val profiles = uniqueness.profiles().toMutableList()
        val sites = uniqueness.sites().toMutableList()
        for ((i, row) in parsed.people.withIndex()) {
            try {
                val location = row.location?.let { l ->
                    val candidate = Location(x = l.x, y = l.y, name = l.name)
                    val site = BusinessRules.site(candidate)
                    val matches = sites.filter { BusinessRules.sameSite(site, it) }
                    if (matches.size > 1) throw Conflict("Неоднозначная существующая локация")
                    if (matches.size == 1) {
                        uniqueness.checkLocation(matches.single(), sites)
                        locations.getReferenceById(requireNotNull(matches.single().id))
                    } else {
                        uniqueness.checkLocation(site, sites)
                        locations.saveAndFlush(candidate).also { sites.add(BusinessRules.site(it)) }
                    }
                }
                val person = Person(
                    name = row.name,
                    coordinates = Coordinates(row.coordinates.x, row.coordinates.y),
                    eyeColor = row.eyeColor,
                    hairColor = row.hairColor,
                    location = location,
                    height = row.height,
                    weight = row.weight,
                    nationality = row.nationality
                )
                uniqueness.checkPerson(BusinessRules.profile(person), profiles)
                val saved = people.save(person)
                profiles.add(BusinessRules.profile(saved))
            } catch (ex: Conflict) {
                throw Conflict("Запись ${i + 1}: ${ex.message}")
            }
        }
        people.flush()
        val op = operations.findById(id).orElseThrow { NotFound("Операция не найдена") }
        op.status = ImportStatus.SUCCESS; op.importedCount = parsed.count; op.finishedAt =
            Instant.now(); op.errorMessage = null
        operations.flush()
        events.changed("PERSON", "bulk", "IMPORT")
        return op.toResponse()
    }
}
