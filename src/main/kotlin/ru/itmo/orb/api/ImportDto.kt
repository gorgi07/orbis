package ru.itmo.orb.api

import ru.itmo.orb.model.*
import java.time.Instant

data class ImportPerson(
    val name: String, val height: Double, val weight: Double,
    val eyeColor: Color?, val hairColor: Color?, val nationality: Country?,
    val coordinates: ImportCoordinates, val location: LocationInput?
)

data class ImportCoordinates(val x: Int, val y: Double)
data class ImportPreview(val schemaVersion: Int, val count: Int, val people: List<ImportPerson>)
data class ImportResponse(
    val id: Long, val username: String, val status: ImportStatus,
    val importedCount: Int?, val fileName: String, val startedAt: Instant,
    val finishedAt: Instant?, val errorMessage: String?
)

data class ImportHistoryResponse(val allUsers: Boolean, val operations: PageResponse<ImportResponse>)

fun ImportOperation.toResponse() = ImportResponse(
    requireNotNull(id), user.username, status, importedCount,
    fileName, startedAt, finishedAt, errorMessage
)
