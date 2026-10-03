package kinderledger.domain.csv

import kinderledger.domain.AccountType
import kinderledger.domain.Kind
import kinderledger.domain.LedgerError
import kinderledger.domain.LedgerFormatException
import kinderledger.domain.LedgerRow
import kinderledger.domain.LegacyRow
import kinderledger.domain.Located
import kinderledger.domain.Money
import kinderledger.domain.Owner
import kinderledger.domain.Status
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.UUID

/** A ledger file as read: the v1 seed export, or the v2 source of truth (D-40). */
sealed interface LedgerFile {
    data class V1(val rows: List<Located<LegacyRow>>) : LedgerFile
    data class V2(val rows: List<Located<LedgerRow>>) : LedgerFile
}

/**
 * Reads and writes `kinder-ledger.csv`. Reading checks each field; whole-file rules
 * (unique ids, order, balances) are in [kinderledger.domain.LedgerValidator].
 */
object CsvLedgerCodec {

    val V1_HEADER = listOf("date", "description", "amount", "balance", "owner", "type")
    val V2_HEADER = listOf("id", "date", "description", "amount", "balance", "owner", "type", "kind", "rate", "status")

    private val RATE_PATTERN = Regex("\\d\\.\\d{4}")
    private const val MAX_ERRORS = 50

    /** @throws LedgerFormatException listing every bad field (up to [MAX_ERRORS]) with its line. */
    fun read(text: String): LedgerFile {
        val records = try {
            Rfc4180.parse(text)
        } catch (e: Rfc4180.ParseException) {
            throw LedgerFormatException(listOf(LedgerError(e.line, "csv", e.message ?: "malformed CSV")))
        }
        val header = records.firstOrNull()
            ?: throw LedgerFormatException(listOf(LedgerError(1, "header", "file is empty")))
        val body = records.drop(1)
        return when (header.fields) {
            V2_HEADER -> LedgerFile.V2(collect(body, V2_HEADER.size, ::parseV2))
            V1_HEADER -> LedgerFile.V1(collect(body, V1_HEADER.size, ::parseV1))
            else -> throw LedgerFormatException(
                listOf(LedgerError(1, "header", "expected '${V2_HEADER.joinToString(",")}' but was '${header.fields.joinToString(",")}'")),
            )
        }
    }

    fun write(rows: List<LedgerRow>): String = buildString {
        append(Rfc4180.formatRecord(V2_HEADER))
        rows.forEach { append(Rfc4180.formatRecord(fields(it))) }
    }

    fun fields(row: LedgerRow): List<String> = listOf(
        row.id.toString(),
        row.date.toString(),
        row.description,
        row.amount.toString(),
        row.balance.toString(),
        row.owner.ownerName,
        row.type.label,
        row.kind.code,
        row.rate?.toPlainString() ?: "",
        row.status.code,
    )

    private fun <T> collect(records: List<Rfc4180.Record>, width: Int, parse: (FieldReader) -> T): List<Located<T>> {
        val errors = mutableListOf<LedgerError>()
        val rows = mutableListOf<Located<T>>()
        for (record in records) {
            if (errors.size >= MAX_ERRORS) break
            if (record.fields.size != width) {
                errors += LedgerError(record.line, "columns", "expected $width columns but found ${record.fields.size}")
                continue
            }
            val reader = FieldReader(record)
            val row = parse(reader)
            if (reader.errors.isEmpty()) rows += Located(record.line, row) else errors += reader.errors
        }
        if (errors.isNotEmpty()) throw LedgerFormatException(errors.take(MAX_ERRORS))
        return rows
    }

    private fun parseV1(r: FieldReader) = LegacyRow(
        date = r.date(0),
        description = r.text(1),
        amount = r.money(2, "amount"),
        balance = r.money(3, "balance"),
        owner = r.owner(4),
        type = r.type(5),
    )

    private fun parseV2(r: FieldReader) = LedgerRow(
        id = r.uuid(0),
        date = r.date(1),
        description = r.text(2),
        amount = r.money(3, "amount"),
        balance = r.money(4, "balance"),
        owner = r.owner(5),
        type = r.type(6),
        kind = r.enum(7, "kind", Kind.INTEREST, Kind::byCode),
        rate = r.rate(8),
        status = r.enum(9, "status", Status.POSTED, Status::byCode),
    )

    /** Reads typed fields from one record, collecting errors rather than stopping at the first. */
    private class FieldReader(private val record: Rfc4180.Record) {
        val errors = mutableListOf<LedgerError>()
        private fun f(i: Int) = record.fields[i]
        private fun fail(rule: String, message: String) {
            errors += LedgerError(record.line, rule, message)
        }

        fun text(i: Int) = f(i)

        fun uuid(i: Int): UUID = try {
            UUID.fromString(f(i)).also { if (it.toString() != f(i)) fail("id", "id '${f(i)}' is not a canonical UUID") }
        } catch (_: IllegalArgumentException) {
            fail("id", "id '${f(i)}' is not a UUID"); NIL
        }

        fun date(i: Int): LocalDate = try {
            LocalDate.parse(f(i))
        } catch (_: DateTimeParseException) {
            fail("date", "date '${f(i)}' is not YYYY-MM-DD"); LocalDate.EPOCH
        }

        fun money(i: Int, name: String): Money =
            Money.parseCsv(f(i)) ?: run { fail(name, "$name '${f(i)}' must be a signed number with 2 decimals"); Money.ZERO }

        fun owner(i: Int): Owner =
            Owner.byName(f(i)) ?: run { fail("owner", "owner '${f(i)}' is not one of ${Owner.entries.map { it.ownerName }}"); Owner.CONNOR }

        fun type(i: Int): AccountType =
            AccountType.byLabel(f(i)) ?: run { fail("type", "type '${f(i)}' must be Spending or Savings"); AccountType.SPENDING }

        fun <E> enum(i: Int, name: String, placeholder: E, lookup: (String) -> E?): E =
            lookup(f(i)) ?: run { fail(name, "$name '${f(i)}' is not valid"); placeholder }

        fun rate(i: Int): BigDecimal? = when {
            f(i).isEmpty() -> null
            RATE_PATTERN.matches(f(i)) -> BigDecimal(f(i))
            else -> { fail("rate", "rate '${f(i)}' must be blank or a decimal with 4 places, e.g. 0.0200"); null }
        }

        companion object {
            val NIL = UUID(0, 0)
        }
    }
}
