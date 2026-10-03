package kinderledger.domain

import java.nio.file.Path
import java.time.LocalDate
import java.util.UUID

object TestSupport {
    val root: Path = Path.of(System.getProperty("kinderledger.root") ?: error("kinderledger.root not set"))
    val seed: Path = root.resolve("wip/export/kinder-ledger.csv")

    private var counter = 0L
    fun id(): UUID = UUID(0x0000_0000_0000_7000L, (++counter) or Long.MIN_VALUE)

    fun row(
        date: String,
        amount: String,
        owner: Owner = Owner.CONNOR,
        type: AccountType = AccountType.SPENDING,
        description: String = "Test",
        kind: Kind = if (amount.startsWith("-")) Kind.WITHDRAWAL else Kind.DEPOSIT,
        status: Status = Status.POSTED,
        balance: String = "0.00",
    ) = LedgerRow(id(), LocalDate.parse(date), description, Money.of(amount), Money.of(balance), owner, type, kind, null, status)

    const val V2_HEADER = "id,date,description,amount,balance,owner,type,kind,rate,status\r\n"
}
