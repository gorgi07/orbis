package ru.itmo.orb.repository

import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import ru.itmo.orb.model.ImportOperation
import ru.itmo.orb.model.ImportStatus

interface ImportOperationRepository : JpaRepository<ImportOperation, Long> {
    fun findAllByOrderByIdDesc(pageable: Pageable): Page<ImportOperation>
    fun findByUserUsernameOrderByIdDesc(username: String, pageable: Pageable): Page<ImportOperation>
    fun findByStatus(status: ImportStatus): List<ImportOperation>
}
