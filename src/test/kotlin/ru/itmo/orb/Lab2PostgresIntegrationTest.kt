package ru.itmo.orb

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import ru.itmo.orb.api.PersonInput
import ru.itmo.orb.model.*
import ru.itmo.orb.repository.*
import ru.itmo.orb.service.*
import java.util.UUID
import java.util.concurrent.*
import kotlin.random.Random
import kotlin.test.*

/** Opt-in: requires an isolated PostgreSQL database from jmeter/compose.yaml. Never run on Helios. */
@SpringBootTest
@ActiveProfiles("local")
@EnabledIfEnvironmentVariable(named="ORBIS_TEST_DB_URL",matches="jdbc:postgresql://(localhost|127\\.0\\.0\\.1):[0-9]+/orbis_lab2_test")
class Lab2PostgresIntegrationTest {
    companion object {
        @JvmStatic @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url") { System.getenv("ORBIS_TEST_DB_URL") }
            registry.add("spring.datasource.username") { System.getenv("ORBIS_TEST_DB_USER") ?: "orbis_test" }
            registry.add("spring.datasource.password") { System.getenv("ORBIS_TEST_DB_PASSWORD") ?: "orbis_test_only" }
            registry.add("orbis.mutations.isolation") { "SERIALIZABLE" }
            registry.add("orbis.mutations.attempts") { "3" }
        }
    }
    @Autowired lateinit var txManager: PlatformTransactionManager
    @Autowired lateinit var uniqueness: PersonUniquenessService
    @Autowired lateinit var imports: ImportService
    @Autowired lateinit var history: ImportHistoryService
    @Autowired lateinit var people: PersonRepository
    @Autowired lateinit var locations: LocationRepository
    @Autowired lateinit var personService: PersonService
    private lateinit var prefix: String
    private var x=0
    @BeforeEach fun setup(){prefix="it-${UUID.randomUUID()}";x=Random.nextInt(1_100_000_000,1_900_000_000);actor("alice","ADMIN")}
    @AfterEach fun clear(){SecurityContextHolder.clearContext()}
    private fun actor(name:String,role:String) { SecurityContextHolder.getContext().authentication=UsernamePasswordAuthenticationToken(name,"unused",listOf(SimpleGrantedAuthority("ROLE_$role"))) }
    private fun file(vararg rows:String)=MockMultipartFile("file","$prefix.toml","application/toml",("schemaVersion = 1\n"+rows.joinToString("\n")).toByteArray())
    private fun row(name:String,coord:Int,location:Boolean=false)="""
        [[people]]
        name = "$name"
        height = 180
        weight = 75
        eyeColor = "BLUE"
        hairColor = "RED"
        nationality = "USA"
        [people.coordinates]
        x = $coord
        y = 1.0
    """.trimIndent()+if(location) "\n[people.location]\nx = $x\ny = 2.0\nname = \"$prefix-loc\"\n" else "\n"
    @Test fun `a later duplicate rolls back earlier people and nested locations but retains failed history`() {
        val r=imports.execute(file(row(prefix,x,true),row(prefix,x,true)))
        assertEquals(409,r.httpStatus);assertEquals(ImportStatus.FAILED,r.operation.status);assertNull(r.operation.importedCount)
        assertFalse(people.findAll().any{it.name==prefix});assertFalse(locations.findAll().any{it.name=="$prefix-loc"})
        assertTrue(history.history(0,100).operations.content.any{it.id==r.operation.id && it.status==ImportStatus.FAILED})
    }
    @Test fun `atomic valid import reuses location and enforces history scopes`() {
        actor("bob","USER")
        val r=imports.execute(file(row(prefix,x,true),row("$prefix-b",x+1,true)))
        assertEquals(201,r.httpStatus);assertEquals(2,r.operation.importedCount)
        assertEquals(2,people.findAll().count{it.name.startsWith(prefix)})
        assertEquals(1,locations.findAll().count{it.name=="$prefix-loc"})
        val own=history.history(0,100);assertFalse(own.allUsers);assertTrue(own.operations.content.all{it.username=="bob"})
        actor("alice","ADMIN");val all=history.history(0,100);assertTrue(all.allUsers);assertTrue(all.operations.content.any{it.id==r.operation.id && it.username=="bob"})
    }
    @Test fun `concurrent identical create accepts one only`() {
        val pool=Executors.newFixedThreadPool(2);val barrier=CyclicBarrier(2)
        try {
            val tasks=(0..1).map { i->pool.submit(Callable {
                actor(if(i==0)"alice" else "bob",if(i==0)"ADMIN" else "USER")
                try { barrier.await(15,TimeUnit.SECONDS);personService.create(PersonInput(prefix,x+i,0.0,Color.BLUE,Color.RED,null,180.0,75.0,Country.USA),UUID.randomUUID().toString());true }
                catch(_:Conflict){false} finally {SecurityContextHolder.clearContext()}
            }) }
            assertEquals(1,tasks.count{it.get(45,TimeUnit.SECONDS)})
            assertEquals(1,people.findAll().count{it.name==prefix})
        } finally {pool.shutdownNow()}
    }
    @Test fun `controlled write skew across three isolation levels`() {
        // Both transactions read the same predicate before either inserts.
        // This bypasses retries intentionally to observe the raw isolation semantics.
        for (level in listOf(TransactionDefinition.ISOLATION_READ_COMMITTED,
            TransactionDefinition.ISOLATION_REPEATABLE_READ,TransactionDefinition.ISOLATION_SERIALIZABLE)) {
            val name="$prefix-level-$level";val barrier=CyclicBarrier(2);val pool=Executors.newFixedThreadPool(2)
            val tx=TransactionTemplate(txManager).apply { isolationLevel=level }
            try {
                val outcomes=(0..1).map { i->pool.submit(Callable {
                    try {
                        tx.executeWithoutResult {
                            val candidate=Person(name=name,coordinates=Coordinates(x+i,level.toDouble()),height=180.0,weight=75.0,
                                eyeColor=Color.BLUE,hairColor=Color.RED,nationality=Country.USA)
                            uniqueness.checkPerson(BusinessRules.profile(candidate))
                            barrier.await(15,TimeUnit.SECONDS)
                            people.saveAndFlush(candidate)
                        };true
                    } catch(ex:Exception) {
                        if(generateSequence(ex as Throwable){it.cause}.filterIsInstance<java.sql.SQLException>().any{it.sqlState=="40001"}) false else throw ex
                    }
                }) }
                val committed=outcomes.count{it.get(45,TimeUnit.SECONDS)}
                val expected=if(level==TransactionDefinition.ISOLATION_SERIALIZABLE)1 else 2
                assertEquals(expected,committed,"Isolation $level")
                assertEquals(expected,people.findAll().count{it.name==name})
            } finally {
                pool.shutdownNow()
                people.deleteAll(people.findAll().filter{it.name==name})
            }
        }
    }

}
