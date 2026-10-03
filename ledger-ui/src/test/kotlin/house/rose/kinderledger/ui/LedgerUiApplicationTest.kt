package house.rose.kinderledger.ui

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get

@SpringBootTest
@AutoConfigureMockMvc
class LedgerUiApplicationTest(@Autowired private val mvc: MockMvc) {

    @Test
    fun `context loads and health is up`() {
        mvc.get("/actuator/health").andExpect { status { isOk() } }
    }
}
