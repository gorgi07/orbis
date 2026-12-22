package ru.itmo.orb

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import ru.itmo.orb.model.Location
import ru.itmo.orb.service.BusinessRules
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LocationPointRoundingTest {
    @ParameterizedTest
    @CsvSource("1.005, 1.01, 1.00", "-1.005, -1.01, -1.00")
    fun `L-POINT rounds decimal Float ties away from zero`(tie: Float, rounded: Float, adjacent: Float) {
        val candidate = BusinessRules.site(Location(id = 1L, x = 100L, y = tie, name = "Center"))
        val matchingPoint = BusinessRules.site(Location(id = 2L, x = 100L, y = rounded))
        val adjacentPoint = BusinessRules.site(Location(id = 3L, x = 100L, y = adjacent))

        assertEquals("L-POINT", BusinessRules.locationConflict(candidate, matchingPoint)?.substringBefore(':'))
        assertNull(BusinessRules.locationConflict(candidate, adjacentPoint))
    }
}
