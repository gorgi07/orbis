package ru.itmo.orb.config

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.ApplicationRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import ru.itmo.orb.model.Role
import ru.itmo.orb.repository.AppUserRepository
import ru.itmo.orb.service.*
import java.util.Locale

@Configuration
class Lab2Startup {
    @Bean
    fun lab2Runner(
        history: ImportHistoryService, startup: Lab2Maintenance,
        @Value("\${orbis.admin-users:}") admins: String
    ) = ApplicationRunner {
        history.recoverInterrupted()
        startup.promote(admins)
        startup.checkExisting()
    }
}

@Service
class Lab2Maintenance(private val users: AppUserRepository, private val uniqueness: PersonUniquenessService) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
    fun promote(config: String) {
        for (name in config.split(',').map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }) {
            val user = users.findByUsername(name)
            if (user == null) log.warn("Configured administrator '{}' not found; register it first and restart", name)
            else user.role = Role.ADMIN
        }
    }

    @Transactional(readOnly = true)
    fun checkExisting() {
        val people = uniqueness.profiles();
        val sites = uniqueness.sites()
        var conflicts = 0L
        for (i in people.indices) for (j in 0 until i) BusinessRules.personConflict(people[i], people[j])?.let {
            if (conflicts++ < 50) log.warn("Existing Person #{} / #{}: {}", people[i].id, people[j].id, it)
        }
        for (i in sites.indices) for (j in 0 until i) BusinessRules.locationConflict(sites[i], sites[j])?.let {
            if (conflicts++ < 50) log.warn("Existing Location #{} / #{}: {}", sites[i].id, sites[j].id, it)
        }
        if (conflicts > 0) log.warn(
            "Lab 1 data contains {} conflicting pairs. Data retained; correct them via normal editing/deletion.",
            conflicts
        )
    }
}
