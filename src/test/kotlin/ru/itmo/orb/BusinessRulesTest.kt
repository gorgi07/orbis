package ru.itmo.orb

import org.junit.jupiter.api.Test
import ru.itmo.orb.model.Color
import ru.itmo.orb.model.Country
import ru.itmo.orb.service.BusinessRules as Rules
import kotlin.test.*

class BusinessRulesTest {
    private val full = Rules.Profile(1,"Alex Smith",0,0.0,1,180.0,75.0,Country.USA,Color.BLUE,Color.RED)
    @Test fun `global duplicate at inclusive boundaries and normalized name`() {
        val b=full.copy(id=2,name="  ALEX   smith  ",x=1000,location=2,height=182.0,weight=78.0)
        assertTrue(Rules.duplicate(full,b));assertTrue(Rules.duplicate(b,full))
        assertFalse(Rules.duplicate(full,b.copy(height=182.01)))
        assertFalse(Rules.duplicate(full,b.copy(hair=Color.YELLOW)))
    }
    @Test fun `partial scope and symmetry including unknown colors`() {
        val a=full.copy(hair=null,eyes=null)
        assertEquals(Rules.Level.PARTIAL,Rules.level(a))
        assertFalse(Rules.duplicate(a,a.copy(id=2,x=5,location=2)))
        assertTrue(Rules.duplicate(a,a.copy(id=2,x=5)))
        val b=full.copy(id=2,x=5,location=2)
        assertTrue(Rules.duplicate(a,b));assertTrue(Rules.duplicate(b,a))
    }
    @Test fun `limited profile radius and minimum evidence`() {
        val a=full.copy(nationality=null,hair=null)
        val b=a.copy(id=2,x=60,y=80.0,location=2)
        assertTrue(Rules.duplicate(a,b));assertFalse(Rules.duplicate(a,b.copy(y=80.01)))
        assertFalse(Rules.duplicate(a,b.copy(eyes=null,hair=Color.RED)))
        val minimal=a.copy(eyes=null)
        assertEquals(Rules.Level.MINIMAL,Rules.level(minimal))
        assertTrue(Rules.duplicate(minimal,minimal.copy(id=2,y=0.004)))
        assertFalse(Rules.duplicate(minimal,minimal.copy(id=2,x=1)))
    }
    @Test fun `point sharing only within the same non null location`() {
        val b=full.copy(id=2,name="Another",y=0.004)
        assertNull(Rules.personConflict(full,b))
        assertNotNull(Rules.personConflict(full,b.copy(location=2)))
        assertNotNull(Rules.personConflict(full,b.copy(location=null)))
        assertNotNull(Rules.personConflict(full.copy(location=null),b.copy(location=null)))
        assertNull(Rules.personConflict(full,full.copy(name="Changed")))
    }
    @Test fun `negative sectors and location name normalization`() {
        val a=Rules.Site(1,-1,-1.0,"Center")
        assertNotNull(Rules.locationConflict(a,Rules.Site(2,-999,-999.0," CENTER ")))
        assertNull(Rules.locationConflict(a,Rules.Site(2,0,-1.0,"Center")))
        assertNotNull(Rules.locationConflict(a,Rules.Site(2,-1,-1.004,null)))
        assertNull(Rules.locationConflict(a,Rules.Site(2,-2,-2.0,null)))
    }
}
