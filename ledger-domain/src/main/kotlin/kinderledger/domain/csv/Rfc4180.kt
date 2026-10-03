package kinderledger.domain.csv

/** Minimal RFC 4180 CSV: quoted fields, doubled quotes, embedded commas and line breaks. Records end in CRLF. */
internal object Rfc4180 {

    const val RECORD_END = "\r\n"

    /** A parsed record and the 1-based physical line it starts on. */
    data class Record(val line: Int, val fields: List<String>)

    class ParseException(val line: Int, message: String) : RuntimeException(message)

    fun parse(text: String): List<Record> {
        val records = mutableListOf<Record>()
        val fields = mutableListOf<String>()
        val field = StringBuilder()
        var line = 1
        var recordLine = 1
        var inQuotes = false
        var fieldStarted = false
        var afterClosingQuote = false
        var i = 0

        fun endField() {
            fields += field.toString()
            field.setLength(0)
            fieldStarted = false
            afterClosingQuote = false
        }

        fun endRecord() {
            endField()
            records += Record(recordLine, fields.toList())
            fields.clear()
        }

        while (i < text.length) {
            val c = text[i]
            if (inQuotes) {
                when {
                    c == '"' && i + 1 < text.length && text[i + 1] == '"' -> { field.append('"'); i++ }
                    c == '"' -> { inQuotes = false; afterClosingQuote = true }
                    else -> { if (c == '\n') line++; field.append(c) }
                }
            } else {
                if (afterClosingQuote && c != ',' && c != '\r' && c != '\n') {
                    throw ParseException(line, "text after closing quote")
                }
                when (c) {
                    '"' -> {
                        if (field.isNotEmpty()) throw ParseException(line, "quote inside an unquoted field")
                        inQuotes = true
                        fieldStarted = true
                    }
                    ',' -> endField()
                    '\r' -> if (i + 1 < text.length && text[i + 1] == '\n') {
                        // handled with the following '\n'
                    } else {
                        throw ParseException(line, "bare CR")
                    }
                    '\n' -> {
                        endRecord()
                        line++
                        recordLine = line
                    }
                    else -> field.append(c)
                }
            }
            i++
        }
        if (inQuotes) throw ParseException(recordLine, "unterminated quoted field")
        if (field.isNotEmpty() || fields.isNotEmpty() || fieldStarted) endRecord()
        return records
    }

    fun formatRecord(fields: List<String>): String = fields.joinToString(",", postfix = RECORD_END) { quote(it) }

    private fun quote(field: String): String =
        if (field.any { it == ',' || it == '"' || it == '\r' || it == '\n' }) {
            "\"" + field.replace("\"", "\"\"") + "\""
        } else {
            field
        }
}
