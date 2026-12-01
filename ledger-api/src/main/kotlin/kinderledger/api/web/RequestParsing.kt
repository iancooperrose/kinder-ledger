package kinderledger.api.web

import kinderledger.api.ledger.byCode
import kinderledger.domain.AccountType
import kinderledger.domain.Money
import kinderledger.domain.Owner

/** Shared request parsing; every failure is a 400 `validation`. */
internal fun parseOwner(slug: String) = Owner.bySlug(slug) ?: throw BadRequestException("unknown owner '$slug'")

internal fun parseType(code: String) = AccountType.byCode(code) ?: throw BadRequestException("type must be spending or savings")

internal fun parseMoney(text: String) = Money.parseCsv(text.trim()) ?: throw BadRequestException("amount '$text' must have exactly 2 decimals, e.g. 12.50")
