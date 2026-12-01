package kinderledger.ui

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.io.File

/**
 * The WireMock stubs must look like what the API really sends: each one is checked, field by field and
 * recursively, against the schema in the API's committed OpenAPI snapshot (D-73). A contract change in
 * the API therefore fails here until the stubs, and the UI, follow it.
 */
class StubContractTest {
    private val json = JsonMapper.builder().build()
    private val root = File(System.getProperty("kinderledger.root") ?: "..")
    private val schemas = json.readTree(root.resolve("ledger-api/src/test/resources/openapi-snapshot.json"))["components"]["schemas"]

    @ParameterizedTest(name = "{0} is a {1}")
    @CsvSource(
        "children-all, ChildView[]",
        "children-connor, ChildView[]",
        "balances-all, BalancesView",
        "balances-connor, BalancesView",
        "transactions-page, PageTransactionView",
        "transaction, TransactionView",
        "history, AuditEventRow[]",
        "schedule, ScheduleView[]",
        "schedule-under-13, ScheduleView[]",
        "write-result, WriteView",
        "write-result-negative, WriteView",
        "write-result-expense, WriteView",
        "override-change, OverrideChangeView",
        "adjustment, AdjustmentView",
        "interest-settings, InterestSettingsView",
        "users, UserAdminView[]",
        "user-michelle-read-all, UserAdminView",
        "status, StatusView",
        "catch-up, CatchUpView",
        "login-ian, TokenResponse",
        "login-connor, TokenResponse",
        "login-connor-temporary, TokenResponse",
    )
    fun `stub matches the API schema`(stub: String, schema: String) {
        val body = json.readTree(Stubs.body(stub))
        val problems = mutableListOf<String>()
        if (schema.endsWith("[]")) {
            if (!body.isArray) problems += "$stub: expected an array"
            body.forEachIndexed { i, item -> check(item, ref(schema.removeSuffix("[]")), "$stub[$i]", problems) }
        } else {
            check(body, ref(schema), stub, problems)
        }
        withClue(problems.joinToString("\n")) { problems.shouldBeEmpty() }
    }

    private fun ref(name: String): JsonNode = schemas[name] ?: error("no schema $name in the OpenAPI snapshot")

    private fun resolve(schema: JsonNode): JsonNode? {
        val name = schema["\$ref"]?.asString()?.substringAfterLast('/') ?: return schema
        return if (name == "JsonNode") null else ref(name) // free-form JSON (audit before/after)
    }

    private fun check(value: JsonNode, schemaNode: JsonNode, path: String, problems: MutableList<String>) {
        val schema = resolve(schemaNode) ?: return
        schema["oneOf"]?.let { options ->
            if (value.isNull && options.any { it["type"]?.asString() == "null" }) return
            return check(value, options.first { it["type"]?.asString() != "null" }, path, problems)
        }
        val types = schema["type"]?.let { t -> if (t.isArray) (0 until t.size()).map { t[it].asString() } else listOf(t.asString()) } ?: emptyList()
        if (value.isNull) {
            if ("null" !in types) problems += "$path: null but not nullable"
            return
        }
        when {
            "object" in types || schema.has("properties") -> {
                val expected = schema["properties"]?.propertyNames()?.toSet() ?: emptySet()
                val actual = value.propertyNames().toSet()
                (expected - actual).forEach { problems += "$path: missing '$it'" }
                (actual - expected).forEach { problems += "$path: unknown '$it'" }
                (expected intersect actual).forEach { check(value[it], schema["properties"][it], "$path.$it", problems) }
            }
            "array" in types -> value.forEachIndexed { i, item -> check(item, schema["items"], "$path[$i]", problems) }
            "string" in types -> {
                if (!value.isString) problems += "$path: expected a string"
                schema["enum"]?.let { e -> if (e.none { it.asString() == value.asString() }) problems += "$path: '${value.asString()}' not in $e" }
            }
            "boolean" in types -> if (!value.isBoolean) problems += "$path: expected a boolean"
            "integer" in types -> if (!value.isIntegralNumber) problems += "$path: expected an integer"
        }
    }
}
