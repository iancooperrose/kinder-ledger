package kinderledger.ui

import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get

class LedgerUiApplicationTest : UiTest() {

    @Test
    fun `context loads and health is up`() {
        mvc.get("/actuator/health").andExpect { status { isOk() } }
    }

    @Test
    fun `htmx and pico are served from the jar`() {
        mvc.get("/webjars/htmx.org/2.0.11/dist/htmx.min.js").andExpect { status { isOk() } }
        mvc.get("/webjars/picocss__pico/2.1.1/css/pico.min.css").andExpect { status { isOk() } }
        mvc.get("/css/app.css").andExpect { status { isOk() } }
    }
}
