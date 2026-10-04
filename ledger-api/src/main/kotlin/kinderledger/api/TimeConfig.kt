package kinderledger.api

import kinderledger.api.ledger.LedgerProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

/** One clock for "now" and "today" in the ledger's zone (D-53). Tests can replace it. */
@Configuration
class TimeConfig {
    @Bean
    fun clock(properties: LedgerProperties): Clock = Clock.system(properties.zone)
}
