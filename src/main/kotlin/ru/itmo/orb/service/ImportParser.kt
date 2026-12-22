package ru.itmo.orb.service

import org.springframework.stereotype.Component
import org.springframework.web.multipart.MultipartFile
import org.tomlj.Toml
import org.tomlj.TomlTable
import ru.itmo.orb.api.*
import ru.itmo.orb.model.*
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

@Component
class ImportParser {
    companion object {
        const val MAX_BYTES = 5 * 1024 * 1024;
        const val MAX_RECORDS = 5000
    }

    fun parse(file: MultipartFile): ImportPreview {
        if (file.isEmpty || file.size > MAX_BYTES) throw InvalidInput("Размер файла: от 1 байта до 5 МБ")
        if (!file.originalFilename.orEmpty()
                .endsWith(".toml", ignoreCase = true)
        ) throw InvalidInput("Требуется файл .toml")
        val text = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(file.bytes)).toString()
        } catch (_: Exception) {
            throw InvalidInput("Не удалось прочитать файл в UTF-8")
        }
        return parse(text)
    }

    fun parse(text: String): ImportPreview {
        if (text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) throw InvalidInput("Файл превышает 5 МБ")
        val doc = Toml.parse(text)
        if (doc.hasErrors()) throw InvalidInput("TOML: ${doc.errors().first().toString().take(500)}")
        keys(doc, setOf("schemaVersion", "people"), "Файл")
        if (doc.get("schemaVersion") != 1L) throw InvalidInput("schemaVersion должен быть равен 1")
        val records = try {
            doc.getArray("people")
        } catch (_: Exception) {
            null
        }
            ?: throw InvalidInput("Требуется массив people ([[people]])")
        if (records.size() !in 1..MAX_RECORDS) throw InvalidInput("Количество записей: 1–$MAX_RECORDS")
        val people = (0 until records.size()).map { i ->
            try {
                parsePerson(records.get(i) as? TomlTable ?: throw InvalidInput("Ожидается таблица"))
            } catch (ex: InvalidInput) {
                throw InvalidInput("Запись ${i + 1}: ${ex.message}")
            }
        }
        return ImportPreview(1, people.size, people)
    }

    private fun keys(t: TomlTable, allowed: Set<String>, prefix: String) {
        val unknown = t.keySet() - allowed
        if (unknown.isNotEmpty()) throw InvalidInput("$prefix: неизвестные поля ${unknown.sorted().joinToString()}")
    }

    private fun string(t: TomlTable, key: String, required: Boolean = true): String? {
        val v = t.get(key) ?: if (required) throw InvalidInput("$key: обязательное поле") else return null
        if (v !is String || v.isBlank() || v.length > 200) throw InvalidInput("$key: непустая строка до 200 символов")
        return v.trim()
    }

    private fun integer(t: TomlTable, key: String): Long =
        t.get(key) as? Long ?: throw InvalidInput("$key: требуется целое число")

    private fun number(t: TomlTable, key: String): Double {
        val n = t.get(key)
        if (n !is Long && n !is Double) throw InvalidInput("$key: требуется число")
        return (n as Number).toDouble()
            .also { if (!it.isFinite()) throw InvalidInput("$key: число должно быть конечным") }
    }

    private inline fun <reified E : Enum<E>> enumValue(t: TomlTable, key: String): E? {
        val s = string(t, key, false) ?: return null
        return enumValues<E>().firstOrNull { it.name == s }
            ?: throw InvalidInput("$key: допустимые значения ${enumValues<E>().joinToString { it.name }}")
    }

    private fun table(t: TomlTable, key: String, required: Boolean): TomlTable? {
        val v = t.get(key) ?: if (required) throw InvalidInput("$key: обязательная таблица") else return null
        return v as? TomlTable ?: throw InvalidInput("$key: ожидается таблица")
    }

    private fun parsePerson(t: TomlTable): ImportPerson {
        keys(
            t,
            setOf("name", "height", "weight", "eyeColor", "hairColor", "nationality", "coordinates", "location"),
            "Person"
        )
        val coords = requireNotNull(table(t, "coordinates", true))
        keys(coords, setOf("x", "y"), "coordinates")
        val x = integer(coords, "x")
        if (x !in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) throw InvalidInput("coordinates.x: вне диапазона Int")
        val loc = table(t, "location", false)?.let {
            keys(it, setOf("x", "y", "name"), "location")
            val y = number(it, "y").toFloat()
            if (!y.isFinite()) throw InvalidInput("location.y: вне диапазона Float")
            LocationInput(integer(it, "x"), y, string(it, "name", false))
        }
        val height = number(t, "height");
        val weight = number(t, "weight")
        if (height <= 0) throw InvalidInput("height: должен быть больше нуля")
        if (weight <= 0) throw InvalidInput("weight: должен быть больше нуля")
        return ImportPerson(
            requireNotNull(string(t, "name")),
            height,
            weight,
            enumValue<Color>(t, "eyeColor"),
            enumValue<Color>(t, "hairColor"),
            enumValue<Country>(t, "nationality"),
            ImportCoordinates(x.toInt(), number(coords, "y")),
            loc
        )
    }
}
