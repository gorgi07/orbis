package ru.itmo.orb.web

import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import org.springframework.web.multipart.MultipartFile
import ru.itmo.orb.service.ImportService
import ru.itmo.orb.service.ImportHistoryService

@RestController
@RequestMapping("/api/imports")
class ImportApi(private val imports: ImportService, private val history: ImportHistoryService) {
    @PostMapping("/preview", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun preview(@RequestParam("file") file: MultipartFile) = imports.preview(file)

    @PostMapping(consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun execute(@RequestParam("file") file: MultipartFile): ResponseEntity<ru.itmo.orb.api.ImportResponse> {
        val result = imports.execute(file)
        return ResponseEntity.status(result.httpStatus).body(result.operation)
    }

    @GetMapping
    fun history(@RequestParam(defaultValue = "0") page: Int, @RequestParam(defaultValue = "15") size: Int) =
        history.history(page, size)
}
