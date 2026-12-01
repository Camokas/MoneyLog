package dev.moneylog

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import dev.moneylog.core.Ledger
import dev.moneylog.core.PlanKind
import dev.moneylog.core.Repeat
import dev.moneylog.core.TxType
import dev.moneylog.data.CategoryInput
import dev.moneylog.data.ImportMode
import dev.moneylog.data.PlanInput
import dev.moneylog.data.RepoState
import dev.moneylog.data.Repository
import dev.moneylog.data.TxInput
import dev.moneylog.data.sha256
import dev.moneylog.net.ApkCheck
import dev.moneylog.net.CloudAuthError
import dev.moneylog.net.CloudKey
import dev.moneylog.net.DropboxAuth
import dev.moneylog.net.HttpResponse
import dev.moneylog.net.NetError
import dev.moneylog.net.Release
import dev.moneylog.net.SyncMode
import dev.moneylog.net.SyncResult
import dev.moneylog.net.Updates
import dev.moneylog.net.Versions
import dev.moneylog.net.WrongPassword
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
import java.time.ZoneId
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NetTest {
    private companion object {
        const val PASSWORD = "correct horse battery"
    }

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val today: LocalDate = LocalDate.of(2026, 12, 1)
    private val net = FakeNet()
    private var now: Instant = Instant.parse("2026-12-01T10:00:00Z")
    private val pauses = ArrayList<Long>()

    private val clock = object : Clock() {
        override fun instant() = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?) = this
    }

    private fun later(seconds: Long = 60) {
        now = now.plusSeconds(seconds)
    }

    /** A second phone: the same app with its own storage. */
    private class Phone(base: Context, private val name: String) : ContextWrapper(base) {
        override fun getDatabasePath(db: String): File = super.getDatabasePath("$name-$db")
        override fun getFilesDir(): File = File(super.getFilesDir(), name).apply { mkdirs() }
        override fun getCacheDir(): File = File(super.getCacheDir(), name).apply { mkdirs() }
        override fun getSharedPreferences(file: String, mode: Int): SharedPreferences =
            super.getSharedPreferences("$name-$file", mode)
    }

    private inner class Device(name: String) {
        val context = Phone(app, name)
        val repo = Repository(context, clock, Dispatchers.Unconfined)
        val online = Online(context, repo, net, defaultKey = "", installed = "1.0.0", clock = { now.toEpochMilli() }, io = Dispatchers.Unconfined)

        init {
            java.util.Locale.setDefault(java.util.Locale("ru", "KZ"))
            runBlocking { repo.load() }
        }

        val ledger: Ledger get() = (repo.state.value as RepoState.Ready).ledger

        fun signIn() = runBlocking {
            val url = online.signInUrl("abcdefghij12345")
            net.challenge = url.substringAfter("code_challenge=").substringBefore('&')
            online.finishSignIn(" good ")
        }

        fun connect(password: String = PASSWORD) = runBlocking {
            signIn()
            online.setPassword(password)
        }

        /** An operation with the picture [name]. */
        fun photograph(name: String) {
            repo.photoFile(name).writeBytes(name.toByteArray())
            change {
                saveTx(
                    TxInput(
                        type = TxType.EXPENSE, accountId = "main", categoryId = "DefaultCafe", amount = 1_00, currency = "KZT",
                        amountOnAccount = 1_00, amountMain = 1_00, date = today, newPhotos = listOf(name),
                    ),
                )
            }
        }

        /** The cloud as version 1.0.0 left it: a plain ledger and plain photos. */
        fun leavePlainCopy() = runBlocking {
            net.files.clear()
            net.put("/ledger.mlog", repo.exportLedger(repo.generation))
            for (name in repo.referencedPhotos()) net.put("/photos/$name", repo.photoFile(name).readBytes())
        }

        fun sync(mode: SyncMode? = null): SyncResult = runBlocking {
            later()
            online.synchronise(mode)
        }

        fun spend(amount: Long, comment: String = "", category: String = "DefaultProducts"): String = runBlocking {
            later()
            repo.edit {
                saveTx(
                    TxInput(
                        type = TxType.EXPENSE, accountId = "main", categoryId = category, amount = amount, currency = "KZT",
                        amountOnAccount = amount, amountMain = amount, date = today, comment = comment,
                    ),
                )
            }
        }

        fun change(block: dev.moneylog.data.Editor.() -> Unit) = runBlocking {
            later()
            repo.edit(block)
        }
    }

    private val phones = ArrayList<Device>()
    private fun phone(name: String) = Device(name).also { phones.add(it) }

    @After
    fun close() = runBlocking { phones.forEach { it.repo.close() } }

    private fun assertSame(a: Ledger, b: Ledger) {
        assertEquals(a.txs.map { it.copy(created = "") }.sortedBy { it.uid }, b.txs.map { it.copy(created = "") }.sortedBy { it.uid })
        assertEquals(a.accounts.map { it.uid to it.balance }.toSet(), b.accounts.map { it.uid to it.balance }.toSet())
        assertEquals(a.categories.map { it.uid to it.title }.toSet(), b.categories.map { it.uid to it.title }.toSet())
        assertEquals(a.plans.map { it.uid to it.handled }.toSet(), b.plans.map { it.uid to it.handled }.toSet())
    }

    // ---- signing in ----------------------------------------------------------------------

    @Test
    fun signsInWithPkceAndRefusesAWrongCode() = runBlocking {
        val a = phone("a")
        val url = a.online.signInUrl("  ABCDEFGHIJ12345 ")
        assertTrue(url.startsWith("https://www.dropbox.com/oauth2/authorize?client_id=abcdefghij12345"))
        assertTrue(url.contains("code_challenge_method=S256"))
        assertTrue(url.contains("token_access_type=offline"))
        val verifier = a.online.sync.verifier!!
        assertTrue(url.contains(DropboxAuth.challenge(verifier)))
        assertFalse(url.contains(verifier))
        net.challenge = DropboxAuth.challenge(verifier)
        try {
            a.online.finishSignIn("bad")
            throw AssertionError("must fail")
        } catch (e: NetError) {
            assertFalse(a.online.sync.status.value.connected)
        }
        a.online.finishSignIn("good")
        assertTrue(a.online.sync.status.value.connected)
        assertNull("the verifier is used up", a.online.sync.verifier)
    }

    @Test
    fun rejectsSomethingThatIsNotAKey() {
        val a = phone("a")
        for (bad in listOf("", "hello world", "https://dropbox.com", "short")) {
            try {
                a.online.signInUrl(bad)
                throw AssertionError("accepted $bad")
            } catch (e: NetError) {
                // expected
            }
        }
    }

    // ---- encryption ----------------------------------------------------------------------

    private fun sealedPhotos() = net.files.keys.filter { it.startsWith("/enc-") }

    private fun ledgerIsSealed() = CloudKey.header(net.files.getValue("/ledger.mlog").content) != null

    private fun contains(haystack: ByteArray, needle: String): Boolean =
        String(haystack, Charsets.ISO_8859_1).contains(String(needle.toByteArray(), Charsets.ISO_8859_1))

    @Test
    fun aSealedFileOpensOnlyUntouchedAndUnderItsName() {
        val key = CloudKey.create(PASSWORD)
        val text = "hello, мир".toByteArray()
        val sealed = key.seal("ledger", text)
        assertArrayEquals(text, key.open("ledger", sealed))
        assertFalse(contains(sealed, "hello"))
        assertFalse("a new nonce every time", sealed.contentEquals(key.seal("ledger", text)))
        assertNull(key.open("photo:x", sealed))
        for (i in listOf(0, 9, 14, 30, 45, sealed.size - 1)) {
            assertNull("byte $i", key.open("ledger", sealed.clone().also { it[i] = (it[i] + 1).toByte() }))
        }
        assertNull(key.open("ledger", sealed.copyOf(sealed.size - 1)))
        val header = CloudKey.header(sealed)!!
        assertArrayEquals(text, CloudKey.derive(PASSWORD, header).open("ledger", sealed))
        assertNull(CloudKey.derive("another password", header).open("ledger", sealed))
        assertArrayEquals(text, CloudKey.decode(key.encode())!!.open("ledger", sealed))
        assertNull(CloudKey.header(ByteArray(100)))
        assertNull(CloudKey.decode("nonsense"))
    }

    @Test
    fun thePasswordMayBeTypedInEitherUnicodeForm() {
        val key = CloudKey.create("пароль-ёжик")
        val sealed = key.seal("ledger", byteArrayOf(1))
        val typed = java.text.Normalizer.normalize(" пароль-ёжик ", java.text.Normalizer.Form.NFD)
        assertNotNull(CloudKey.derive(typed, CloudKey.header(sealed)!!).open("ledger", sealed))
        assertFalse(CloudKey.acceptable("  1234567  "))
        assertTrue(CloudKey.acceptable("12345678"))
    }

    @Test
    fun dropboxReceivesNothingReadable() {
        val a = phone("a")
        a.spend(100_00, "secret grocery note")
        a.photograph("photo_secret.jpg")
        a.connect()
        a.sync()
        assertTrue(ledgerIsSealed())
        for ((path, file) in net.files) {
            assertFalse(path, path.contains("photo_secret"))
            for (word in listOf("secret grocery note", "photo_secret", "DefaultCafe", "SQLite", "manifest", PASSWORD)) {
                assertFalse("$word in $path", contains(file.content, word))
            }
        }
        val stored = a.context.getSharedPreferences("sync", 0).all.values.joinToString()
        assertFalse("the password is not stored", stored.contains(PASSWORD))
    }

    @Test
    fun nothingIsSentBeforeThePasswordIsSet() {
        val a = phone("a")
        a.spend(100_00)
        a.signIn()
        assertTrue(a.online.sync.status.value.passwordNeeded)
        assertFalse(a.online.autoSyncAllowed)
        assertEquals(SyncResult.NeedsPassword, a.sync())
        assertEquals(SyncResult.NeedsPassword, a.sync(SyncMode.TAKE_PHONE))
        assertTrue(net.files.isEmpty())
        try {
            runBlocking { a.online.setPassword("short") }
            throw AssertionError("accepted")
        } catch (e: NetError) {
            assertTrue(a.online.sync.status.value.passwordNeeded)
        }
    }

    @Test
    fun anotherPhoneNeedsTheSamePassword() {
        val a = phone("a")
        a.spend(100_00)
        a.connect()
        a.sync()
        val cloud = net.files.getValue("/ledger.mlog").rev
        val b = phone("b")
        b.signIn()
        try {
            runBlocking { b.online.setPassword("not the same one") }
            throw AssertionError("accepted")
        } catch (e: WrongPassword) {
            assertTrue(b.online.sync.status.value.passwordNeeded)
        }
        assertEquals(SyncResult.NeedsPassword, b.sync())
        assertEquals(cloud, net.files.getValue("/ledger.mlog").rev)
        runBlocking { b.online.setPassword(PASSWORD) }
        b.sync()
        assertSame(a.ledger, b.ledger)
    }

    @Test
    fun aCopyUnderAnotherPasswordIsNeverOverwritten() {
        val a = phone("a")
        a.connect()
        a.sync()
        // The files were deleted by hand and written anew from a phone with a new password.
        net.files.clear()
        val b = phone("b")
        b.spend(5_00)
        b.connect("a brand new password")
        b.sync()
        val theirs = net.files.getValue("/ledger.mlog").rev
        a.spend(7_00)
        assertEquals(SyncResult.NeedsPassword, a.sync(SyncMode.TAKE_PHONE))
        assertTrue(a.online.sync.status.value.passwordNeeded)
        assertEquals(theirs, net.files.getValue("/ledger.mlog").rev)
    }

    @Test
    fun theUnencryptedCopyOfVersionOneIsTakenOverAndRemoved() {
        val old = phone("old")
        val theirs = old.spend(100_00, "from the old copy")
        old.photograph("photo_old.jpg")
        old.leavePlainCopy()

        val b = phone("b")
        val mine = b.spend(2_00)
        b.connect()
        assertEquals(SyncResult.NeedsChoice, b.sync())
        assertEquals("nothing changes before the choice", 2, net.files.size)
        b.sync(SyncMode.MERGE)
        assertNotNull(b.ledger.txById[theirs])
        assertNotNull(b.ledger.txById[mine])
        assertArrayEquals("photo_old.jpg".toByteArray(), b.repo.photoFile("photo_old.jpg").readBytes())
        assertTrue(ledgerIsSealed())
        assertEquals(1, sealedPhotos().size)
        assertFalse(net.files.keys.any { it.startsWith("/photos/") })
        assertFalse((b.sync() as SyncResult.Done).sent)
    }

    @Test
    fun aPhoneThatSyncedBeforeTheUpdateSealsItsOwnCopy() {
        val a = phone("a")
        a.photograph("photo_a.jpg")
        a.leavePlainCopy()
        // As after updating from 1.0.0: connected, synced, and no key yet.
        a.signIn()
        a.online.sync.succeeded(net.files.getValue("/ledger.mlog").rev, now.toEpochMilli())
        assertTrue(a.online.sync.status.value.passwordNeeded)
        runBlocking { a.online.setPassword(PASSWORD) }
        val result = a.sync() as SyncResult.Done
        assertTrue(result.sent)
        assertTrue(ledgerIsSealed())
        assertEquals(1, sealedPhotos().size)
        assertEquals(2, net.files.size)
    }

    @Test
    fun anInterruptedTakeOverIsFinishedLater() {
        val old = phone("old")
        old.photograph("photo_1.jpg")
        old.photograph("photo_2.jpg")
        old.leavePlainCopy()
        val b = phone("b")
        b.connect()
        val full = HttpResponse(409, emptyMap(), """{"error_summary":"path/insufficient_space/"}""".toByteArray())

        // A sealed photo cannot be uploaded: the old copy stays whole.
        net.trouble.add({ r: dev.moneylog.net.HttpRequest -> r.url.endsWith("files/upload") } to full)
        try {
            b.sync()
            throw AssertionError("must fail")
        } catch (e: NetError) {
            assertFalse(ledgerIsSealed())
            assertEquals(2, net.files.keys.count { it.startsWith("/photos/") })
        }
        // The old photos cannot be removed: reported, and tried again.
        net.trouble.add({ r: dev.moneylog.net.HttpRequest -> r.url.endsWith("files/delete_v2") } to full)
        try {
            b.sync(SyncMode.TAKE_CLOUD)
            throw AssertionError("must fail")
        } catch (e: NetError) {
            assertTrue(ledgerIsSealed())
            assertEquals(2, net.files.keys.count { it.startsWith("/photos/") })
        }
        b.sync()
        assertEquals(0, net.files.keys.count { it.startsWith("/photos/") })
        assertEquals(2, sealedPhotos().size)
        assertEquals(2, b.ledger.txs.size)
        assertTrue(b.repo.photoFile("photo_2.jpg").isFile)
    }

    @Test
    fun disconnectingForgetsTheKey() = runBlocking {
        val a = phone("a")
        a.connect()
        a.online.disconnect()
        assertNull(a.online.sync.key)
        a.signIn()
        assertTrue(a.online.sync.status.value.passwordNeeded)
    }

    // ---- syncing -------------------------------------------------------------------------

    @Test
    fun aSecondPhoneReceivesEverything() {
        val a = phone("a")
        for (name in listOf("photo_a.jpg", "photo_b.jpg", "photo_c.jpg")) a.repo.photoFile(name).writeBytes(name.toByteArray())
        a.spend(100_00, "bread")
        a.change {
            saveTx(
                TxInput(
                    type = TxType.EXPENSE, accountId = "main", categoryId = "DefaultCafe", amount = 5_00, currency = "KZT",
                    amountOnAccount = 5_00, amountMain = 5_00, date = today,
                    newPhotos = listOf("photo_a.jpg", "photo_b.jpg", "photo_c.jpg"), necessity = 4,
                ),
            )
        }
        a.connect()
        val first = a.sync() as SyncResult.Done
        assertEquals(3, first.photosSent)
        assertTrue("/ledger.mlog" in net.files)
        assertEquals(3, sealedPhotos().size)

        val b = phone("b")
        b.connect()
        val second = b.sync() as SyncResult.Done
        assertEquals(3, second.photosReceived)
        assertEquals(0, second.photosMissing)
        assertSame(a.ledger, b.ledger)
        assertArrayEquals("photo_b.jpg".toByteArray(), b.repo.photoFile("photo_b.jpg").readBytes())
    }

    @Test
    fun changesFromBothSidesMeetAndThenNothingMoves() {
        val a = phone("a")
        a.connect()
        a.sync()
        val b = phone("b")
        b.connect()
        b.sync()

        val fromA = a.spend(100_00, "a")
        // The category is renamed on one phone and merely used, later, on the other.
        a.change { saveCategory(CategoryInput(uid = "DefaultCafe", title = "Coffee", type = TxType.EXPENSE, icon = "coffee", color = -1, limit = 0, necessity = null, excluded = false)) }
        val fromB = b.spend(30_00, "b", "DefaultCafe")
        a.sync()
        b.sync()
        a.sync()
        assertNotNull(a.ledger.txById[fromB])
        assertNotNull(b.ledger.txById[fromA])
        assertEquals("Coffee", b.ledger.categoryById.getValue("DefaultCafe").title)
        assertEquals("Coffee", a.ledger.categoryById.getValue("DefaultCafe").title)
        assertEquals(-130_00, a.ledger.accountById.getValue("main").balance)
        assertSame(a.ledger, b.ledger)

        val uploads = net.uploads
        repeat(2) {
            val quiet = a.sync() as SyncResult.Done
            assertEquals(0, quiet.received)
            assertFalse(quiet.sent)
            assertFalse((b.sync() as SyncResult.Done).sent)
        }
        assertEquals("nothing new, nothing sent", uploads, net.uploads)
    }

    @Test
    fun deletionsAndLaterEditsTravel() {
        val a = phone("a")
        val gone = a.spend(100_00, "gone")
        val kept = a.spend(200_00, "old")
        a.connect()
        a.sync()
        val b = phone("b")
        b.connect()
        b.sync()

        b.change { setTxRemoved(gone, true) }
        b.change {
            saveTx(TxInput(uid = kept, type = TxType.EXPENSE, accountId = "main", categoryId = "DefaultHome", amount = 250_00, currency = "KZT", amountOnAccount = 250_00, amountMain = 250_00, date = today, comment = "new"))
        }
        b.sync()
        a.sync()
        assertNull(a.ledger.txById[gone])
        assertEquals("new", a.ledger.txById.getValue(kept).comment)
        assertEquals("DefaultHome", a.ledger.txById.getValue(kept).categoryId)
        assertEquals(-250_00, a.ledger.accountById.getValue("main").balance)
    }

    @Test
    fun aWriteInBetweenIsNeverOverwritten() {
        val a = phone("a")
        a.connect()
        a.sync()
        val b = phone("b")
        b.connect()
        b.sync()

        val fromA = a.spend(100_00)
        val fromB = b.spend(200_00)
        // While A is about to write, B gets there first.
        net.beforeUpload = "/ledger.mlog" to { b.sync() }
        a.sync()
        b.sync()
        assertNotNull(a.ledger.txById[fromB])
        assertNotNull(b.ledger.txById[fromA])
        assertSame(a.ledger, b.ledger)
    }

    @Test
    fun joiningTwoLedgersAsksFirst() {
        val a = phone("a")
        val fromA = a.spend(100_00)
        a.connect()
        a.sync()
        val b = phone("b")
        val fromB = b.spend(200_00)
        b.connect()
        val cloud = net.files.getValue("/ledger.mlog").content
        assertEquals(SyncResult.NeedsChoice, b.sync())
        assertTrue(b.online.sync.status.value.choiceNeeded)
        assertFalse(b.online.autoSyncAllowed)
        assertEquals(SyncResult.NeedsChoice, b.sync())
        assertArrayEquals(cloud, net.files.getValue("/ledger.mlog").content)
        assertNull(b.ledger.txById[fromA])

        b.sync(SyncMode.MERGE)
        assertNotNull(b.ledger.txById[fromA])
        assertNotNull(b.ledger.txById[fromB])
        assertFalse(b.online.sync.status.value.choiceNeeded)
        a.sync()
        assertSame(a.ledger, b.ledger)
    }

    @Test
    fun wipingThePhoneIsNeverUndoneBehindTheUsersBack() = runBlocking {
        val a = phone("a")
        a.spend(100_00)
        a.connect()
        a.sync()
        a.repo.wipe()
        assertTrue(a.online.sync.status.value.choiceNeeded)
        assertEquals(SyncResult.NeedsChoice, a.sync())
        assertTrue(a.ledger.txs.isEmpty())

        a.sync(SyncMode.TAKE_CLOUD)
        assertEquals(1, a.ledger.txs.size)
        assertFalse(a.online.sync.status.value.choiceNeeded)
    }

    @Test
    fun aRestoredCopyCanReplaceTheCloud() = runBlocking {
        val a = phone("a")
        a.spend(100_00)
        a.connect()
        a.sync()
        now = now.plusSeconds(86_400)
        a.spend(999_00, "mistake")
        a.sync()
        a.repo.restore(a.repo.snapshots().first { it.automatic })
        assertEquals(1, a.ledger.txs.size)
        assertEquals(SyncResult.NeedsChoice, a.sync())
        a.sync(SyncMode.TAKE_PHONE)
        val b = phone("b")
        b.connect()
        b.sync()
        assertEquals(listOf(100_00L), b.ledger.txs.map { it.amountMain })
    }

    @Test
    fun replacingByImportAsksButMergingByImportDoesNot() = runBlocking {
        val a = phone("a")
        a.spend(100_00)
        val file = ByteArrayOutputStream().also { out -> a.repo.exportNative(emptyMap()) { out } }.toByteArray()
        a.connect()
        a.sync()
        a.repo.applyImport(a.repo.prepareImport(ByteArrayInputStream(file)), ImportMode.MERGE)
        assertFalse(a.online.sync.status.value.choiceNeeded)
        a.repo.applyImport(a.repo.prepareImport(ByteArrayInputStream(file)), ImportMode.REPLACE)
        assertTrue(a.online.sync.status.value.choiceNeeded)
    }

    @Test
    fun aDamagedCloudFileChangesNothing() {
        val a = phone("a")
        a.connect()
        a.sync()
        val b = phone("b")
        b.spend(100_00)
        b.connect()
        net.put("/ledger.mlog", "not a ledger".toByteArray())
        val before = b.ledger
        try {
            b.sync(SyncMode.TAKE_CLOUD)
            throw AssertionError("must fail")
        } catch (e: Exception) {
            assertEquals(before.txs, b.ledger.txs)
            assertNotNull(b.online.sync.status.value.lastError)
        }
        // The user can still put things right from this phone.
        b.sync(SyncMode.TAKE_PHONE)
        assertNull(b.online.sync.status.value.lastError)
    }

    @Test
    fun theLedgerGoesUpOnlyAfterItsPhotos() {
        val a = phone("a")
        a.connect()
        a.sync()
        val ledger = net.files.getValue("/ledger.mlog").rev
        a.repo.photoFile("photo_x.jpg").writeBytes(byteArrayOf(1, 2, 3))
        a.change {
            saveTx(TxInput(type = TxType.EXPENSE, accountId = "main", categoryId = "DefaultCafe", amount = 1_00, currency = "KZT", amountOnAccount = 1_00, amountMain = 1_00, date = today, newPhotos = listOf("photo_x.jpg")))
        }
        val full = HttpResponse(409, emptyMap(), """{"error_summary":"path/insufficient_space/"}""".toByteArray())
        net.trouble.add({ r: dev.moneylog.net.HttpRequest -> r.url.endsWith("files/upload") } to full)
        try {
            a.sync()
            throw AssertionError("must fail")
        } catch (e: NetError) {
            assertEquals(ledger, net.files.getValue("/ledger.mlog").rev)
        }
        a.sync()
        assertEquals(1, sealedPhotos().size)
        assertFalse(ledger == net.files.getValue("/ledger.mlog").rev)
    }

    @Test
    fun aPhotoThatFailsToArriveIsFetchedNextTime() {
        val a = phone("a")
        a.repo.photoFile("photo_y.jpg").writeBytes(byteArrayOf(4, 5))
        a.change {
            saveTx(TxInput(type = TxType.EXPENSE, accountId = "main", categoryId = "DefaultCafe", amount = 1_00, currency = "KZT", amountOnAccount = 1_00, amountMain = 1_00, date = today, newPhotos = listOf("photo_y.jpg")))
        }
        a.connect()
        a.sync()
        val b = phone("b")
        b.connect()
        val broken = HttpResponse(409, emptyMap(), """{"error_summary":"path/restricted_content/"}""".toByteArray())
        net.trouble.add({ r: dev.moneylog.net.HttpRequest -> r.url.endsWith("files/download") && r.headers["Dropbox-API-Arg"]?.contains("/enc-") == true } to broken)
        try {
            b.sync()
            throw AssertionError("must fail")
        } catch (e: NetError) {
            // The operations arrived; only the picture is still missing.
            assertEquals(1, b.ledger.txs.size)
            assertFalse(b.online.sync.status.value.choiceNeeded)
        }
        assertEquals(1, (b.sync() as SyncResult.Done).photosReceived)
        assertArrayEquals(byteArrayOf(4, 5), b.repo.photoFile("photo_y.jpg").readBytes())
    }

    @Test
    fun losingTheConnectionIsReportedAndHarmless() {
        val a = phone("a")
        a.connect()
        a.sync()
        a.spend(100_00)
        net.offline = true
        try {
            a.sync()
            throw AssertionError("must fail")
        } catch (e: NetError) {
            assertNotNull(a.online.sync.status.value.lastError)
            assertTrue(a.online.sync.status.value.connected)
        }
        net.offline = false
        assertTrue((a.sync() as SyncResult.Done).sent)
        assertNull(a.online.sync.status.value.lastError)
    }

    @Test
    fun busyServersAreAskedAgain() = runBlocking {
        val a = phone("a")
        a.connect()
        val dropbox = dev.moneylog.net.Dropbox(a.online.sync, net, { now.toEpochMilli() }, { pauses.add(it) })
        repeat(2) {
            net.trouble.add({ _: dev.moneylog.net.HttpRequest -> true } to HttpResponse(429, mapOf("retry-after" to "3"), ByteArray(0)))
        }
        net.trouble.add({ _: dev.moneylog.net.HttpRequest -> true } to HttpResponse(503, emptyMap(), ByteArray(0)))
        assertNull(dropbox.find("/ledger.mlog"))
        assertEquals(listOf(3000L, 3000L, 4000L), pauses)
    }

    @Test
    fun anExpiredTokenIsRenewedAndAWithdrawnOneDisconnects() {
        val a = phone("a")
        a.connect()
        a.sync()
        net.expireToken()
        a.spend(1_00)
        assertTrue((a.sync() as SyncResult.Done).sent)

        net.expireToken()
        net.refreshWorks = false
        try {
            a.sync()
            throw AssertionError("must fail")
        } catch (e: CloudAuthError) {
            assertFalse(a.online.sync.status.value.connected)
            assertNotNull(a.online.sync.status.value.lastError)
        }
        // Signing in again carries on with the same password.
        net.refreshWorks = true
        a.signIn()
        assertFalse(a.online.sync.status.value.passwordNeeded)
    }

    @Test
    fun aPaymentDueOnTwoPhonesIsEnteredOnce() = runBlocking {
        val a = phone("a")
        a.change {
            savePlan(PlanInput(kind = PlanKind.PAYMENT, title = "net", text = "", repeat = Repeat.DAY, type = TxType.EXPENSE, start = today.plusDays(1), end = null, amount = 10_00, automatic = true, enabled = true, accountId = "main", categoryId = "DefaultHome"))
        }
        a.connect()
        a.sync()
        val b = phone("b")
        b.connect()
        b.sync()

        now = Instant.parse("2026-12-04T09:00:00Z")
        assertEquals(3, a.repo.applyAutomaticPayments())
        later()
        assertEquals(3, b.repo.applyAutomaticPayments())
        a.sync()
        b.sync()
        a.sync()
        assertEquals(3, a.ledger.txs.size)
        assertEquals(-30_00, a.ledger.accountById.getValue("main").balance)
        assertSame(a.ledger, b.ledger)
        assertEquals(0, a.repo.applyAutomaticPayments())
        assertEquals(0, b.repo.applyAutomaticPayments())
    }

    @Test
    fun disconnectingKeepsTheData() = runBlocking {
        val a = phone("a")
        a.spend(100_00)
        a.connect()
        a.sync()
        a.online.disconnect()
        assertFalse(a.online.sync.status.value.connected)
        assertEquals(1, a.ledger.txs.size)
        assertTrue("/ledger.mlog" in net.files)
        assertTrue(net.requests.last().endsWith("auth/token/revoke"))
    }

    // ---- updates -------------------------------------------------------------------------

    private fun release(version: String, apk: ByteArray, digest: String? = null, url: String? = null): String {
        val address = url ?: "https://github.com/${Updates.REPOSITORY}/releases/download/v$version/moneylog.apk"
        net.downloads[address] = apk
        val sum = digest ?: ("sha256:" + sha256(ByteArrayInputStream(apk)))
        return JSONObject()
            .put("tag_name", "v$version")
            .put("html_url", "https://github.com/x")
            .put("body", "notes")
            .put("assets", JSONArray().put(JSONObject().put("name", "moneylog.apk").put("browser_download_url", address).put("size", apk.size).put("digest", sum)))
            .toString()
    }

    @Test
    fun comparesVersions() {
        assertTrue(Versions.newer("1.0.1", "1.0.0"))
        assertTrue(Versions.newer("v1.10.0", "1.9.9"))
        assertTrue(Versions.newer("2", "1.99"))
        assertFalse(Versions.newer("1.0", "1.0.0"))
        assertFalse(Versions.newer("0.9", "1.0.0"))
        assertFalse(Versions.newer("2.0-beta", "1.0.0"))
        assertFalse(Versions.newer("latest", "1.0.0"))
    }

    @Test
    fun offersOnlyFilesThatCanBeVerified() {
        val updates = Updates(net)
        assertNull("no releases yet", updates.latest())
        net.releaseJson = release("1.1.0", byteArrayOf(1))
        assertEquals("1.1.0", updates.latest()!!.version)
        net.releaseJson = release("1.1.0", byteArrayOf(1), digest = "")
        assertNull(updates.latest())
        net.releaseJson = release("1.1.0", byteArrayOf(1), url = "https://example.com/moneylog.apk")
        assertNull(updates.latest())
    }

    @Test
    fun aDownloadMustMatchItsChecksum() {
        val updates = Updates(net)
        val apk = ByteArray(5000) { it.toByte() }
        net.releaseJson = release("1.1.0", apk)
        val found = updates.latest()!!
        val dir = File(app.cacheDir, "update")
        val file = updates.fetch(found, dir) {}
        assertArrayEquals(apk, file.readBytes())
        assertEquals("not an APK is noticed", true, ApkCheck.problem(app, file) != null)

        net.downloads[found.apkUrl] = apk.clone().also { it[10] = 99 }
        try {
            updates.fetch(found, dir) {}
            throw AssertionError("accepted a changed file")
        } catch (e: NetError) {
            assertTrue(dir.listFiles()!!.isEmpty())
        }
    }

    @Test
    fun looksOnceADayAndRemembersWhatItFound() = runBlocking {
        val a = phone("a")
        net.releaseJson = release("1.2.0", byteArrayOf(1, 2))
        a.online.checkForUpdate(manual = false)
        assertEquals("1.2.0", (a.online.update.value as UpdateState.Available).release.version)
        val asked = net.requests.size
        later(3600)
        a.online.checkForUpdate(manual = false)
        assertEquals(asked, net.requests.size)
        later(86_400)
        a.online.checkForUpdate(manual = false)
        assertEquals(asked + 1, net.requests.size)

        // After a restart the notice is still there, without asking again.
        val again = Online(a.context, a.repo, net, defaultKey = "", installed = "1.0.0", clock = { now.toEpochMilli() }, io = Dispatchers.Unconfined)
        assertTrue(again.update.value is UpdateState.Available)
        // Once installed, it is gone.
        val updated = Online(a.context, a.repo, net, defaultKey = "", installed = "1.2.0", clock = { now.toEpochMilli() }, io = Dispatchers.Unconfined)
        assertEquals(UpdateState.Idle, updated.update.value)
    }

    @Test
    fun checkingByHandSaysWhatHappened() = runBlocking {
        val a = phone("a")
        a.online.checkForUpdate(manual = true)
        assertEquals(UpdateState.UpToDate, a.online.update.value)
        net.offline = true
        a.online.checkForUpdate(manual = true)
        assertTrue(a.online.update.value is UpdateState.Failed)
        a.online.setAutoCheck(false)
        net.offline = false
        val asked = net.requests.size
        later(200_000)
        a.online.checkForUpdate(manual = false)
        assertEquals(asked, net.requests.size)
    }

    @Test
    fun aFileThatIsNotThisAppIsNotInstalled() = runBlocking {
        val a = phone("a")
        net.releaseJson = release("1.2.0", byteArrayOf(1, 2, 3))
        a.online.checkForUpdate(manual = true)
        a.online.downloadUpdate()
        val state = a.online.update.value as UpdateState.Failed
        assertNotNull(state.release)
    }

    @Test
    fun releaseSurvivesStorage() {
        val release = Release("1.2.0", "a\n\"b\"", "p", "u", 7, "0".repeat(64))
        assertEquals(release, Release.fromJson(release.toJson()))
        assertNull(Release.fromJson("{}"))
    }
}
