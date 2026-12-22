package ru.itmo.orb

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.mock.web.MockMultipartFile
import ru.itmo.orb.service.ImportParser
import ru.itmo.orb.service.InvalidInput
import kotlin.test.*

class ImportParserTest {
    private val parser=ImportParser()
    private val valid="""
        schemaVersion = 1
        [[people]]
        name = "Test User"
        height = 180
        weight = 75.5
        [people.coordinates]
        x = -42
        y = 0.5
        [people.location]
        x = 100
        y = 10
        name = "Center"
    """.trimIndent()
    @Test fun `valid nested TOML and missing optional fields`() {
        val result=parser.parse(valid)
        assertEquals(1,result.count);assertEquals(-42,result.people.single().coordinates.x)
        assertEquals(100L,result.people.single().location?.x);assertNull(result.people.single().nationality)
    }
    @Test fun `strict schema and useful row number`() {
        val bad=valid.replace("height = 180","height = 0")
        assertContains(assertThrows<InvalidInput>{parser.parse(bad)}.message.orEmpty(),"Запись 1")
        assertThrows<InvalidInput>{parser.parse(valid.replace("height = 180","height = nan"))}
        assertThrows<InvalidInput>{parser.parse(valid.replace("height = 180","height = 180\nid = 9"))}
        assertThrows<InvalidInput>{parser.parse(valid.replace("x = -42","x = 2147483648"))}
        assertThrows<InvalidInput>{parser.parse(valid.replace("weight = 75.5","weight = 75.5\neyeColor = \"GREEN\""))}
        assertThrows<InvalidInput>{parser.parse("schemaVersion = 1\npeople = []")}
        assertThrows<InvalidInput>{parser.parse(valid.replace("schemaVersion = 1","schemaVersion = 2"))}
    }
    @Test fun `multipart file checks`() {
        assertThrows<InvalidInput>{parser.parse(MockMultipartFile("file","bad.txt","text/plain",valid.toByteArray()))}
        assertThrows<InvalidInput>{parser.parse(MockMultipartFile("file","bad.toml","text/plain",byteArrayOf(0xc3.toByte(),0x28)))}
    }
}
