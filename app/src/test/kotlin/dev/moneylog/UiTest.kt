@file:OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)

package dev.moneylog

import android.app.Application
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dev.moneylog.core.Period
import dev.moneylog.core.PeriodKind
import dev.moneylog.core.PlanKind
import dev.moneylog.core.TxType
import dev.moneylog.data.Accent
import dev.moneylog.data.HomeMode
import dev.moneylog.data.ImportMode
import dev.moneylog.data.Prefs
import dev.moneylog.data.RepoState
import dev.moneylog.data.Repository
import dev.moneylog.data.ThemeMode
import dev.moneylog.ui.AppRoot
import dev.moneylog.ui.DraftKind
import dev.moneylog.ui.Screen
import dev.moneylog.ui.SettingsPage
import dev.moneylog.ui.Tab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Drives the real UI on the JVM and saves screenshots to build/screenshots. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w393dp-h851dp-xxhdpi")
class UiTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private var today: LocalDate = LocalDate.of(2026, 12, 14)
    private lateinit var repo: Repository
    private lateinit var vm: MainViewModel
    private lateinit var ids: Demo.Ids
    private lateinit var online: Online
    /** No test reaches the real network. */
    private val net = FakeNet()
    private val errors = java.util.Collections.synchronizedList(ArrayList<String>())

    private fun launch(demo: Boolean = true, real: File? = null, day: LocalDate = today, asked: Boolean = true, before: (Prefs) -> Unit = {}) {
        today = day
        java.util.Locale.setDefault(java.util.Locale.US)
        context.deleteDatabase(Repository.DB_NAME)
        File(context.filesDir, "snapshots").deleteRecursively()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        val clock = Clock.fixed(Instant.parse("${day}T12:00:00Z"), ZoneOffset.UTC)
        repo = Repository(context, clock, Dispatchers.IO)
        runBlocking {
            repo.load()
            if (real != null) {
                repo.applyImport(repo.prepareImport(real.inputStream()), ImportMode.REPLACE)
            } else if (demo) {
                ids = repo.edit { Demo.fill(this, day) }
            }
        }
        val prefs = Prefs(context)
        prefs.update { it.copy(animations = false, currencyAsked = asked, language = dev.moneylog.core.Language.EN) }
        before(prefs)
        context.getSharedPreferences("sync", 0).edit().clear().commit()
        context.getSharedPreferences("update", 0).edit().clear().commit()
        online = Online(context, repo, net, defaultKey = "", installed = "1.0.0")
        vm = MainViewModel(context, SavedStateHandle(), repo, prefs, Dispatchers.IO, online)
        rule.setContent { AppRoot(vm) }
        waitFor { repo.state.value is RepoState.Ready }
        settle()
    }

    @After
    fun tearDown() = runBlocking { if (::repo.isInitialized) repo.close() }

    private val ledger get() = (repo.state.value as RepoState.Ready).ledger

    private fun idle() {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun waitFor(condition: () -> Boolean) {
        rule.waitUntil(30_000) {
            // The test thread is the main thread: run what background work posted back to it.
            idle()
            noteErrors()
            condition()
        }
        rule.waitForIdle()
    }

    private fun noteErrors() {
        vm.toast.value?.takeIf { it.error }?.let { if (it.text !in errors) errors.add(it.text) }
    }

    /** Waits until background statistics have arrived on screen. */
    private fun settle() {
        repeat(4) {
            Thread.sleep(120)
            idle()
            noteErrors()
            rule.mainClock.advanceTimeBy(300)
            rule.waitForIdle()
        }
    }

    private var folder = "build/screenshots"

    private fun shot(name: String) {
        vm.toast.value = null
        settle()
        rule.onRoot().captureRoboImage("$folder/$name.png")
    }

    private fun screenShot(name: String) {
        settle()
        captureScreenRoboImage("$folder/$name.png")
    }

    private fun tag(name: String) = rule.onAllNodesWithTag(name).onFirst()

    private fun click(name: String) {
        tag(name).performClick()
        settle()
    }

    private fun act(block: () -> Unit) {
        rule.runOnIdle(block)
        settle()
    }

    private fun scrollList(command: String, index: Int) {
        rule.onNodeWithTag("list:$command").performScrollToIndex(index)
        settle()
    }

    private fun scrollToText(command: String, text: String) {
        rule.onNodeWithTag("list:$command").performScrollToNode(hasText(text, substring = true))
        settle()
    }

    private fun type(keys: String) = keys.forEach { tag("key:$it").performClick() }

    private fun rate(name: String, value: Int) {
        tag("rating:$name").performScrollTo()
        tag("rating:$name").performTouchInput { click(androidx.compose.ui.geometry.Offset(width * (value + 0.5f) / 11f, centerY)) }
        settle()
    }

    @Test
    fun entersAnExpenseAndUndoesIt() {
        launch()
        val count = ledger.txs.size
        val balance = ledger.accountById.getValue("main").balance
        click("new")
        type("340+60")
        click("category:DefaultTransport")
        rate("necessity", 8)
        click("save")
        waitFor { ledger.txs.size == count + 1 }
        val added = ledger.txs.first { it.date == today && it.amountMain == 40_000L }
        assertEquals(8, added.necessity)
        assertEquals("DefaultTransport", added.categoryId)
        assertEquals(balance - 40_000, ledger.accountById.getValue("main").balance)
        assertNull(vm.draft)
        val undo = vm.toast.value!!.undo!!
        act { undo() }
        waitFor { ledger.txs.size == count }
        assertEquals(balance, ledger.accountById.getValue("main").balance)
        assertTrue(errors.toString(), errors.isEmpty())
    }

    @Test
    fun incompleteEntriesAreNotSaved() {
        launch()
        val count = ledger.txs.size
        click("new")
        click("save")
        assertNotNull(vm.draft)
        type("100")
        click("save")
        assertNotNull(vm.draft)
        assertEquals(count, ledger.txs.size)
        assertTrue(errors.isNotEmpty())
    }

    @Test
    fun editsDeletesAndTransfers() {
        launch()
        val op = ledger.txs.first()
        act { vm.edit(op) }
        tag("delete").performScrollTo()
        act { vm.delete(op) }
        waitFor { ledger.txById[op.uid] == null }

        val total = ledger.activeAccounts.sumOf { it.balance }
        val count = ledger.transfers.size
        act { vm.newOperation(DraftKind.TRANSFER, "main") }
        type("5000")
        act { vm.draft!!.toId = ids.savings }
        click("save")
        waitFor { ledger.transfers.size == count + 1 }
        assertEquals(total, ledger.activeAccounts.sumOf { it.balance })
        assertTrue(errors.toString(), errors.isEmpty())
    }

    @Test
    fun importsThroughTheDialog() {
        launch()
        val file = File(context.cacheDir, "in.mlog")
        runBlocking { repo.exportNative(emptyMap()) { file.outputStream() } }
        val count = ledger.txs.size
        runBlocking { repo.wipe() }
        settle()
        assertTrue(ledger.txs.isEmpty())
        org.robolectric.Shadows.shadowOf(context.contentResolver)
            .registerInputStreamSupplier(Uri.parse("content://test/in.mlog")) { file.inputStream() }
        act { vm.openImport(Uri.parse("content://test/in.mlog")) }
        waitFor { vm.importPreview.value != null }
        settle()
        screenShot("90-import")
        click("apply-replace")
        waitFor { ledger.txs.size == count }
        assertTrue(errors.toString(), errors.isEmpty())
    }

    @Test
    fun aDoubleTapSavesOnce() {
        launch()
        val count = ledger.txs.size
        click("new")
        type("500")
        click("category:DefaultProducts")
        act {
            vm.saveDraft()
            vm.saveDraft()
        }
        waitFor { ledger.txs.size > count }
        settle()
        assertEquals(count + 1, ledger.txs.size)
    }

    @Test
    fun asksForABackupUntilOneIsSaved() {
        launch()
        shot("08-backup-reminder")
        act { vm.prefs.update { it.copy(lastBackup = today.toEpochDay() - 3) } }
        rule.onAllNodesWithTag("backup-reminder").assertCountEquals(0)
        act { vm.prefs.update { it.copy(lastBackup = today.toEpochDay() - 20) } }
        click("backup-reminder")
        assertEquals(Screen.Settings(SettingsPage.DATA), vm.stack.last())
    }

    @Test
    fun tellsAboutARecovery() {
        launch()
        act { vm.recovered.value = java.time.LocalDateTime.of(2026, 12, 13, 21, 5) }
        screenShot("91-recovered")
    }

    @Test
    fun offersAWayOutWhenTheDataCannotBeOpened() {
        launch(demo = false)
        runBlocking {
            repo.close()
            File(context.filesDir, "snapshots").deleteRecursively()
            repo.databaseFile.writeBytes(ByteArray(8192) { 7 })
            repo.load()
        }
        settle()
        shot("92-failed")
        click("start-over")
        click("confirm")
        waitFor { repo.state.value is RepoState.Ready }
    }

    private fun connectThroughTheScreen() {
        act { vm.open(Screen.Settings(SettingsPage.SYNC)) }
        tag("app-key").performTextInput("abcdefghij12345")
        click("get-code")
        net.challenge = dev.moneylog.net.DropboxAuth.challenge(online.sync.verifier!!)
        tag("code").performTextInput("good")
        settle()
    }

    private fun enterPassword() {
        tag("password").performScrollTo().performTextInput("correct horse battery")
        tag("password-again").performScrollTo().performTextInput("correct horse battery")
        tag("set-password").performScrollTo()
        click("set-password")
    }

    @Test
    fun connectsDropboxAndSyncs() {
        launch()
        act { vm.open(Screen.Settings(SettingsPage.SYNC)) }
        shot("93-sync-start")
        act { vm.back() }
        connectThroughTheScreen()
        shot("94-sync-code")
        click("connect")
        waitFor { online.sync.status.value.passwordNeeded }
        shot("94-sync-password")
        assertTrue(net.files.isEmpty())
        enterPassword()
        waitFor { online.sync.status.value.lastSync > 0 }
        shot("95-sync-connected")
        assertTrue("/ledger.mlog" in net.files)
        click("sync-now")
        waitFor { !online.syncing.value }
        assertNull(online.sync.status.value.lastError)
        assertTrue(errors.toString(), errors.isEmpty())
    }

    @Test
    fun asksHowToJoinExistingData() {
        launch()
        net.put("/ledger.mlog", byteArrayOf(1))
        connectThroughTheScreen()
        click("connect")
        waitFor { online.sync.status.value.passwordNeeded }
        act { vm.back() }
        shot("97-home-needs-password")
        click("sync-choice")
        enterPassword()
        waitFor { online.sync.status.value.choiceNeeded }
        shot("96-sync-choice")
        act { vm.back() }
        shot("97-home-sync-choice")
        click("sync-choice")
        assertEquals(Screen.Settings(SettingsPage.SYNC), vm.stack.last())
    }

    @Test
    fun tellsAboutANewVersion() {
        launch()
        val apk = byteArrayOf(1, 2, 3)
        val url = "https://github.com/Camokas/MoneyLog/releases/download/v1.1.0/moneylog.apk"
        net.downloads[url] = apk
        net.releaseJson = """{"tag_name":"v1.1.0","html_url":"https://github.com/Camokas/MoneyLog/releases/tag/v1.1.0",
            "body":"- sample release notes","assets":[{"name":"moneylog.apk","size":3,"browser_download_url":"$url",
            "digest":"sha256:039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81"}]}"""
        act { vm.checkUpdate(manual = true) }
        waitFor { online.update.value is UpdateState.Available }
        shot("98-home-update")
        click("update-notice")
        shot("99-update")
        click("download")
        waitFor { online.update.value is UpdateState.Failed }
        assertTrue((online.update.value as UpdateState.Failed).message.contains("APK"))
    }

    @Test
    fun suggestionsShowUnderTheFieldWhileItHasTheFocus() {
        launch()
        act { vm.newOperation() }
        tag("comment").performScrollTo()
        rule.onAllNodesWithTag("suggestions").assertCountEquals(0)
        // Tapping the field opens the window; typing narrows it down.
        tag("comment").performClick()
        settle()
        rule.onAllNodesWithTag("suggestion").assertCountEquals(5)
        shot("10-suggestions-focus")
        tag("comment").performTextInput("capu")
        settle()
        shot("11-suggestions-typed")
        assertTrue(rule.onAllNodesWithTag("suggestion").fetchSemanticsNodes().isNotEmpty())
        assertTrue(rule.onAllNodesWithText("cappuccino", substring = true, ignoreCase = true).fetchSemanticsNodes().isNotEmpty())
        // Choosing one fills the entry, category included, and closes the window.
        tag("suggestion").performClick()
        settle()
        assertEquals("cappuccino", vm.draft!!.comment)
        assertEquals(ids.coffee, vm.draft!!.categoryId)
        assertTrue(vm.draft!!.amount.isNotEmpty())
        rule.onAllNodesWithTag("suggestions").assertCountEquals(0)
    }

    @Test
    fun theFirstStartAsksForTheMainCurrency() {
        launch(demo = false, asked = false)
        shot("12-ask-currency")
        assertEquals("USD", ledger.mainCurrency)
        tag("option:EUR").performScrollTo()
        tag("option:EUR").performClick()
        settle()
        waitFor { ledger.mainCurrency == "EUR" }
        assertTrue(vm.prefs.settings.value.currencyAsked)
        assertEquals("EUR", ledger.accounts.single().currency)
        rule.onAllNodesWithTag("option:EUR").assertCountEquals(0)
    }

    @Test
    fun noSuggestionsForTransfers() {
        launch()
        act { vm.newOperation(DraftKind.TRANSFER, "main") }
        tag("comment").performScrollTo()
        tag("comment").performClick()
        settle()
        rule.onAllNodesWithTag("suggestions").assertCountEquals(0)
    }

    @Test
    fun theAccountLeftOnComesBackAtTheNextStart() {
        launch()
        assertNull(prefs().settings.value.homeAccount)
        // Swiping the cards on the home screen remembers the account at once.
        tag("accounts").performTouchInput { swipeLeft() }
        settle()
        val shown = vm.homeAccount
        assertNotNull(shown)
        assertEquals(shown, prefs().settings.value.homeAccount)

        // A new start, as after the system closed the app.
        val again = MainViewModel(context, SavedStateHandle(), repo, Prefs(context), Dispatchers.IO, online)
        assertEquals(shown, again.homeAccount)
        settle()
        assertEquals(shown, again.homeAccount)

        // "All accounts" is remembered as well, whatever the data file says.
        act { vm.chooseHomeAccount(null) }
        runBlocking { repo.edit { setHomeAccount("main") } }
        val all = MainViewModel(context, SavedStateHandle(), repo, Prefs(context), Dispatchers.IO, online)
        settle()
        assertNull(all.homeAccount)

        // An account that was removed in the meantime is not shown.
        act { vm.chooseHomeAccount(ids.cash) }
        runBlocking { repo.edit { removeAccount(ids.cash) } }
        val gone = MainViewModel(context, SavedStateHandle(), repo, Prefs(context), Dispatchers.IO, online)
        settle()
        assertNull(gone.homeAccount)
    }

    private fun prefs() = Prefs(context)

    /** Opens every screen on the demo data and takes its picture. */
    @Test
    fun tour() {
        // A copy was saved recently, so no reminder covers the home screen.
        launch(before = { p -> p.update { it.copy(lastBackup = today.toEpochDay()) } })
        walk()
        assertTrue(errors.toString(), errors.isEmpty())
    }

    private fun walk() {
        shot("01-home")
        act { vm.prefs.update { it.copy(homeMode = HomeMode.CHART) }; vm.homePeriod = Period(PeriodKind.MONTH, today) }
        scrollList("moneylog status", 4)
        shot("02-home-chart")
        act { vm.prefs.update { it.copy(homeMode = HomeMode.LIST) }; vm.homePeriod = Period(PeriodKind.ALL, today) }
        scrollList("moneylog status", 5)
        shot("03-home-list")

        click("tab:log")
        shot("10-log")
        click("filters")
        screenShot("11-log-filters")
        click("apply")

        click("tab:plot")
        shot("20-plot-flow")
        scrollList("moneylog plot", 3)
        shot("21-plot-pace")
        scrollList("moneylog plot", 4)
        shot("22-plot-calendar")
        act { vm.plotPage = 1 }
        scrollList("moneylog plot", 0)
        shot("23-plot-categories")
        scrollList("moneylog plot", 2)
        shot("24-plot-trend")
        act { vm.plotPage = 2 }
        scrollList("moneylog plot", 0)
        shot("25-plot-necessity")
        scrollList("moneylog plot", 2)
        shot("26-plot-necessity-flow")
        act { vm.plotPage = 3; vm.plotPeriod = Period(PeriodKind.YEAR, today) }
        scrollList("moneylog plot", 0)
        shot("27-plot-balance")

        click("tab:stat")
        shot("30-advice")
        scrollToText("moneylog analyze", "not financial")
        shot("31-advice-bottom")
        act { vm.statPage = 1 }
        scrollList("moneylog analyze", 0)
        shot("32-forecast")
        scrollList("moneylog analyze", 3)
        shot("33-simulator")
        act { vm.statPage = 2 }
        scrollList("moneylog analyze", 0)
        shot("34-trends")
        act { vm.statPage = 3 }
        scrollList("moneylog analyze", 0)
        shot("35-habits")
        act { vm.statPage = 4 }
        scrollList("moneylog analyze", 0)
        shot("36-health")

        click("tab:cfg")
        shot("40-cfg")
        act { vm.open(Screen.Accounts) }
        shot("41-accounts")
        act { vm.back(); vm.open(Screen.Categories) }
        shot("42-categories")
        val spent = ledger.txs.first { it.type == TxType.EXPENSE && !it.isAdjustment }.categoryId!!
        act { vm.open(Screen.CategoryView(spent)) }
        shot("43-category")
        act { vm.open(Screen.CategoryEdit(spent, TxType.EXPENSE)) }
        shot("44-category-edit")
        act { vm.back(); vm.back(); vm.back(); vm.open(Screen.AccountView("main")) }
        shot("45-account")
        act { vm.open(Screen.AccountEdit("main")) }
        shot("46-account-edit")
        act { vm.back(); vm.back(); vm.open(Screen.Tags) }
        shot("47-tags")
        act { vm.back(); vm.open(Screen.Plans(PlanKind.PAYMENT)) }
        shot("48-plans")
        act { vm.open(Screen.PlanEdit(null, PlanKind.PAYMENT)) }
        shot("49-plan-edit")
        act { vm.back(); vm.back(); vm.open(Screen.Rate) }
        shot("50-rate")
        act { vm.back() }
        for ((i, page) in SettingsPage.entries.withIndex()) {
            act { vm.open(Screen.Settings(page)) }
            shot("6$i-settings-${page.name.lowercase()}")
            act { vm.back() }
        }
    }

    @Test
    fun editorScreens() {
        launch()
        act { vm.select(Tab.HOME); vm.newOperation() }
        shot("04-add-empty")
        type("1200")
        click("category:DefaultProducts")
        shot("05-add-amount")
        rate("necessity", 7)
        tag("rating:necessity").performScrollTo()
        shot("06-add-necessity")
        tag("comment").performScrollTo()
        shot("07-add-details")
    }

    @Test
    fun otherLooks() {
        launch(before = { p -> p.update { it.copy(theme = ThemeMode.LIGHT, accent = Accent.CYAN) } })
        shot("80-light-home")
        click("tab:plot")
        shot("81-light-plot")
        act { vm.prefs.update { it.copy(language = dev.moneylog.core.Language.EN, theme = ThemeMode.DARK, accent = Accent.AMBER) } }
        click("tab:stat")
        shot("82-english-stat")
        act { vm.select(Tab.HOME) }
        shot("83-english-home")
        dev.moneylog.core.Lang.current = dev.moneylog.core.Language.RU
    }

    @Test
    fun emptyApp() {
        launch(demo = false)
        shot("00-empty-home")
        for (tab in listOf("log", "plot", "stat", "cfg")) {
            click("tab:$tab")
            shot("00-empty-$tab")
        }
        act { vm.open(Screen.Categories) }
        act { vm.back(); vm.open(Screen.Rate) }
        act { vm.back(); vm.newOperation() }
        shot("00-empty-add")
        assertTrue(errors.toString(), errors.isEmpty())
    }

    @Test
    fun lockScreen() {
        launch(before = { it.setPin("1234") })
        shot("70-lock")
        "1111".forEach { click("pin:$it") }
        waitFor { vm.prefs.pinDelay(System.currentTimeMillis()) >= 0 }
        settle()
        assertTrue(vm.locked.value)
        "1234".forEach { click("pin:$it") }
        waitFor { !vm.locked.value }
    }

    /** The same tour over a real backup, when one is supplied; pictures stay out of the repository. */
    @Test
    fun realTour() {
        val file = System.getProperty("moneylog.realBackup")?.let { File(it) }?.takeIf { it.isFile }
        assumeTrue(file != null)
        folder = "build/real-screenshots"
        launch(real = file, day = LocalDate.of(2026, 12, 1))
        walk()
        act { vm.select(Tab.PLOT); vm.plotPage = 0; vm.plotPeriod = Period(PeriodKind.MONTH, LocalDate.of(2026, 11, 15)) }
        scrollList("moneylog plot", 0)
        shot("28-plot-november")
        act { vm.plotPage = 1 }
        shot("29-plot-november-categories")
        act { vm.select(Tab.HOME); vm.newOperation() }
        shot("04-add-empty")
        click("category:DefaultTransport")
        type("100")
        shot("05-add-amount")
        tag("comment").performScrollTo()
        shot("07-add-details")
        assertTrue(errors.toString(), errors.isEmpty())
    }
}
