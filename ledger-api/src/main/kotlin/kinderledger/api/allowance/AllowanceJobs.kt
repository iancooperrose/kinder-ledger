package kinderledger.api.allowance

import kinderledger.api.ledger.LedgerLoadState
import kinderledger.api.ledger.LedgerLoader
import kinderledger.api.ledger.LedgerProperties
import kinderledger.api.ledger.SystemEvents
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/** Runs catch-up only when the ledger is loaded; a failure is logged and recorded, never thrown. */
@Component
class CatchUpRunner(private val allowance: AllowanceService, private val loader: LedgerLoader, private val events: SystemEvents) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun run(trigger: String) {
        if (loader.state !is LedgerLoadState.Loaded) {
            log.warn("Catch-up ({}) skipped: ledger not loaded", trigger)
            return
        }
        try {
            allowance.catchUp(trigger = trigger)
        } catch (e: Exception) {
            log.error("Catch-up ({}) failed", trigger, e)
            runCatching { events.record("job", "failed", "catch-up ($trigger) failed: ${e.message}") }
        }
    }
}

/** Catch-up after the startup load (plan §4.1 step 7), unless held for go-live (`ledger.catch-up-on-start=false`). */
@Component
@Order(10)
class StartupCatchUp(private val runner: CatchUpRunner, private val properties: LedgerProperties) : ApplicationRunner {
    override fun run(args: ApplicationArguments) {
        if (properties.catchUpOnStart) runner.run("startup")
    }
}

/** Sunday 00:05 and hourly, in the ledger's zone (D-44). Off in tests (`ledger.scheduling.enabled=false`). */
@Configuration
@EnableScheduling
@ConditionalOnProperty("ledger.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class AllowanceSchedule(private val runner: CatchUpRunner) {

    @Scheduled(cron = SUNDAY_CRON, zone = "\${ledger.zone}")
    fun sunday() = runner.run("sunday")

    @Scheduled(cron = HOURLY_CRON, zone = "\${ledger.zone}")
    fun hourly() = runner.run("hourly")

    companion object {
        const val SUNDAY_CRON = "0 5 0 * * SUN"
        const val HOURLY_CRON = "0 17 * * * *"
    }
}
