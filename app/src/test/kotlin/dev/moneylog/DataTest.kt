package dev.moneylog

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.moneylog.core.Ledger
import dev.moneylog.core.PlanKind
import dev.moneylog.core.Repeat
import dev.moneylog.core.TxType
import dev.moneylog.data.AccountInput
import dev.moneylog.data.BackupFormat
import dev.moneylog.data.CategoryInput
import dev.moneylog.data.DataError
import dev.moneylog.data.Export
import dev.moneylog.data.ImportMode
import dev.moneylog.data.LegacyBackup
import dev.moneylog.data.PlanInput
import dev.moneylog.data.RepoState
import dev.moneylog.data.Repository
import dev.moneylog.data.Schema
import dev.moneylog.data.TransferInput
import dev.moneylog.data.TxInput
import dev.moneylog.data.ZipWriter
import dev.moneylog.data.each
import dev.moneylog.data.openDatabase
import dev.moneylog.data.single
import dev.moneylog.data.tableNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DataTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val today: LocalDate = LocalDate.of(2026, 12, 1)
    private var clock: Clock = Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneOffset.UTC)
    private var repo = fresh()

    private fun fresh(): Repository {
        java.util.Locale.setDefault(java.util.Locale.US)
        context.deleteDatabase(Repository.DB_NAME)
        File(context.filesDir, "snapshots").deleteRecursively()
        File(context.filesDir, "photos").deleteRecursively()
        return Repository(context, clock, Dispatchers.Unconfined).also { runBlocking { it.load() } }
    }

    @After
    fun close() = runBlocking { repo.close() }

    private val ledger: Ledger get() = (repo.state.value as RepoState.Ready).ledger

    private fun balance(uid: String = "main") = ledger.accountById.getValue(uid).balance

    private fun expense(amount: Long, account: String = "main", category: String = "DefaultProducts", necessity: Int? = null, comment: String = "") =
        TxInput(
            type = TxType.EXPENSE, accountId = account, categoryId = category, amount = amount, currency = "USD",
            amountOnAccount = amount, amountMain = amount, date = today, comment = comment, necessity = necessity,
        )

    private fun database() = openDatabase(repo.databaseFile)

    private fun exported(settings: Map<String, String> = emptyMap()): ByteArray = runBlocking {
        ByteArrayOutputStream().also { out -> repo.exportNative(settings) { out } }.toByteArray()
    }

    /** A file laid out like the old app's: prefix, database, photos and the meta entry last. */
    private fun legacy(withMeta: Boolean = true, change: (android.database.sqlite.SQLiteDatabase) -> Unit = {}): ByteArray {
        val file = File(context.cacheDir, "legacy.db")
        repo.databaseFile.copyTo(file, overwrite = true)
        openDatabase(file).use { db ->
            Schema.OWN_NAMES.forEach { db.execSQL("DROP TABLE IF EXISTS $it") }
            db.execSQL("CREATE TABLE sync_action (primaryKey TEXT PRIMARY KEY, usn INTEGER)")
            db.execSQL("CREATE TABLE user_profile (key TEXT PRIMARY KEY, value TEXT, type TEXT)")
            db.execSQL("INSERT INTO user_profile VALUES ('email', 'someone@example.com', 'string')")
            change(db)
        }
        val out = ByteArrayOutputStream()
        out.write(ByteArray(8) { 8 })
        val zip = ZipWriter(out, java.time.LocalDateTime.of(2026, 12, 1, 10, 0))
        zip.add(LegacyBackup.DB_NAME, file.readBytes())
        if (withMeta) zip.add(LegacyBackup.META_NAME, "{\"version\":1,\"hash\":\"x\"}".toByteArray())
        zip.finish()
        return out.toByteArray()
    }

    private fun reopen(time: String) = runBlocking {
        repo.close()
        clock = Clock.fixed(Instant.parse(time), ZoneOffset.UTC)
        repo = Repository(context, clock, Dispatchers.Unconfined).also { it.load() }
    }

    @Test
    fun freshLedgerLooksLikeTheOriginals() {
        assertEquals("main", ledger.accounts.single().uid)
        assertEquals("USD", ledger.mainCurrency)
        assertTrue(ledger.categories.any { it.uid == "DefaultTransport" })
        assertNull("no ratings the user never gave", ledger.categoryById.getValue("DefaultProducts").necessity)
        database().use {
            assertEquals(Schema.VERSION, it.version)
            assertTrue(it.tableNames().containsAll(Schema.REQUIRED))
        }
    }

    @Test
    fun operationsKeepBalances() = runBlocking {
        val id = repo.edit { saveTx(expense(500_00, necessity = 7, comment = "чай")) }
        assertEquals(-500_00, balance())
        assertEquals(7, ledger.txById.getValue(id).necessity)
        assertEquals(1, ledger.categoryById.getValue("DefaultProducts").useCount)

        repo.edit { saveTx(expense(300_00, category = "DefaultCafe").copy(uid = id)) }
        assertEquals(-300_00, balance())
        assertEquals("DefaultCafe", ledger.txById.getValue(id).categoryId)
        assertNull(ledger.txById.getValue(id).necessity)

        repo.edit { setTxRemoved(id, true) }
        assertEquals(0, balance())
        assertNull(ledger.txById[id])
        repo.edit { setTxRemoved(id, false) }
        assertEquals(-300_00, balance())
        repo.edit { setTxRemoved(id, false) }
        assertEquals(-300_00, balance())
        assertEquals(0, repo.edit { recalculateBalances() })
        database().use {
            assertEquals("1", it.single("SELECT isRemoved FROM sync_link WHERE entityUid = ? AND otherUid = 'DefaultProducts'", id))
        }
    }

    @Test
    fun accountsTransfersAndCurrencies() = runBlocking {
        repo.edit { setRate("RUB", "USD", 5.0) }
        val rub = repo.edit {
            saveAccount(AccountInput(title = "Рубли", icon = "cards", color = -1, currency = "RUB", ignoreInBalance = false, comment = "", balance = 1000_00), today)
        }
        assertEquals(1000_00, balance(rub))
        assertEquals(5000_00, ledger.totalBalance())
        assertTrue(ledger.txs.single().isAdjustment)

        val move = repo.edit { saveTransfer(TransferInput(fromId = rub, toId = "main", fromAmount = 400_00, toAmount = 2100_00, date = today)) }
        assertEquals(600_00, balance(rub))
        assertEquals(2100_00, balance())
        repo.edit { saveTransfer(TransferInput(uid = move, fromId = rub, toId = "main", fromAmount = 100_00, toAmount = 520_00, date = today)) }
        assertEquals(900_00, balance(rub))
        assertEquals(520_00, balance())

        // A purchase in roubles from the rouble account is stored as imported files store it.
        val id = repo.edit {
            saveTx(TxInput(type = TxType.EXPENSE, accountId = rub, categoryId = "DefaultCafe", amount = 150_00, currency = "RUB", amountOnAccount = 150_00, amountMain = 750_00, date = today))
        }
        database().use {
            assertEquals("15000", it.single("SELECT amountInRealCurrency FROM `transaction` WHERE uid = ?", id))
            assertNull(it.single("SELECT amountInAccountCurrency FROM `transaction` WHERE uid = ?", id))
        }
        assertEquals(750_00, balance(rub))
        repo.edit { setTransferRemoved(move, true) }
        assertEquals(850_00, balance(rub))
        assertEquals(0, balance())
        assertEquals(0, repo.edit { recalculateBalances() })
    }

    @Test
    fun failedChangesLeaveNothingBehind() = runBlocking {
        val before = ledger.txs.size
        try {
            repo.edit {
                saveTx(expense(100))
                saveTransfer(TransferInput(fromId = "main", toId = "main", fromAmount = 1, toAmount = null, date = today))
            }
            throw AssertionError("must fail")
        } catch (e: DataError) {
            assertEquals(before, ledger.txs.size)
            database().use { assertEquals("0", it.single("SELECT count(*) FROM `transaction`")) }
        }
    }

    @Test
    fun categoriesTagsAndPlans() = runBlocking {
        val coffee = repo.edit { saveCategory(CategoryInput(title = "Кофе", type = TxType.EXPENSE, icon = "coffee", color = -1, limit = 100_00, necessity = 2, excluded = false)) }
        val tag = repo.edit { saveTag(null, "#работа") }
        assertEquals(tag, repo.edit { saveTag(null, "работа") })
        val id = repo.edit { saveTx(expense(50_00, category = coffee).copy(tagIds = listOf(tag))) }
        assertEquals(listOf(tag), ledger.txById.getValue(id).tagIds)
        repo.edit { removeCategory(coffee, "DefaultCafe") }
        assertEquals("DefaultCafe", ledger.txById.getValue(id).categoryId)

        val plan = repo.edit {
            savePlan(PlanInput(kind = PlanKind.PAYMENT, title = "Интернет", text = "", repeat = Repeat.MONTH, type = TxType.EXPENSE, start = today.minusMonths(1), end = null, amount = 200_00, automatic = true, enabled = true, accountId = "main", categoryId = "DefaultHome"))
        }
        assertEquals(2, repo.applyAutomaticPayments())
        assertEquals(0, repo.applyAutomaticPayments())
        assertEquals(today, ledger.plans.single { it.uid == plan }.handled)
        assertEquals("DefaultHome", ledger.plans.single { it.uid == plan }.categoryId)
        assertEquals(-450_00, balance())
    }

    private fun entries(bytes: ByteArray, skip: Int): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes, skip, bytes.size - skip)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                out[e.name] = zip.readBytes()
            }
        }
        return out
    }

    @Test
    fun oldBackupsAreReadAndStrippedOfWhatIsNotUsed() = runBlocking {
        repo.edit { saveTx(expense(100_00)) }
        val file = legacy()
        repo.wipe()
        val preview = repo.prepareImport(ByteArrayInputStream(file))
        assertEquals(BackupFormat.LEGACY, preview.format)
        repo.applyImport(preview, ImportMode.REPLACE)
        assertEquals(-100_00, balance())
        database().use {
            val tables = it.tableNames()
            assertFalse("sync_action" in tables)
            assertFalse("user_profile" in tables)
        }
        // Neither does the e-mail address travel on into a new backup.
        val db = entries(exported(), 0).getValue("data.db")
        assertFalse(String(db, Charsets.ISO_8859_1).contains("someone@example.com"))
    }

    @Test
    fun ratingsSurviveImportingAnOldFileAgain() = runBlocking {
        val id = repo.edit { saveTx(expense(100_00, necessity = 3)) }
        val preview = repo.prepareImport(ByteArrayInputStream(legacy()))
        assertNull(preview.ledger.txById.getValue(id).necessity)
        repo.applyImport(preview, ImportMode.REPLACE)
        assertEquals(3, ledger.txById.getValue(id).necessity)
        assertEquals(-100_00, balance())
    }

    @Test
    fun nativeBackupRestoresEverything() = runBlocking {
        repo.edit {
            saveTx(expense(100_00, necessity = 9))
            meta("monthBudget", "5000000")
        }
        repo.photoFile("photo_a.jpg").writeBytes(byteArrayOf(1, 2, 3))
        repo.edit { saveTx(expense(200_00).copy(newPhotos = listOf("photo_a.jpg"))) }
        val saved = ledger
        val bytes = exported(mapOf("accent" to "CYAN"))

        repo.close()
        repo = fresh()
        val preview = repo.prepareImport(ByteArrayInputStream(bytes))
        assertEquals(BackupFormat.NATIVE, preview.format)
        assertEquals(mapOf("accent" to "CYAN"), preview.settings)
        assertEquals(1, preview.photoCount)
        repo.applyImport(preview, ImportMode.REPLACE)
        assertEquals(saved.txs, ledger.txs)
        assertEquals(saved.accounts, ledger.accounts)
        assertEquals(5_000_000, ledger.monthBudget)
        assertArrayEquals(byteArrayOf(1, 2, 3), repo.photoFile("photo_a.jpg").readBytes())
    }

    @Test
    fun damagedFilesAreRefused() = runBlocking {
        repo.edit { saveTx(expense(100_00)) }
        val good = exported()
        val flipped = good.clone().also { it[good.size / 2] = (it[good.size / 2] + 1).toByte() }
        val bad = listOf(
            ByteArray(0), "hello".toByteArray(), good.copyOf(good.size / 2), flipped,
            ByteArray(8) { 8 } + "PKxx".toByteArray(), legacy(withMeta = false), legacy().let { it.copyOf(it.size / 2) },
        )
        for ((i, bytes) in bad.withIndex()) {
            try {
                repo.prepareImport(ByteArrayInputStream(bytes))
                throw AssertionError("accepted bad file $i")
            } catch (e: DataError) {
                // expected
            }
        }
        assertEquals(1, ledger.txs.size)
    }

    @Test
    fun aBackupThatArrivesDifferentIsReported() = runBlocking {
        val out = ByteArrayOutputStream()
        try {
            repo.exportNative(emptyMap(), { ByteArrayInputStream(out.toByteArray().dropLast(1).toByteArray()) }) { out }
            throw AssertionError("must fail")
        } catch (e: DataError) {
            // expected
        }
        out.reset()
        assertEquals(0, repo.exportNative(emptyMap(), { ByteArrayInputStream(out.toByteArray()) }) { out })
    }

    @Test
    fun lostPhotosAreCounted() = runBlocking {
        repo.photoFile("photo_a.jpg").writeBytes(byteArrayOf(1, 2, 3))
        repo.edit { saveTx(expense(200_00).copy(newPhotos = listOf("photo_a.jpg"))) }
        repo.photoFile("photo_a.jpg").delete()
        val out = ByteArrayOutputStream()
        assertEquals(1, repo.exportNative(emptyMap()) { out })
        val preview = repo.prepareImport(ByteArrayInputStream(out.toByteArray()))
        assertEquals(1, preview.missingPhotos)
        repo.discard(preview)
    }

    @Test
    fun mergeTakesNewAndLaterRecords() = runBlocking {
        val shared = repo.edit { saveTx(expense(100_00, comment = "old")) }
        val other = exported()

        // Later, here: one record is edited and one added.
        repo.close()
        clock = Clock.fixed(Instant.parse("2026-12-02T10:00:00Z"), ZoneOffset.UTC)
        repo = Repository(context, clock, Dispatchers.Unconfined).also { it.load() }
        repo.edit { saveTx(expense(150_00, comment = "new").copy(uid = shared)) }
        val mine = repo.edit { saveTx(expense(10_00)) }
        val newer = exported()

        // The older file changes nothing.
        repo.applyImport(repo.prepareImport(ByteArrayInputStream(other)), ImportMode.MERGE)
        assertEquals("new", ledger.txById.getValue(shared).comment)
        assertEquals(-160_00, balance())

        // Merging the newer file into the older state brings both changes.
        repo.applyImport(repo.prepareImport(ByteArrayInputStream(other)), ImportMode.REPLACE)
        assertEquals("old", ledger.txById.getValue(shared).comment)
        val taken = repo.applyImport(repo.prepareImport(ByteArrayInputStream(newer)), ImportMode.MERGE)
        assertTrue(taken >= 2)
        assertEquals("new", ledger.txById.getValue(shared).comment)
        assertNotNull(ledger.txById[mine])
        assertEquals(-160_00, balance())
    }

    @Test
    fun mergeNeverCountsAnOperationTwice() = runBlocking {
        val cash = repo.edit { saveAccount(AccountInput(title = "cash", icon = "wallet", color = -1, currency = "USD", ignoreInBalance = false, comment = ""), today) }
        val card = repo.edit { saveAccount(AccountInput(title = "card", icon = "cards", color = -1, currency = "USD", ignoreInBalance = false, comment = ""), today) }
        val id = repo.edit { saveTx(expense(100_00)) }
        val base = exported()

        // There it is moved to cash, here (later) to the card.
        reopen("2026-12-02T10:00:00Z")
        repo.edit { saveTx(expense(100_00, account = cash).copy(uid = id)) }
        val theirs = exported()
        repo.applyImport(repo.prepareImport(ByteArrayInputStream(base)), ImportMode.REPLACE)
        reopen("2026-12-03T10:00:00Z")
        repo.edit { saveTx(expense(100_00, account = card).copy(uid = id)) }
        repo.applyImport(repo.prepareImport(ByteArrayInputStream(theirs)), ImportMode.MERGE)

        assertEquals(card, ledger.txById.getValue(id).accountId)
        assertEquals(-100_00, balance(card) + balance(cash) + balance())
        assertEquals(-100_00, balance(card))
        database().use {
            assertEquals("1", it.single("SELECT count(*) FROM sync_link WHERE entityUid = ? AND otherType = 'Account' AND isRemoved = 0", id))
        }
    }

    @Test
    fun builtInsNeverOverrideImportedOnes() = runBlocking {
        repo.edit { saveCategory(CategoryInput(uid = "DefaultTransport", title = "Rides", type = TxType.EXPENSE, icon = "transport", color = -1, limit = 0, necessity = null, excluded = false)) }
        val mine = legacy()
        repo.close()
        clock = Clock.fixed(Instant.parse("2027-01-10T10:00:00Z"), ZoneOffset.UTC)
        repo = fresh()
        repo.edit { saveTx(expense(1_00)) }
        repo.applyImport(repo.prepareImport(ByteArrayInputStream(mine)), ImportMode.MERGE)
        assertEquals("Rides", ledger.categoryById.getValue("DefaultTransport").title)
    }

    @Test
    fun unknownPaymentsOfAnOldFileAreKeptAndReported() = runBlocking {
        repo.edit {
            savePlan(PlanInput(kind = PlanKind.PAYMENT, title = "rent", text = "", repeat = Repeat.QUARTER, type = TxType.EXPENSE, start = today, end = null, amount = 100_00, automatic = false, enabled = true, accountId = "main", categoryId = "DefaultHome"))
            savePlan(PlanInput(kind = PlanKind.REMINDER, title = "note", text = "t", repeat = Repeat.WEEK2, type = null, start = today, end = null, amount = 0, automatic = false, enabled = true, accountId = null, categoryId = null))
        }
        // A regular payment in a layout MoneyLog does not know.
        val file = legacy { db ->
            db.execSQL("INSERT INTO reminding (uid, title, period, startDate, enabled, isRemoved, amount, remindingType, addAutomatically) VALUES ('theirs', 'x', 'Custom', '2020-01-01', 1, 0, 5, 'somethingElse', 1)")
        }
        repo.close()
        repo = fresh()
        repo.applyImport(repo.prepareImport(ByteArrayInputStream(file)), ImportMode.REPLACE)
        assertEquals(listOf("note"), ledger.plans.map { it.title })
        assertEquals(1, ledger.foreignPlans)
        assertEquals(0, repo.applyAutomaticPayments())
        database().use { assertEquals("somethingElse", it.single("SELECT remindingType FROM reminding WHERE uid = 'theirs'")) }
    }

    @Test
    fun automaticPaymentsAreEnteredOnceEvenWhenAskedTwiceAtOnce() = runBlocking {
        repo.close()
        repo = Repository(context, clock, Dispatchers.IO).also { it.load() }
        repo.edit {
            savePlan(PlanInput(kind = PlanKind.PAYMENT, title = "net", text = "", repeat = Repeat.DAY, type = TxType.EXPENSE, start = today.minusDays(4), end = null, amount = 10_00, automatic = true, enabled = true, accountId = "main", categoryId = "DefaultHome"))
        }
        val added = List(4) { async(Dispatchers.Default) { repo.applyAutomaticPayments() } }.awaitAll()
        assertEquals(5, added.sum())
        assertEquals(5, ledger.txs.size)
    }

    @Test
    fun allAccountsOnHomeKeepsTheLastSingleAccount() = runBlocking {
        repo.edit { setHomeAccount("") }
        assertEquals("", ledger.homeAccountChoice)
        assertEquals("main", ledger.userSettings["defaultAccountDisplayUid"])
    }

    private fun account(currency: String, balance: Long?) = runBlocking {
        repo.edit { saveAccount(AccountInput(title = "acc $currency", icon = "wallet", color = -1, currency = currency, ignoreInBalance = false, comment = "", balance = balance), today) }
    }

    @Test
    fun anAdjustmentWithoutARateIsRefusedInsteadOfCountingAsZero() = runBlocking {
        try {
            account("RUB", 69_134_00)
            throw AssertionError("must fail")
        } catch (e: DataError) {
            assertTrue(ledger.txs.isEmpty())
        }
        repo.edit { setRate("RUB", "USD", 5.5) }
        val uid = account("RUB", 100_00)
        assertEquals(550_00, ledger.txs.single().amountMain)
        assertEquals(100_00, ledger.accountById.getValue(uid).balance)
    }

    @Test
    fun theMainCurrencyCanBeChangedWhileOnlyAdjustmentsExist() = runBlocking {
        // As a friend's phone had it: main currency from the region, the account in another one.
        repo.edit { setMainCurrency("RUB") }
        repo.edit { setRate("USD", "RUB", 0.2) }
        val uid = account("USD", 69_134_00)
        assertEquals(13_826_80, ledger.txs.single().amountMain)
        assertFalse(ledger.mainCurrencyLocked)

        repo.edit { setMainCurrency("USD") }
        assertEquals("USD", ledger.mainCurrency)
        assertEquals(69_134_00, ledger.txs.single().amountMain)
        assertEquals("USD", ledger.accountById.getValue("main").currency)
        assertEquals(69_134_00, ledger.totalBalance())

        // After a real operation the currency is fixed.
        repo.edit { saveTx(expense(100, account = uid)) }
        assertTrue(ledger.mainCurrencyLocked)
        try {
            repo.edit { setMainCurrency("USD") }
            throw AssertionError("must fail")
        } catch (e: DataError) {
            assertEquals("USD", ledger.mainCurrency)
        }
    }

    @Test
    fun aRateSetLaterGivesOldAdjustmentsTheirAmount() = runBlocking {
        // An adjustment that was written with 0 by an earlier version.
        repo.edit { setRate("RUB", "USD", 5.0) }
        account("RUB", 200_00)
        database().use { it.execSQL("UPDATE `transaction` SET amountInDefaultCurrency = 0") }
        repo.close()
        repo = Repository(context, clock, Dispatchers.Unconfined).also { it.load() }
        assertEquals(0, ledger.txs.single().amountMain)
        repo.edit { setRate("RUB", "USD", 6.0) }
        assertEquals(1200_00, ledger.txs.single().amountMain)
    }

    @Test
    fun snapshotsAndRecovery() = runBlocking {
        repo.edit { saveTx(expense(100_00)) }
        clock = Clock.fixed(Instant.parse("2026-12-02T10:00:00Z"), ZoneOffset.UTC)
        repo.close()
        repo = Repository(context, clock, Dispatchers.Unconfined).also { it.load() }
        repo.edit { saveTx(expense(200_00)) }
        assertEquals(2, repo.snapshots().size)

        repo.wipe()
        assertTrue(ledger.txs.isEmpty())
        val safety = repo.snapshots().first { !it.automatic }
        repo.restore(safety)
        assertEquals(2, ledger.txs.size)

        // A destroyed database is set aside and the newest copy comes back.
        repo.close()
        repo.databaseFile.writeBytes(ByteArray(8192) { 7 })
        repo = Repository(context, clock, Dispatchers.Unconfined).also { it.load() }
        assertTrue(repo.state.value is RepoState.Ready)
        assertNotNull(repo.recoveredFrom)
        assertTrue(repo.databaseFile.parentFile!!.listFiles()!!.any { it.name.startsWith("damaged-") })
    }

    @Test
    fun aBrokenSnapshotIsSkipped() = runBlocking {
        repo.edit { saveTx(expense(100_00)) }
        reopen("2026-12-02T10:00:00Z")
        repo.edit { saveTx(expense(200_00)) }
        repo.close()
        val newest = repo.snapshots().first().file
        newest.writeBytes(newest.readBytes().let { it.copyOf(it.size / 2) })
        repo.databaseFile.writeBytes(ByteArray(8192) { 7 })
        reopen("2026-12-02T11:00:00Z")
        assertTrue(repo.state.value is RepoState.Ready)
        // The older copy was taken before the very first operation.
        assertEquals(0, ledger.txs.size)
        assertNotNull(repo.recoveredFrom)
    }

    @Test
    fun aVanishedDatabaseComesBackFromACopy() = runBlocking {
        repo.edit { saveTx(expense(100_00)) }
        reopen("2026-12-02T10:00:00Z")
        repo.edit { saveTx(expense(200_00)) }
        repo.close()
        repo.databaseFile.delete()
        reopen("2026-12-02T11:00:00Z")
        assertEquals(1, ledger.txs.size)
        assertNotNull(repo.recoveredFrom)
    }

    @Test
    fun withoutAnyCopyNothingIsOverwritten() = runBlocking {
        repo.close()
        File(context.filesDir, "snapshots").deleteRecursively()
        val junk = ByteArray(8192) { 7 }
        repo.databaseFile.writeBytes(junk)
        reopen("2026-12-02T11:00:00Z")
        assertTrue(repo.state.value is RepoState.Failed)
        assertArrayEquals(junk, repo.databaseFile.readBytes())

        repo.startOver()
        assertTrue(repo.state.value is RepoState.Ready)
        assertTrue(ledger.txs.isEmpty())
        val kept = repo.databaseFile.parentFile!!.listFiles()!!.single { it.name.startsWith("damaged-") && it.name.endsWith(".db") }
        assertArrayEquals(junk, kept.readBytes())
    }

    @Test
    fun wipingStaysWipedAfterARestart() = runBlocking {
        repo.edit { saveTx(expense(100_00)) }
        repo.wipe()
        reopen("2026-12-01T11:00:00Z")
        assertTrue(ledger.txs.isEmpty())
        assertNull(repo.recoveredFrom)
    }

    @Test
    fun spreadsheets() = runBlocking {
        repo.edit { saveTx(expense(123_45, comment = "=1+1; \"кофе\"")) }
        val csv = ByteArrayOutputStream().also { Export.csv(ledger, it) }.toByteArray().toString(Charsets.UTF_8)
        assertEquals(0xFEFF, csv[0].code)
        assertTrue(csv, csv.contains("-123.45;USD"))
        assertTrue(csv, csv.contains("\"'=1+1; \"\"кофе\"\"\""))
        val xlsx = ByteArrayOutputStream().also { Export.xlsx(ledger, it, java.time.LocalDateTime.of(2026, 12, 1, 10, 0)) }.toByteArray()
        val sheet = entries(xlsx, 0).getValue("xl/worksheets/sheet1.xml").toString(Charsets.UTF_8)
        assertTrue(sheet.contains("<v>-123.45</v>"))
        javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(ByteArrayInputStream(sheet.toByteArray()))
        Unit
    }

    // ---- against a real backup of the old app (only when one is supplied) ----------------

    private fun realBackup(): File? = System.getProperty("moneylog.realBackup")?.let { File(it) }?.takeIf { it.isFile }

    @Test
    fun realBackupImportsExactlyAndTravelsOn() = runBlocking {
        val file = realBackup()
        assumeTrue(file != null)
        val source = entries(file!!.readBytes(), 8)
        val raw = File(context.cacheDir, "raw.db").apply { writeBytes(source.getValue(LegacyBackup.DB_NAME)) }
        val preview = repo.prepareImport(file.inputStream())
        assertEquals(0, preview.missingPhotos)
        repo.applyImport(preview, ImportMode.REPLACE)

        openDatabase(raw).use { db ->
            fun count(sql: String) = db.single(sql)!!.toInt()
            assertEquals(count("SELECT count(*) FROM `transaction` WHERE isRemoved = 0"), ledger.txs.size)
            assertEquals(count("SELECT count(*) FROM transfer WHERE isRemoved = 0"), ledger.transfers.size)
            assertEquals(count("SELECT count(*) FROM category"), ledger.categories.size)
            assertEquals(count("SELECT count(*) FROM account"), ledger.accounts.size)
            db.each("SELECT uid, value FROM account_balance") { assertEquals(it.getLong(1), balance(it.getString(0))) }
        }
        assertTrue(ledger.txs.all { it.accountId != null })
        assertEquals(source.keys.count { it.startsWith("photos/") }, repo.photoDir.listFiles()!!.size)
        // Recalculating from the operations gives the stored balances of the living accounts.
        assertEquals(0, repo.edit { recalculateBalances() })

        repo.edit { saveTx(expense(100_00, necessity = 5, comment = "check")) }
        val saved = ledger
        val photos = repo.photoDir.listFiles()!!.associate { it.name to it.readBytes() }
        val out = exported()
        val database = entries(out, 0).getValue("data.db")
        println("REAL: old file ${file.length()} bytes, own file ${out.size} bytes, database ${database.size} bytes")
        assertTrue(out.size < file.length())

        repo.close()
        repo = fresh()
        repo.applyImport(repo.prepareImport(ByteArrayInputStream(out)), ImportMode.REPLACE)
        assertEquals(saved.txs, ledger.txs)
        assertEquals(saved.transfers, ledger.transfers)
        assertEquals(saved.accounts, ledger.accounts)
        assertEquals(saved.categories, ledger.categories)
        assertEquals(saved.tags, ledger.tags)
        assertEquals(saved.plans, ledger.plans)
        assertEquals(saved.rates, ledger.rates)
        for ((name, bytes) in photos) assertArrayEquals(name, bytes, repo.photoFile(name).readBytes())
        println("REAL: ${ledger.txs.size} tx, ${ledger.transfers.size} transfers, ${ledger.categories.size} categories")
    }
}
