package kinderledger.api.web

import io.kotest.matchers.shouldBe
import kinderledger.api.ApiClient
import kinderledger.api.ApiHarness
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tools.jackson.databind.SerializationFeature
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path

/**
 * The OpenAPI document is the contract the UI (and the v2 WASM UI) builds on, so changes must be deliberate.
 * After an intended change: ./gradlew :ledger-api:test --tests '*OpenApiSnapshot*' -Dkinderledger.updateSnapshots=true
 */
class OpenApiSnapshotTest {

    @TempDir
    lateinit var tmp: Path

    private val snapshot: Path = ApiHarness.root.resolve("ledger-api/src/test/resources/openapi-snapshot.json")

    @Test
    fun `OpenAPI document matches the committed snapshot`() {
        ApiHarness.resetDatabase()
        val text = ApiHarness.start(ApiHarness.createDataRepo(tmp.resolve("data"))).use { ctx ->
            val r = ApiClient(ctx).get("/v3/api-docs", null)
            r.statusCode() shouldBe 200
            normalise(r.body())
        }
        if (System.getProperty("kinderledger.updateSnapshots") == "true") {
            Files.createDirectories(snapshot.parent)
            Files.writeString(snapshot, text)
        }
        check(Files.exists(snapshot)) { "no snapshot yet: run with -Dkinderledger.updateSnapshots=true and commit $snapshot" }
        text shouldBe Files.readString(snapshot)
    }

    /** Sorted keys, no server URL (it carries the random test port). */
    private fun normalise(json: String): String {
        val mapper = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build()
        @Suppress("UNCHECKED_CAST")
        val doc = mapper.readValue(json, Map::class.java) as Map<String, Any?>
        return mapper.writeValueAsString(doc - "servers") + "\n"
    }
}
