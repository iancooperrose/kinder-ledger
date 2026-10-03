package kinderledger.domain

import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/** The three children. Declaration order is the same-day tie-break order (D-26). */
enum class Owner(val slug: String, val ownerName: String, val nickname: String, val dateOfBirth: LocalDate) {
    CONNOR("connor-bouchard", "Connor Bouchard", "Connor", LocalDate.of(2011, 4, 2)),
    KATHLEEN("kathleen-bouchard", "Kathleen Bouchard", "Kate", LocalDate.of(2013, 10, 9)),
    ELIZABETH("elizabeth-rose", "Elizabeth Rose", "Coop", LocalDate.of(2015, 9, 1)); // D-14

    companion object {
        fun byName(name: String) = entries.firstOrNull { it.ownerName == name }
        fun bySlug(slug: String) = entries.firstOrNull { it.slug == slug }
    }
}

/** Account type. Spending sorts before Savings on the same day (D-26). Gift is merged into Spending (D-25). */
enum class AccountType(val label: String) {
    SPENDING("Spending"),
    SAVINGS("Savings");

    companion object {
        fun byLabel(label: String) = entries.firstOrNull { it.label == label }
    }
}

/** What a row is (D-40). `TRANSFER` exists only in historic data. */
enum class Kind(val code: String) {
    OPENING("opening"),
    ALLOWANCE("allowance"),
    INTEREST("interest"),
    DEPOSIT("deposit"),
    WITHDRAWAL("withdrawal"),
    ADJUSTMENT("adjustment"),
    TRANSFER("transfer");

    companion object {
        fun byCode(code: String) = entries.firstOrNull { it.code == code }
    }
}

/** Void rows stay in the CSV but don't count towards balances (D-45). */
enum class Status(val code: String) {
    POSTED("posted"),
    VOID("void");

    companion object {
        fun byCode(code: String) = entries.firstOrNull { it.code == code }
    }
}

/** One row of the CSV v2 ledger (D-40). `rate` is a monthly rate at 4 places, set only on app-posted interest. */
data class LedgerRow(
    val id: UUID,
    val date: LocalDate,
    val description: String,
    val amount: Money,
    val balance: Money,
    val owner: Owner,
    val type: AccountType,
    val kind: Kind,
    val rate: BigDecimal?,
    val status: Status,
) {
    val account get() = Account(owner, type)
    val isPosted get() = status == Status.POSTED
}

/** One row of the v1 seed export: `date,description,amount,balance,owner,type` (D-16, D-19). */
data class LegacyRow(
    val date: LocalDate,
    val description: String,
    val amount: Money,
    val balance: Money,
    val owner: Owner,
    val type: AccountType,
) {
    val account get() = Account(owner, type)
}

data class Account(val owner: Owner, val type: AccountType)

/** A value with the 1-based physical CSV line it was read from (the header is line 1). */
data class Located<out T>(val line: Int, val value: T)

/** A broken rule, reported with the CSV line so the file can be fixed by hand. */
data class LedgerError(val line: Int, val rule: String, val message: String) {
    override fun toString() = "line $line [$rule]: $message"
}

class LedgerFormatException(val errors: List<LedgerError>) :
    RuntimeException("Ledger CSV is invalid (${errors.size} error(s)):\n" + errors.joinToString("\n"))
