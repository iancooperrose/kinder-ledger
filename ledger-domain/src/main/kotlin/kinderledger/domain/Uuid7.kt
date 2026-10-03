package kinderledger.domain

import java.security.SecureRandom
import java.time.Clock
import java.util.UUID

/** RFC 9562 UUID version 7: 48-bit Unix milliseconds, then random bits. Time-ordered transaction ids (D-40). */
class Uuid7(private val clock: Clock = Clock.systemUTC(), private val random: SecureRandom = SecureRandom()) : () -> UUID {

    override fun invoke(): UUID {
        val millis = clock.millis()
        val randA = random.nextInt(1 shl 12).toLong()
        val msb = (millis shl 16) or (0x7L shl 12) or randA
        val lsb = (random.nextLong() and 0x3FFF_FFFF_FFFF_FFFFL) or Long.MIN_VALUE // variant 0b10
        return UUID(msb, lsb)
    }
}
