package kinderledger.e2e

import com.microsoft.playwright.Browser
import com.microsoft.playwright.BrowserContext
import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.Playwright
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.TestMethodOrder
import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.file.Files
import java.util.regex.Pattern

/**
 * The Phase 10 acceptance scenarios (plan §7, Phase 10), in order, through a real browser against the
 * full compose stack. Later scenarios build on earlier ones (the clock only moves forward), so they
 * share one stack and run in sequence.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class AcceptanceTest {

    private lateinit var playwright: Playwright
    private lateinit var browser: Browser
    private val contexts = mutableListOf<BrowserContext>()
    private lateinit var ian: Page

    /** One transaction id per child, to try other children's URLs as READ_OWN (scenario 8). */
    private val someTransaction = mutableMapOf<String, String>()

    @BeforeAll
    fun up() {
        E2eStack.up()
        playwright = Playwright.create()
        browser = playwright.chromium().launch()
        ian = session()
    }

    @AfterAll
    fun down() {
        contexts.forEach { runCatching { it.close() } }
        if (::browser.isInitialized) browser.close()
        if (::playwright.isInitialized) playwright.close()
        E2eStack.down()
    }

    /** A separate browser (own cookies) per user. `hx-confirm` dialogs are accepted. */
    private fun session(): Page {
        val context = browser.newContext(Browser.NewContextOptions().setBaseURL(E2eStack.UI)).also { contexts += it }
        context.setDefaultTimeout(15_000.0)
        return context.newPage().also { page -> page.onDialog { it.accept() } }
    }

    private fun Page.signIn(username: String, password: String) {
        navigate("/login")
        fill("[name=username]", username)
        fill("[name=password]", password)
        click("form[action='/login'] button[type=submit]")
    }

    /**
     * First sign-in with a single-use password: every page sends you to /password until you choose your own,
     * and there is no current-password field, because the single-use one is already used up (D-37, D-91).
     */
    private fun Page.firstSignIn(username: String, singleUse: String, new: String) {
        signIn(username, singleUse)
        assertThat(this).hasURL(Pattern.compile(".*/password$"))
        navigate("/ledger")
        assertThat(this).hasURL(Pattern.compile(".*/password$"))
        choosePassword(new)
    }

    private fun Page.choosePassword(new: String) {
        assertThat(locator("[name=currentPassword]")).hasCount(0)
        fill("[name=newPassword]", new)
        fill("[name=confirmPassword]", new)
        click("form[action='/password'] button[type=submit]")
        assertThat(this).hasURL(Pattern.compile(".*/$"))
    }

    private fun Page.card(owner: String): Locator = locator("#card-$owner")

    private fun Page.balance(owner: String, type: String): Locator =
        card(owner).locator("tr", Locator.LocatorOptions().setHas(locator("a[href='/ledger?owner=$owner&type=$type']"))).locator("td.num")

    private fun Page.ledgerRows(): Locator = locator("#ledger-table tr[data-id]")
    private fun Page.accountRow(account: String): Locator = ledgerRows().filter(Locator.FilterOptions().setHas(locator("td:nth-child(3):text-is('$account')")))

    private fun Page.button(name: String): Locator = getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName(name))

    private fun Page.runCatchUp() {
        navigate("/admin/status")
        button("Run now").click()
        assertThat(locator("#catch-up [role=status]")).containsText("Posted:")
    }

    /** Every id and visible row on the ledger, following "Older →" through the pages. */
    private fun Page.allLedgerRows(query: String): List<ScreenRow> {
        navigate("/ledger?$query")
        val rows = mutableListOf<ScreenRow>()
        while (true) {
            val count = ledgerRows().count()
            for (i in 0 until count) {
                val cells = ledgerRows().nth(i).locator("td")
                rows += ScreenRow(ledgerRows().nth(i).getAttribute("data-id")!!, cells.nth(0).innerText().trim(), cells.nth(5).innerText().trim(), cells.nth(6).innerText().trim())
            }
            val older = locator("#ledger-table a:has-text('Older')")
            if (older.count() == 0) return rows
            val firstId = ledgerRows().first().getAttribute("data-id")!!
            older.click()
            assertThat(ledgerRows().first()).not().hasAttribute("data-id", firstId)
        }
    }

    data class ScreenRow(val id: String, val date: String, val amount: String, val balance: String)

    @Test
    @Order(1)
    fun `1 ian - dashboard shows the seed balances, ledger filter, a row and its history`() {
        ian.firstSignIn("ian", E2eStack.ADMIN_INITIAL_PASSWORD, E2eStack.ADMIN_PASSWORD)
        val seed = mapOf(
            ("connor-bouchard" to "spending") to "$194.46", ("connor-bouchard" to "savings") to "$6,992.64",
            ("kathleen-bouchard" to "spending") to "$116.42", ("kathleen-bouchard" to "savings") to "$4,782.36",
            ("elizabeth-rose" to "spending") to "$116.01", ("elizabeth-rose" to "savings") to "$3,669.07",
        )
        seed.forEach { (account, amount) -> assertThat(ian.balance(account.first, account.second)).hasText(amount) }

        ian.navigate("/ledger")
        ian.selectOption("select[name=owner]", "kathleen-bouchard")
        ian.selectOption("select[name=type]", "savings")
        ian.fill("input[name=from]", "2026-01-01")
        ian.button("Filter").click()
        assertThat(ian).hasURL(Pattern.compile(".*from=2026-01-01.*"))
        assertThat(ian.ledgerRows().first().locator("td").nth(1)).hasText("Kathleen Bouchard")
        val rows = ian.ledgerRows()
        for (i in 0 until rows.count()) {
            rows.nth(i).locator("td").nth(1).innerText() shouldBe "Kathleen Bouchard"
            rows.nth(i).locator("td").nth(2).innerText() shouldBe "Savings"
            rows.nth(i).locator("td").nth(0).innerText() shouldStartWith "2026-"
        }

        rows.first().locator("a").click()
        assertThat(ian.locator("#txn-panel h2")).hasText("Edit history")
        assertThat(ian.locator("#txn-panel")).containsText("Kathleen Bouchard")

        for (owner in listOf("connor-bouchard", "kathleen-bouchard", "elizabeth-rose")) {
            ian.navigate("/ledger?owner=$owner")
            someTransaction[owner] = ian.ledgerRows().first().getAttribute("data-id")!!
        }
    }

    @Test
    @Order(2)
    fun `2 ian - deposit, a withdrawal below zero confirmed, shown in red, then voided`() {
        fun entry(kind: String, description: String, amount: String) {
            ian.navigate("/transactions/new")
            ian.selectOption("#txn-form select[name=owner]", "elizabeth-rose")
            ian.selectOption("#txn-form select[name=type]", "spending")
            ian.selectOption("#txn-form select[name=kind]", kind)
            ian.fill("#txn-form [name=description]", description)
            ian.fill("#txn-form [name=amount]", amount)
            ian.button("Post").click()
        }

        entry("deposit", "E2E birthday money", "20")
        assertThat(ian.locator("#txn-form [role=status]").first()).hasText("Posted.")
        ian.navigate("/")
        assertThat(ian.balance("elizabeth-rose", "spending")).hasText("$136.01")

        entry("withdrawal", "E2E bike", "200.00")
        val confirm = ian.locator("#confirm-negative")
        assertThat(confirm).containsText("This takes a balance below $0")
        assertThat(confirm).containsText("−$63.99")
        ian.button("Post anyway").click()
        assertThat(ian.locator("#txn-form .warnings")).containsText("Balance below $0")
        val withdrawal = ian.locator("#txn-form table a").first().getAttribute("href")!!

        ian.navigate("/")
        val red = ian.balance("elizabeth-rose", "spending")
        assertThat(red).hasText("−$63.99")
        assertThat(red).hasClass(Pattern.compile(".*\\bnegative\\b.*"))

        ian.navigate(withdrawal)
        ian.button("Void").click()
        assertThat(ian.locator("#txn-panel [role=status]")).hasText("Voided.")
        assertThat(ian.locator("#txn-panel h1 .badge.void")).isVisible()
        assertThat(ian.locator("#txn-panel")).containsText("void")
        ian.navigate("/")
        assertThat(ian.balance("elizabeth-rose", "spending")).hasText("$136.01")
    }

    private fun setKate(sunday: String, mode: String, reason: String) {
        ian.navigate("/withholding")
        val form = ian.locator("form[action='/withholding/kathleen-bouchard/$sunday']")
        form.locator("select[name=mode]").selectOption(mode)
        form.locator("[name=reason]").fill(reason)
        form.locator("button").click()
        assertThat(ian.locator("#withholding-kathleen-bouchard [role=status]").first()).containsText(": $mode.")
    }

    @Test
    @Order(3)
    fun `3 ian - Kate half on 2026-10-18, catch-up pays half, then none voids it`() {
        setKate("2026-10-18", "half", "room not cleaned")

        E2eStack.setClock("2026-10-19T12:00")
        ian.runCatchUp()
        assertThat(ian.locator("#catch-up [role=status]")).containsText("Posted: 18 allowance rows")

        val kate1018 = "owner=kathleen-bouchard&from=2026-10-18&to=2026-10-18&kind=allowance"
        ian.navigate("/ledger?$kate1018")
        ian.ledgerRows().count() shouldBe 2
        // D-98: withholding hits Spending only; Savings gets the full allowance.
        ian.accountRow("Spending").let {
            it.locator("td").nth(3).innerText().trim() shouldBe "Allowance (half – withheld)"
            it.locator("td").nth(5).innerText() shouldBe "$6.50"
        }
        ian.accountRow("Savings").let {
            it.locator("td").nth(3).innerText().trim() shouldBe "Allowance"
            it.locator("td").nth(5).innerText() shouldBe "$13.00"
        }
        // 13 on 2026-10-09: the week before is the first at $13.00, in full.
        ian.navigate("/ledger?owner=kathleen-bouchard&from=2026-10-11&to=2026-10-11&kind=allowance")
        for (i in 0..1) ian.ledgerRows().nth(i).locator("td").nth(5).innerText() shouldBe "$13.00"

        setKate("2026-10-18", "none", "room not cleaned")
        ian.navigate("/ledger?$kate1018")
        ian.ledgerRows().count() shouldBe 2
        assertThat(ian.accountRow("Spending")).hasClass("void")
        assertThat(ian.accountRow("Savings")).not().hasClass("void")
        ian.accountRow("Savings").locator("td").nth(5).innerText() shouldBe "$13.00"
    }

    @Test
    @Order(4)
    fun `4 ian - October interest has rate and label from the same balance`() {
        E2eStack.setClock("2026-10-26T12:00")
        ian.runCatchUp()

        // Tier table: [min, max) → rate, label (requirements; D-23).
        ian.navigate("/admin/settings")
        data class Tier(val min: BigDecimal, val max: BigDecimal?, val rate: String, val label: String)
        val tierRows = ian.locator("#settings-form table tbody tr")
        val tiers = (0 until tierRows.count()).map { i ->
            val c = tierRows.nth(i).locator("td")
            Tier(money(c.nth(0).innerText()), c.nth(1).innerText().takeIf { it.startsWith("$") }?.let(::money), c.nth(2).innerText().trim(), c.nth(3).innerText().trim())
        }

        ian.navigate("/ledger?kind=interest&from=2026-10-25&to=2026-10-25")
        val links = (0 until ian.ledgerRows().count()).map { ian.ledgerRows().nth(it).locator("a").getAttribute("href")!! }
        links shouldHaveSize 3
        for (link in links) {
            ian.navigate(link)
            val panel = ian.locator("#txn-panel")
            fun field(name: String) = panel.locator("tr:has(th:text-is('$name')) td").innerText().trim()
            val label = panel.locator("h1").innerText().trim()
            val amount = money(field("Amount"))
            val before = money(field("Balance after")) - amount // B: the Savings balance the interest was on (§4.5)
            val tier = tiers.single { before >= it.min && (it.max == null || before < it.max) }
            field("Monthly rate") shouldBe tier.rate
            label shouldBe tier.label
            val rate = BigDecimal(tier.rate.removeSuffix("%")).movePointLeft(2)
            amount shouldBe (before * rate).setScale(2, RoundingMode.HALF_UP)
        }
    }

    @Test
    @Order(5)
    fun `5 ian - audit Connor Spending to a verified balance posts the difference`() {
        ian.navigate("/")
        val computed = money(ian.balance("connor-bouchard", "spending").innerText())
        val verified = computed - BigDecimal("4.46")

        ian.navigate("/admin/adjust")
        ian.selectOption("#adjust-form select[name=owner]", "connor-bouchard")
        ian.selectOption("#adjust-form select[name=type]", "spending")
        ian.fill("#adjust-form [name=verifiedBalance]", verified.toPlainString())
        ian.button("Post audit").click()
        assertThat(ian.locator("#adjust-form [role=status]").first()).containsText("difference −$4.46")
        assertThat(ian.locator("#adjust-form table")).containsText("Audit (reconciliation)")

        ian.navigate("/")
        assertThat(ian.balance("connor-bouchard", "spending")).hasText(display(verified))
    }

    @Test
    @Order(6)
    fun `6 ian - export Connor 2026 matches the screen`() {
        ian.navigate("/export")
        ian.selectOption("select[name=owner]", "connor-bouchard")
        ian.fill("input[name=from]", "2026-01-01")
        ian.fill("input[name=to]", "2026-12-31")
        val download = ian.waitForDownload { ian.button("Download").click() }
        download.suggestedFilename() shouldBe "kinder-ledger-connor-bouchard-2026-01-01-2026-12-31.csv"
        val lines = Files.readString(download.path()).split("\r\n").filter { it.isNotEmpty() }
        lines.first() shouldBe "id,date,description,amount,balance,owner,type,kind,rate,status"
        val csv = lines.drop(1).map { line ->
            // Connor's descriptions have no commas or quotes in 2026; the id, date, amount and balance columns never do.
            val c = line.split(',')
            ScreenRow(c[0], c[1], display(BigDecimal(c[3])), display(BigDecimal(c[4])))
        }

        val screen = ian.allLedgerRows("owner=connor-bouchard&from=2026-01-01&to=2026-12-31")
        screen.size shouldBe csv.size
        screen shouldContainExactlyInAnyOrder csv
    }

    @Test
    @Order(7)
    fun `7 aimee (READ_ALL) - all children, withholding and history, no write controls, no export`() {
        ian.navigate("/admin/users")
        // aimee is a CONTRIBUTOR after V3; READ_ALL is exercised here (D-102).
        ian.locator("form[action='/admin/users/aimee/role'] select[name=role]").selectOption("READ_ALL")
        assertThat(ian.locator("#users [role=status]")).hasText("aimee is now READ_ALL. They need to sign in again.")
        assertThat(ian.locator("#user-aimee select[name=role]")).hasValue("READ_ALL")
        for (user in listOf("aimee", "connor", "kate", "coop")) {
            val form = ian.locator("form[action='/admin/users/$user/password']")
            form.locator("[name=temporaryPassword]").fill("$user-temporary")
            form.locator("button").click()
            assertThat(ian.locator("#users [role=status]")).containsText("Single-use password set for $user. It works once, until ")
        }

        val aimee = session()
        aimee.firstSignIn("aimee", "aimee-temporary", "aimee-own-pass")
        assertThat(aimee.locator("article.child-card")).hasCount(3)
        assertThat(aimee.locator("nav")).not().containsText("New entry")
        assertThat(aimee.locator("nav")).not().containsText("Admin")
        assertThat(aimee.locator("nav")).not().containsText("Add expense")

        aimee.navigate("/withholding")
        assertThat(aimee.locator("#withholding-kathleen-bouchard")).containsText("none – withheld")
        assertThat(aimee.locator("#withholding-kathleen-bouchard")).containsText("room not cleaned")
        assertThat(aimee.locator("#withholding-connor-bouchard")).isVisible()
        assertThat(aimee.locator("form[hx-post]")).hasCount(0)

        aimee.navigate("/transactions/${someTransaction.getValue("kathleen-bouchard")}")
        assertThat(aimee.locator("#txn-panel h2")).hasText("Edit history")
        assertThat(aimee.locator("#txn-panel form")).hasCount(0)

        aimee.navigate("/export")?.status() shouldBe 403
        aimee.navigate("/transactions/new")?.status() shouldBe 403
        aimee.navigate("/expenses/new")?.status() shouldBe 403
    }

    @Test
    @Order(8)
    fun `8 connor, kate, coop (READ_OWN) - forced password change, own child only, others not found`() {
        val own = mapOf("connor" to "connor-bouchard", "kate" to "kathleen-bouchard", "coop" to "elizabeth-rose")
        val names = mapOf("connor-bouchard" to "Connor Bouchard", "kathleen-bouchard" to "Kathleen Bouchard", "elizabeth-rose" to "Elizabeth Rose")
        for ((user, child) in own) {
            val page = session()
            page.firstSignIn(user, "$user-temporary", "$user-own-pass")

            assertThat(page.locator("article.child-card")).hasCount(1)
            assertThat(page.card(child)).isVisible()

            page.navigate("/ledger")
            page.locator("select[name=owner]").count() shouldBe 0
            val rows = page.ledgerRows()
            rows.count() shouldNotBe 0
            for (i in 0 until rows.count()) rows.nth(i).locator("td").nth(1).innerText() shouldBe names.getValue(child)

            page.navigate("/withholding")
            assertThat(page.locator("section[id^=withholding-]")).hasCount(1)
            assertThat(page.locator("#withholding-$child")).isVisible()

            for ((other, id) in someTransaction.filterKeys { it != child }) {
                val response = page.navigate("/transactions/$id")
                response?.status() shouldBe 404
                assertThat(page.locator("h1")).hasText("Not found")
                assertThat(page.locator("main")).not().containsText(names.getValue(other))
            }
            page.navigate("/transactions/${someTransaction.getValue(child)}")?.status() shouldBe 200
        }
    }

    @Test
    @Order(9)
    fun `9 micah (CONTRIBUTOR) - first sign-in, an expense for Coop, ian sees it with micah's name`() {
        ian.navigate("/admin/users")
        val form = ian.locator("form[action='/admin/users/micah/password']")
        form.locator("[name=temporaryPassword]").fill("micah-single-use")
        form.locator("button").click()
        assertThat(ian.locator("#users [role=status]")).containsText("Single-use password set for micah.")
        assertThat(ian.locator("#user-micah")).containsText("single-use until")

        val micah = session()
        micah.signIn("micah", "micah-single-use")
        assertThat(micah).hasURL(Pattern.compile(".*/password$"))
        // A single-use password works once: a second session with it stays at the sign-in page.
        val second = session()
        second.signIn("micah", "micah-single-use")
        assertThat(second).hasURL(Pattern.compile(".*/login\\?error$"))
        micah.choosePassword("micah-own-pass")

        val before = money(micah.balance("elizabeth-rose", "spending").innerText())
        micah.card("elizabeth-rose").getByText("Add expense").click()
        assertThat(micah).hasURL(Pattern.compile(".*/expenses/new\\?owner=elizabeth-rose$"))
        assertThat(micah.locator("#expense-form select[name=owner]")).hasValue("elizabeth-rose")
        micah.fill("#expense-form [name=description]", "Expense (E2E art supplies)")
        micah.fill("#expense-form [name=amount]", "12.34")
        micah.button("Add expense").click()
        assertThat(micah.locator("#expense-form [role=status]").first()).hasText("Expense posted.")

        micah.navigate("/")
        assertThat(micah.balance("elizabeth-rose", "spending")).hasText(display(before - BigDecimal("12.34")))

        // The row is read-only for a contributor (D-89).
        micah.navigate("/ledger?owner=elizabeth-rose&type=spending")
        val row = micah.ledgerRows().first()
        assertThat(row.locator("td").nth(3)).hasText("Expense (E2E art supplies)")
        row.locator("a").click()
        assertThat(micah.locator("#txn-panel h2")).hasText("Edit history")
        assertThat(micah.locator("#txn-panel form")).hasCount(0)

        ian.navigate("/ledger?owner=elizabeth-rose&type=spending")
        val top = ian.ledgerRows().first()
        assertThat(top.locator("td").nth(3)).hasText("Expense (E2E art supplies)")
        assertThat(top.locator("td").nth(5)).hasText("−$12.34")
        top.locator("a").click()
        assertThat(ian.locator("#txn-panel")).containsText("micah")
        assertThat(ian.locator("#txn-panel")).containsText("create")

        ian.navigate("/admin/status")
        assertThat(ian.locator("main")).containsText("by micah: Expense (E2E art supplies) -12.34")
    }

    /** `$1,234.56` / `−$3.00` → 1234.56 / -3.00. */
    private fun money(text: String): BigDecimal =
        BigDecimal(text.trim().replace("−", "-").replace("$", "").replace(",", ""))

    /** As the UI shows money (`Fmt.money`). */
    private fun display(n: BigDecimal): String = (if (n.signum() < 0) "−$" else "$") + "%,.2f".format(n.abs())
}
