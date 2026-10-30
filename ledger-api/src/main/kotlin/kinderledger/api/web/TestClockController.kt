package kinderledger.api.web

import io.swagger.v3.oas.annotations.Hidden
import kinderledger.api.AdjustableClock
import kinderledger.api.ledger.SystemEvents
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.LocalDateTime

data class ClockRequest(val at: LocalDateTime)
data class ClockView(val now: LocalDateTime)

private const val FIXED_CLOCK = "'\${ledger.clock.fixed:}' != ''"

/**
 * Moves the fixed ledger clock, for the Phase 10 E2E run only (D-81). It exists only when
 * `LEDGER_FIXED_CLOCK` is set, is admin-only (every non-GET is, D-30), and isn't in the OpenAPI contract.
 */
@Hidden
@RestController
@RequestMapping("/api/v1/test")
@ConditionalOnExpression(FIXED_CLOCK)
class TestClockController(private val clock: Clock) {

    @PutMapping("/clock")
    fun set(@RequestBody body: ClockRequest): ClockView {
        (clock as AdjustableClock).set(body.at)
        return ClockView(LocalDateTime.now(clock))
    }
}

/** A fixed clock in a real deployment would stop allowance and interest, so it's shouted about. */
@Component
@ConditionalOnExpression(FIXED_CLOCK)
class FixedClockWarning(private val clock: Clock, private val events: SystemEvents) : ApplicationRunner {
    override fun run(args: ApplicationArguments) {
        val message = "the ledger clock is fixed at ${LocalDateTime.now(clock)} (LEDGER_FIXED_CLOCK); test use only"
        LoggerFactory.getLogger(javaClass).warn(message)
        events.record("clock", "warning", message)
    }
}
