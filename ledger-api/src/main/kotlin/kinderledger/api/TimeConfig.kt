package kinderledger.api

import kinderledger.api.ledger.LedgerProperties
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The ledger clock: "now" and "today" for allowance, interest and default dates, in the ledger's zone (D-53).
 * `ledger.clock.fixed` (a local date-time) gives an [AdjustableClock] for tests and the Phase 10 E2E run;
 * it's never set in production. Login tokens always use real time.
 */
@Configuration
class TimeConfig {
    @Bean
    fun clock(properties: LedgerProperties, @Value("\${ledger.clock.fixed:}") fixed: String): Clock =
        if (fixed.isBlank()) {
            Clock.system(properties.zone)
        } else {
            AdjustableClock(LocalDateTime.parse(fixed).atZone(properties.zone).toInstant(), properties.zone)
        }
}

/** A clock that stays where it's set. */
class AdjustableClock(@Volatile private var now: Instant, private val zone: ZoneId) : Clock() {
    fun set(instant: Instant) {
        now = instant
    }

    fun set(local: LocalDateTime) = set(local.atZone(zone).toInstant())

    override fun getZone(): ZoneId = zone
    override fun withZone(zone: ZoneId): Clock = Clock.fixed(now, zone)
    override fun instant(): Instant = now
}
