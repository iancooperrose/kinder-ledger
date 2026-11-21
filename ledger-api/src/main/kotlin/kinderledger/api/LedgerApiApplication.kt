package kinderledger.api

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication
import kinderledger.api.ops.InitDataRepo
import kotlin.system.exitProcess

@SpringBootApplication
@ConfigurationPropertiesScan
class LedgerApiApplication

fun main(args: Array<String>) {
    // `init` creates the data repo and exits, before Spring starts (see InitDataRepo).
    if (args.firstOrNull() == "init") exitProcess(InitDataRepo.run(args.drop(1)))
    runApplication<LedgerApiApplication>(*args)
}
