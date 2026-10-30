package kinderledger.ui.web

import jakarta.servlet.http.HttpServletResponse
import kinderledger.ui.api.ApiException
import org.springframework.http.HttpStatus
import java.time.LocalDate
import java.time.format.DateTimeParseException

/** A form value the UI rejects before calling the API. */
class FormException(message: String) : RuntimeException(message)

object Forms {
    fun date(value: String?, field: String): LocalDate = try {
        LocalDate.parse(value?.trim().orEmpty())
    } catch (_: DateTimeParseException) {
        throw FormException("$field must be a date (YYYY-MM-DD).")
    }

    fun required(value: String?, field: String): String =
        value?.trim()?.takeIf { it.isNotEmpty() } ?: throw FormException("$field is required.")

    /** `12.5` or `$12.50` → `12.50`; the API wants exactly 2 decimals (D-05). */
    fun amount(value: String?, field: String): String {
        val text = required(value, field).removePrefix("$").replace(",", "")
        val n = text.toBigDecimalOrNull()?.takeIf { it.scale() <= 2 } ?: throw FormException("$field must be an amount such as 12.50.")
        return n.setScale(2).toPlainString()
    }

    fun ack(value: String?) = value == "true"

    /**
     * Runs an API write for a form. Problems the user can fix come back as a [FormState] with status 422:
     * `negative-balance` as a confirm panel (D-51), others as a message. Auth and not-found problems
     * propagate to [PageAdvice].
     */
    fun submit(values: Map<String, String?>, response: HttpServletResponse, write: () -> FormState): FormState {
        val kept = values.filterValues { it != null }.mapValues { it.value!! }
        return try {
            write().copy(values = kept)
        } catch (e: FormException) {
            response.status = HttpStatus.UNPROCESSABLE_CONTENT.value()
            FormState(kept, error = e.message)
        } catch (e: ApiException) {
            if (e.status !in setOf(400, 409, 422)) throw e
            response.status = HttpStatus.UNPROCESSABLE_CONTENT.value()
            if (e.isNegativeBalance) FormState(kept, confirm = e.warnings) else FormState(kept, error = e.detail.replaceFirstChar { it.uppercase() })
        }
    }
}
