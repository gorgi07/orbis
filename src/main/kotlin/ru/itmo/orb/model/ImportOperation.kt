package ru.itmo.orb.model

import jakarta.persistence.*
import java.time.Instant

enum class Role { USER, ADMIN }
enum class ImportStatus { IN_PROGRESS, SUCCESS, FAILED }

@Entity
@Table(name = "person_lab_import_operations")
class ImportOperation(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "user_id", nullable = false)
    var user: AppUser = AppUser(),
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 16)
    var status: ImportStatus = ImportStatus.IN_PROGRESS,
    @Column(name = "imported_count") var importedCount: Int? = null,
    @Column(name = "file_name", nullable = false, length = 255) var fileName: String = "",
    @Column(name = "started_at", nullable = false) var startedAt: Instant = Instant.now(),
    @Column(name = "finished_at") var finishedAt: Instant? = null,
    @Column(name = "error_message", length = 1000) var errorMessage: String? = null
)
