package kinderledger.api.ledger

import org.springframework.boot.health.contributor.AbstractHealthIndicator
import org.springframework.boot.health.contributor.Health
import org.springframework.stereotype.Component

/** Readiness is DOWN until the ledger has loaded, and stays DOWN with the reason if loading failed (plan §4.1). */
@Component("ledger")
class LedgerHealthIndicator(private val loader: LedgerLoader) : AbstractHealthIndicator() {

    override fun doHealthCheck(builder: Health.Builder) {
        when (val state = loader.state) {
            is LedgerLoadState.Loaded -> builder.up()
                .withDetail("rows", state.rows)
                .withDetail("sha256", state.sha256)
                .withDetail("dataCommit", state.dataCommit ?: "none")
            is LedgerLoadState.Failed -> builder.down()
                .withDetail("reason", state.reason)
                .withDetail("errors", state.errors)
            LedgerLoadState.NotLoaded -> builder.outOfService().withDetail("reason", "ledger not loaded yet")
        }
    }
}
