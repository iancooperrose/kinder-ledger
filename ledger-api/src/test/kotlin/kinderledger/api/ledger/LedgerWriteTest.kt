package kinderledger.api.ledger

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kinderledger.api.ApiHarness
import kinderledger.domain.Account
import kinderledger.domain.AccountType.SAVINGS
import kinderledger.domain.AccountType.SPENDING
import kinderledger.domain.BalanceCalculator
import kinderledger.domain.Kind
import kinderledger.domain.LedgerOrdering
import kinderledger.domain.LedgerRow
import kinderledger.domain.LedgerValidator
import kinderledger.domain.Money
import kinderledger.domain.Owner.CONNOR
import kinderledger.domain.Owner.ELIZABETH
import kinderledger.domain.Owner.KATHLEEN
import kinderledger.domain.Status
import kinderledger.domain.csv.CsvLedgerCodec
import kinderledger.domain.csv.LedgerFile
import org.eclipse.jgit.api.Git
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.jdbc.core.simple.JdbcClient
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.LocalDate
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Write path, data-repo commits and edit history (plan §4.2, Phase 3 tests). */
class LedgerWriteTest {

    @TempDir
    lateinit var tmp: Path
    private lateinit var data: Path
    private lateinit var ctx: ConfigurableApplicationContext
    private val csv get() = data.resolve("kinder-ledger.csv")
    private val writer get() = ctx.getBean(LedgerWriter::class.java)
    private val jdbc get() = ctx.getBean(JdbcClient::class.java)

    @BeforeEach
    fun start() {
        ApiHarness.resetDatabase()
        data = ApiHarness.createDataRepo(tmp.resolve("data"))
        ctx = ApiHarness.start(data)
    }

    /** Parity after every test: the database equals the source of truth, which is valid (R-22). */
    @AfterEach
    fun parityAndStop() {
        try {
            val file = CsvLedgerCodec.read(Files.readString(csv)).shouldBeInstanceOf<LedgerFile.V2>()
            LedgerValidator.validate(file.rows).shouldBeEmpty()
            dbRows() shouldBe file.rows.map { it.value }
        } finally {
            ctx.close()
        }
    }

    private fun dbRows() = ctx.getBean(LedgerRepository::class.java).findAll()
    private fun csvText() = Files.readString(csv)
    private fun commits() = ApiHarness.commitCount(data)
    private fun auditCount() = jdbc.sql("select count(*) from audit_event").query(Long::class.java).single()
    private fun balancesOf(rows: List<LedgerRow>, account: Account) = rows.filter { it.account == account }.map { it.id to it.balance }

    private fun deposit(date: String, amount: String, owner: kinderledger.domain.Owner = ELIZABETH, type: kinderledger.domain.AccountType = SPENDING, description: String = "Gift (test)") =
        LedgerOperation.Insert(NewEntry(LocalDate.parse(date), description, Money.of(amount), owner, type, if (amount.startsWith("-")) Kind.WITHDRAWAL else Kind.DEPOSIT))

    private fun write(vararg ops: LedgerOperation, ack: Boolean = false) = writer.write(WriteRequest("ian", ops.toList(), ack))

    @Test
    fun `create adds the row in date order, recomputes that account, commits, and records history`() {
        val before = dbRows()
        val result = write(deposit("2026-09-20", "20.00"))
        val row = result.rows.single()
        val after = dbRows()

        // Position: after every row with an earlier-or-equal key, before every later one (plan §2).
        val i = after.indexOfFirst { it.id == row.id }
        LedgerOrdering.compare(after[i - 1].date, after[i - 1].account, row.date, row.account) shouldBeLessThanOrEqual 0
        LedgerOrdering.compare(row.date, row.account, after[i + 1].date, after[i + 1].account) shouldBe -1
        // Elizabeth already has a Spending allowance on 2026-09-20: the new row goes after it (insertion order).
        after[i - 1].let { it.date shouldBe row.date; it.account shouldBe row.account; it.kind shouldBe Kind.ALLOWANCE }

        val account = Account(ELIZABETH, SPENDING)
        BalanceCalculator.endBalances(after)[account] shouldBe Money.of("136.01")
        for (other in BalanceCalculator.endBalances(before).keys - account) {
            balancesOf(after, other) shouldBe balancesOf(before, other)
        }

        commits() shouldBe 3
        ApiHarness.lastCommitMessage(data) shouldBe "create ${row.id} by ian: Gift (test) 20.00"
        Git.open(data.toFile()).use { it.log().setMaxCount(1).call().single().authorIdent.name } shouldBe "ian"
        result.dataCommit shouldBe ApiHarness.head(data)

        val event = jdbc.sql("select username, action, owner_id, before is null as no_before, after->>'amount' as amount, data_commit from audit_event")
            .query { rs, _ -> listOf(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBoolean(4).toString(), rs.getString(5), rs.getString(6)) }.single()
        event shouldBe listOf("ian", "create", "elizabeth-rose", "true", "20.00", result.dataCommit)
        result.warnings.shouldBeEmpty()
    }

    @Test
    fun `back-dated edit recomputes every later balance for that account only`() {
        val before = dbRows()
        val target = before.first { it.owner == CONNOR && it.type == SPENDING && it.kind == Kind.ALLOWANCE && it.date >= LocalDate.of(2026, 8, 1) }
        target.amount shouldBe Money.of("15.00")

        write(LedgerOperation.Update(target.id, amount = Money.of("10.00")))
        val after = dbRows()

        val account = Account(CONNOR, SPENDING)
        val oldTail = before.filter { it.account == account }.dropWhile { it.id != target.id }
        val newTail = after.filter { it.account == account }.dropWhile { it.id != target.id }
        newTail.map { it.balance } shouldBe oldTail.map { it.balance - Money.of("5.00") }
        BalanceCalculator.endBalances(after)[account] shouldBe Money.of("189.46")
        for (other in BalanceCalculator.endBalances(before).keys - account) {
            balancesOf(after, other) shouldBe balancesOf(before, other)
        }
        jdbc.sql("select before->>'amount' || '>' || (after->>'amount') from audit_event where action = 'edit'").query(String::class.java).single() shouldBe "15.00>10.00"
    }

    @Test
    fun `savings edit before posted interest warns and leaves interest unchanged (D-48)`() {
        val before = dbRows()
        val target = before.first { it.owner == KATHLEEN && it.type == SAVINGS && it.kind == Kind.ALLOWANCE && it.date == LocalDate.of(2026, 9, 6) }
        val laterInterest = before.filter { it.owner == KATHLEEN && it.type == SAVINGS && it.kind == Kind.INTEREST && it.date > target.date }

        val result = write(LedgerOperation.Update(target.id, amount = Money.of("3.00")))

        laterInterest.map { it.date } shouldBe listOf(LocalDate.of(2026, 9, 27))
        result.warnings shouldContainExactly laterInterest.map { LedgerWarning.InterestNotRecomputed(it.id, KATHLEEN, it.date, it.amount) }
        dbRows().filter { it.id in laterInterest.map(LedgerRow::id) }.map { it.amount } shouldBe laterInterest.map { it.amount }
    }

    @Test
    fun `void keeps the row in the CSV and drops it from balances (D-45)`() {
        val created = write(deposit("2026-10-01", "50.00")).rows.single()
        val voided = write(LedgerOperation.Void(created.id)).rows.single()

        voided.status shouldBe Status.VOID
        voided.balance shouldBe Money.of("116.01")
        BalanceCalculator.endBalances(dbRows())[Account(ELIZABETH, SPENDING)] shouldBe Money.of("116.01")
        csvText() shouldContain "${created.id},2026-10-01,Gift (test),50.00,116.01,Elizabeth Rose,Spending,deposit,,void"
        ApiHarness.lastCommitMessage(data) shouldBe "void ${created.id} by ian: Gift (test) 50.00"

        shouldThrow<InvalidChangeException> { write(LedgerOperation.Void(created.id)) }
        shouldThrow<InvalidChangeException> { write(LedgerOperation.Update(created.id, amount = Money.of("1.00"))) }
    }

    @Test
    fun `negative balance needs acknowledgement, without it nothing is written (D-51)`() {
        val text = csvText()
        val rows = dbRows()
        val e = shouldThrow<NegativeBalanceException> { write(deposit("2026-10-01", "-200.00", description = "Expense (bike)")) }
        e.warnings.single().balance shouldBe Money.of("-83.99")
        csvText() shouldBe text
        dbRows() shouldBe rows
        commits() shouldBe 2
        auditCount() shouldBe 0L

        val result = write(deposit("2026-10-01", "-200.00", description = "Expense (bike)"), ack = true)
        result.warnings.single().shouldBeInstanceOf<LedgerWarning.NegativeBalance>().balance shouldBe Money.of("-83.99")
        BalanceCalculator.endBalances(dbRows())[Account(ELIZABETH, SPENDING)] shouldBe Money.of("-83.99")
    }

    @Test
    fun `historic negative balances don't warn on unrelated writes (R-17)`() {
        write(deposit("2026-10-01", "1.00", owner = CONNOR)).warnings.shouldBeEmpty()
    }

    @Test
    fun `temp-file write failure leaves CSV, database and git unchanged`() {
        val text = csvText()
        val rows = dbRows()
        val perms = Files.getPosixFilePermissions(data)
        Files.setPosixFilePermissions(data, PosixFilePermissions.fromString("r-xr-xr-x"))
        try {
            shouldThrow<Exception> { write(deposit("2026-10-01", "5.00")) }
        } finally {
            Files.setPosixFilePermissions(data, perms)
        }
        csvText() shouldBe text
        dbRows() shouldBe rows
        commits() shouldBe 2
        auditCount() shouldBe 0L
    }

    @Test
    fun `database failure after the CSV rename restores the previous CSV`() {
        // Fail the first insert statement only; sequences aren't rolled back, so recovery can proceed.
        jdbc.sql("create sequence kl_fail_once").update()
        jdbc.sql(
            """
            create function kl_fail_once() returns trigger language plpgsql as $$
            begin
              if nextval('kl_fail_once') = 1 then raise exception 'injected failure'; end if;
              return null;
            end $$
            """.trimIndent(),
        ).update()
        jdbc.sql("create trigger kl_fail_once before insert on ledger_transaction for each statement execute function kl_fail_once()").update()

        val text = csvText()
        val rows = dbRows()
        shouldThrow<LedgerWriteFailedException> { write(deposit("2026-10-01", "5.00")) }

        csvText() shouldBe text
        dbRows() shouldBe rows
        commits() shouldBe 2
        auditCount() shouldBe 0L
        ApiHarness.get(ctx, "/actuator/health/readiness").statusCode() shouldBe 200
        jdbc.sql("select message from system_event where kind = 'write'").query(String::class.java).single() shouldContain "previous CSV restored"

        // The next write works normally.
        write(deposit("2026-10-01", "5.00")).dataCommit shouldNotBe null
    }

    @Test
    fun `parallel writes are serialised`() {
        val pool = Executors.newFixedThreadPool(8)
        val futures = (1..20).map { n -> pool.submit<WriteResult> { write(deposit("2026-10-01", "1.00", owner = CONNOR, description = "Extra (tooth $n)")) } }
        futures.forEach { it.get(60, TimeUnit.SECONDS) }
        pool.shutdown()

        BalanceCalculator.endBalances(dbRows())[Account(CONNOR, SPENDING)] shouldBe Money.of("214.46")
        commits() shouldBe 22
        auditCount() shouldBe 20L
        dbRows().filter { it.description.startsWith("Extra (tooth") } shouldHaveSize 20
    }

    @Test
    fun `a hand edit made while running is kept by the next write (R-22)`() {
        Files.writeString(csv, csvText().replaceFirst(",Beginning Balance,", ",Beginning Balance (by hand),"))
        write(deposit("2026-10-01", "2.00"))
        dbRows().first().description shouldBe "Beginning Balance (by hand)"
        csvText() shouldContain "Beginning Balance (by hand)"
    }

    @Test
    fun `unknown transaction is reported and nothing is written`() {
        val text = csvText()
        shouldThrow<TransactionNotFoundException> { write(LedgerOperation.Void(java.util.UUID.randomUUID())) }
        csvText() shouldBe text
    }

    @Test
    fun `multi-operation write is all or nothing`() {
        val text = csvText()
        shouldThrow<TransactionNotFoundException> {
            write(deposit("2026-10-01", "3.00"), LedgerOperation.Void(java.util.UUID.randomUUID()))
        }
        csvText() shouldBe text
        commits() shouldBe 2
    }
}
