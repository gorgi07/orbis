package ru.itmo.orb.service

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import java.sql.SQLException

/** Each retry starts a fresh transaction and repeats the complete read/check/write unit. */
@Component
class MutationTransactions(
    manager: PlatformTransactionManager,
    private val jdbc: JdbcTemplate,
    @Value("\${orbis.mutations.isolation:SERIALIZABLE}") isolation: String,
    @Value("\${orbis.mutations.attempts:3}") private val attempts: Int
) {
    private val pessimistic = isolation == "READ_COMMITTED_LOCKED"
    private val log = LoggerFactory.getLogger(javaClass)
    private val template = TransactionTemplate(manager).apply {
        isolationLevel = when (isolation) {
            "READ_COMMITTED", "READ_COMMITTED_LOCKED" -> TransactionDefinition.ISOLATION_READ_COMMITTED
            "REPEATABLE_READ" -> TransactionDefinition.ISOLATION_REPEATABLE_READ
            "SERIALIZABLE" -> TransactionDefinition.ISOLATION_SERIALIZABLE
            else -> error("Unsupported ORBIS_ISOLATION: $isolation")
        }
    }

    init {
        require(attempts in 1..10)
    }

    private data class Result<T>(val value: T)

    fun <T> write(action: () -> T): T {
        check(!TransactionSynchronizationManager.isActualTransactionActive()) { "Mutation must own its transaction" }
        repeat(attempts) { attempt ->
            try {
                return requireNotNull(template.execute {
                    // Optional experimental pessimistic coordination, not a database business constraint.
                    // A transaction-scoped advisory lock serializes all catalog mutations in this schema.
                    if (pessimistic) jdbc.execute("SELECT pg_advisory_xact_lock(hashtext(current_schema()), 182550821)")
                    Result(action())
                }).value
            } catch (ex: RuntimeException) {
                val state = retryState(ex) ?: throw ex
                log.info(
                    "ORBIS_TX_CONFLICT sqlstate={} attempt={} exhausted={}",
                    state,
                    attempt + 1,
                    attempt == attempts - 1
                )
                if (attempt == attempts - 1) throw Conflict("Конфликт транзакций. Повторите операцию")
                try {
                    Thread.sleep(15L * (attempt + 1))
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt(); throw Conflict("Операция прервана")
                }
            }
        }
        error("Unreachable")
    }

    private fun retryState(ex: Throwable): String? = generateSequence(ex) { it.cause }
        .filterIsInstance<SQLException>().map { it.sqlState }.firstOrNull { it == "40001" || it == "40P01" }
}
