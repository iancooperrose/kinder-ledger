package kinderledger.domain

import java.time.LocalDate
import java.util.UUID

/** Kind for imported rows, from the description prefix (D-50). */
object KindClassifier {
    fun classify(description: String, amount: Money): Kind = when {
        description.startsWith("Beginning Balance") -> Kind.OPENING
        // R-28: five negative "Allowance" rows (Nov 2021) are really expenses.
        description.startsWith("Allowance") && amount.isPositive() -> Kind.ALLOWANCE
        description.startsWith("Interest (") -> Kind.INTEREST
        description.startsWith("Audit") -> Kind.ADJUSTMENT
        amount.isPositive() -> Kind.DEPOSIT
        else -> Kind.WITHDRAWAL
    }
}

/**
 * File order (D-26): ascending date, then owner (Connor, Kathleen, Elizabeth), then Spending before Savings.
 * Rows with an equal key keep their file order, which is insertion order for app-posted rows.
 */
object LedgerOrdering {
    private val KEY = compareBy<Pair<LocalDate, Account>>({ it.first }, { it.second.owner.ordinal }, { it.second.type.ordinal })

    fun compare(aDate: LocalDate, a: Account, bDate: LocalDate, b: Account) = KEY.compare(aDate to a, bDate to b)

    /** Stable sort: equal keys keep their relative order. */
    fun sort(rows: List<LedgerRow>): List<LedgerRow> =
        rows.sortedWith { a, b -> compare(a.date, a.account, b.date, b.account) }
}

/** Running balance per owner and account over posted rows, in file order (D-26, D-45). */
object BalanceCalculator {

    /** Rows with `balance` recomputed. A void row carries the balance of the previous posted row. */
    fun recompute(rows: List<LedgerRow>): List<LedgerRow> {
        val running = mutableMapOf<Account, Money>()
        return rows.map { row ->
            val previous = running[row.account] ?: Money.ZERO
            val balance = if (row.isPosted) previous + row.amount else previous
            running[row.account] = balance
            if (row.balance == balance) row else row.copy(balance = balance)
        }
    }

    /** End balance of every account that has rows. */
    fun endBalances(rows: List<LedgerRow>): Map<Account, Money> =
        rows.filter { it.isPosted }.groupBy { it.account }.mapValues { (_, r) -> r.map { it.amount }.sum() }
}

/** Whole-file rules for a parsed ledger (plan §2). Field-level rules are checked by the CSV codec. */
object LedgerValidator {

    fun validate(rows: List<Located<LedgerRow>>): List<LedgerError> {
        val errors = mutableListOf<LedgerError>()
        val seen = mutableMapOf<UUID, Int>()
        for ((line, row) in rows) {
            seen.putIfAbsent(row.id, line)?.let { first ->
                errors += LedgerError(line, "id", "duplicate id ${row.id} (first used on line $first)")
            }
        }
        errors += checkOrder(rows.map { Located(it.line, it.value.date to it.value.account) })
        val running = mutableMapOf<Account, Money>()
        for ((line, row) in rows) {
            val previous = running[row.account] ?: Money.ZERO
            val expected = if (row.isPosted) previous + row.amount else previous
            if (row.balance != expected) {
                errors += LedgerError(line, "balance", "balance ${row.balance} should be $expected for ${row.owner.ownerName} ${row.type.label}")
            }
            running[row.account] = expected
        }
        return errors
    }

    fun validateLegacy(rows: List<Located<LegacyRow>>): List<LedgerError> {
        val errors = checkOrder(rows.map { Located(it.line, it.value.date to it.value.account) }).toMutableList()
        val running = mutableMapOf<Account, Money>()
        for ((line, row) in rows) {
            val expected = (running[row.account] ?: Money.ZERO) + row.amount
            if (row.balance != expected) {
                errors += LedgerError(line, "balance", "balance ${row.balance} should be $expected for ${row.owner.ownerName} ${row.type.label}")
            }
            running[row.account] = expected
        }
        return errors
    }

    private fun checkOrder(keys: List<Located<Pair<LocalDate, Account>>>): List<LedgerError> =
        keys.zipWithNext().mapNotNull { (prev, next) ->
            val (pDate, pAccount) = prev.value
            val (nDate, nAccount) = next.value
            if (LedgerOrdering.compare(pDate, pAccount, nDate, nAccount) > 0) {
                LedgerError(next.line, "order", "$nDate ${nAccount.owner.ownerName} ${nAccount.type.label} comes after $pDate ${pAccount.owner.ownerName} ${pAccount.type.label} (line ${prev.line})")
            } else {
                null
            }
        }
}

/** One-time conversion of the v1 seed export to CSV v2 (plan §2, D-40, D-50). */
object LegacyMigration {

    /** @throws LedgerFormatException if the v1 rows break the order or balance rules. */
    fun migrate(rows: List<Located<LegacyRow>>, newId: () -> UUID): List<LedgerRow> {
        LedgerValidator.validateLegacy(rows).takeIf { it.isNotEmpty() }?.let { throw LedgerFormatException(it) }
        return rows.map { (_, r) ->
            LedgerRow(
                id = newId(),
                date = r.date,
                description = r.description,
                amount = r.amount,
                balance = r.balance,
                owner = r.owner,
                type = r.type,
                kind = KindClassifier.classify(r.description, r.amount),
                rate = null,
                status = Status.POSTED,
            )
        }
    }
}
