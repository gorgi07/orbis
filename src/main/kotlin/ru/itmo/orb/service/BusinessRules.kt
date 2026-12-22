package ru.itmo.orb.service

import org.springframework.stereotype.Service
import ru.itmo.orb.model.*
import ru.itmo.orb.repository.*
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.hypot

/** Pure business predicates, independent of JPA and the order of insertion. */
object BusinessRules {
    private val whitespace = Regex("[\\s\\p{Z}]+")
    fun normalized(value: String): String = value.trim().replace(whitespace, " ").lowercase(Locale.ROOT)
    fun normalizedName(value: String?): String? = value?.let(::normalized)
    fun point(x: Long, y: Double): Point = Point(x, BigDecimal.valueOf(y).setScale(2, RoundingMode.HALF_UP))
    data class Point(val x: Long, val y: BigDecimal)
    data class Profile(
        val id: Int?, val name: String, val x: Int, val y: Double, val location: Long?,
        val height: Double, val weight: Double, val nationality: Country?, val eyes: Color?, val hair: Color?
    ) {
        val normalizedName = normalized(name)
        val position = point(x.toLong(), y)
    }

    data class Site(val id: Long?, val x: Long, val y: Double, val name: String?) {
        val canonicalName = normalizedName(name)
        val position = point(x, y)
        val sectorKey =
            Math.floorDiv(x, 1000L) to BigDecimal.valueOf(y).divide(BigDecimal("1000"), 0, RoundingMode.FLOOR)
    }

    enum class Level { FULL, PARTIAL, LIMITED, MINIMAL }

    fun level(p: Profile): Level = when {
        p.nationality != null && p.eyes != null && p.hair != null -> Level.FULL
        p.nationality != null -> Level.PARTIAL
        p.eyes != null || p.hair != null -> Level.LIMITED
        else -> Level.MINIMAL
    }

    fun profile(p: Person, location: Long? = p.location?.id) = Profile(
        p.id,
        p.name,
        p.coordinates.x,
        p.coordinates.y,
        location,
        p.height,
        p.weight,
        p.nationality,
        p.eyeColor,
        p.hairColor
    )

    fun site(l: Location) = Site(l.id, l.x, l.y.toString().toDouble(), l.name)
    private fun samePoint(a: Profile, b: Profile) = a.position == b.position
    private fun sameLocation(a: Profile, b: Profile) = a.location != null && a.location == b.location
    private fun inScope(a: Profile, b: Profile): Boolean = when (level(a)) {
        Level.FULL -> true
        Level.PARTIAL -> sameLocation(a, b) || (a.location == null && b.location == null && samePoint(a, b))
        Level.LIMITED -> hypot(a.x.toDouble() - b.x.toDouble(), a.y - b.y) <= 100.0
        Level.MINIMAL -> samePoint(a, b)
    }

    private fun <T> compatible(a: T?, b: T?) = a == null || b == null || a == b
    private fun near(a: Double, b: Double, limit: String) =
        BigDecimal.valueOf(a).subtract(BigDecimal.valueOf(b)).abs() <= BigDecimal(limit)

    fun duplicate(a: Profile, b: Profile): Boolean {
        if (a.normalizedName != b.normalizedName || !near(a.height, b.height, "2") || !near(
                a.weight,
                b.weight,
                "3"
            )
        ) return false
        if (!compatible(a.nationality, b.nationality) || !compatible(a.eyes, b.eyes) || !compatible(
                a.hair,
                b.hair
            )
        ) return false
        // Known colours must not contradict. A national match, a known colour match,
        // or minimal point-based evidence is required; null is never positive evidence.
        val evidence = (a.nationality != null && a.nationality == b.nationality) ||
                (a.eyes != null && a.eyes == b.eyes) || (a.hair != null && a.hair == b.hair) ||
                ((level(a) == Level.MINIMAL || level(b) == Level.MINIMAL) && samePoint(a, b))
        return evidence && (inScope(a, b) || inScope(b, a))
    }

    fun personConflict(a: Profile, b: Profile): String? = when {
        a.id != null && a.id == b.id -> null
        samePoint(a, b) && !sameLocation(a, b) -> "P-SPACE: координаты заняты объектом другой локации или без локации"
        duplicate(a, b) -> "P-IDENTITY: потенциальный дубликат профиля"
        else -> null
    }

    fun sameSite(a: Site, b: Site) = a.position == b.position && a.canonicalName == b.canonicalName
    fun locationConflict(a: Site, b: Site): String? = when {
        a.id != null && a.id == b.id -> null
        a.position == b.position -> "L-POINT: координаты локации уже заняты"
        a.name != null && b.name != null && a.canonicalName == b.canonicalName && a.sectorKey == b.sectorKey -> "L-SECTOR: название локации уже используется в секторе"
        else -> null
    }
}

@Service
class PersonUniquenessService(private val people: PersonRepository, private val locations: LocationRepository) {
    fun profiles() = people.findAll().map { BusinessRules.profile(it) }
    fun sites() = locations.findAll().map { BusinessRules.site(it) }
    fun checkPerson(candidate: BusinessRules.Profile, existing: Iterable<BusinessRules.Profile> = profiles()) {
        for (other in existing) BusinessRules.personConflict(candidate, other)
            ?.let { throw Conflict("$it (Person #${other.id ?: "новый"})") }
    }

    fun checkLocation(candidate: BusinessRules.Site, existing: Iterable<BusinessRules.Site> = sites()) {
        for (other in existing) BusinessRules.locationConflict(candidate, other)
            ?.let { throw Conflict("$it (Location #${other.id ?: "новая"})") }
    }

    fun checkReassignment(ids: Set<Int>, replacement: Long?) {
        if (ids.isEmpty()) return
        val all = profiles().map { if (it.id in ids) it.copy(location = replacement) else it }
        all.filter { it.id in ids }.forEach { checkPerson(it, all) }
    }
}
