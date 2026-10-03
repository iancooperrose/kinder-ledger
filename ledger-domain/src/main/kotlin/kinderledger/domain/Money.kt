package kinderledger.domain

import java.math.BigDecimal
import java.math.RoundingMode

/** An amount in dollars, always at cents scale. Arithmetic never loses cents; rounding is HALF_UP (D-15). */
@JvmInline
value class Money private constructor(val value: BigDecimal) : Comparable<Money> {

    operator fun plus(other: Money) = Money(value.add(other.value))
    operator fun minus(other: Money) = Money(value.subtract(other.value))
    operator fun unaryMinus() = Money(value.negate())

    /** Multiplies by a rate (e.g. a monthly interest rate) and rounds to cents, half-up. */
    fun times(rate: BigDecimal): Money = of(value.multiply(rate))

    fun isNegative() = value.signum() < 0
    fun isZero() = value.signum() == 0
    fun isPositive() = value.signum() > 0

    override fun compareTo(other: Money) = value.compareTo(other.value)

    /** Ledger CSV form: plain, signed, two decimals (D-05, D-16). */
    override fun toString(): String = value.toPlainString()

    companion object {
        val ZERO = Money(BigDecimal.ZERO.setScale(2))
        private val CSV_PATTERN = Regex("-?\\d+\\.\\d{2}")

        fun of(value: BigDecimal) = Money(value.setScale(2, RoundingMode.HALF_UP))
        fun of(value: String) = of(BigDecimal(value))

        /** Strict parse for the ledger CSV: exactly two decimals, no exponent or grouping. */
        fun parseCsv(text: String): Money? = if (CSV_PATTERN.matches(text)) Money(BigDecimal(text)) else null
    }
}

fun Iterable<Money>.sum(): Money = fold(Money.ZERO, Money::plus)
