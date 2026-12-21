package dev.moneylog

import android.app.Application
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dev.moneylog.core.Calc
import dev.moneylog.core.DueItem
import dev.moneylog.core.Lang
import dev.moneylog.core.Ledger
import dev.moneylog.core.Op
import dev.moneylog.core.Period
import dev.moneylog.core.PeriodKind
import dev.moneylog.core.Transfer
import dev.moneylog.core.Tx
import dev.moneylog.core.TxType
import dev.moneylog.core.opsCount
import dev.moneylog.core.tr
import dev.moneylog.core.Due
import dev.moneylog.core.PlanKind
import dev.moneylog.data.Editor
import dev.moneylog.data.Export
import dev.moneylog.data.HomeMode
import dev.moneylog.data.ImportMode
import dev.moneylog.data.ImportPreview
import dev.moneylog.data.NativeBackup
import dev.moneylog.data.Photos
import dev.moneylog.data.Prefs
import dev.moneylog.data.RepoState
import dev.moneylog.data.Repository
import dev.moneylog.data.Snapshot
import dev.moneylog.data.TransferInput
import dev.moneylog.data.TxInput
import dev.moneylog.net.NetError
import dev.moneylog.net.SyncMode
import dev.moneylog.net.SyncResult
import dev.moneylog.ui.DraftKind
import dev.moneylog.ui.EditorDraft
import dev.moneylog.ui.LogFilter
import dev.moneylog.ui.Screen
import dev.moneylog.ui.Tab
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime

class Toast(val text: String, val error: Boolean = false, val undoLabel: String? = null, val undo: (() -> Unit)? = null) {
    val id = System.nanoTime()
}

enum class ExportKind(val mime: String) {
    NATIVE("application/octet-stream"),
    CSV("text/csv"),
    XLSX("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
}

class MainViewModel(
    application: Application,
    private val saved: SavedStateHandle,
    val repo: Repository,
    val prefs: Prefs,
    private val worker: CoroutineDispatcher,
    val online: Online,
) : AndroidViewModel(application) {
    constructor(application: Application, saved: SavedStateHandle) : this(
        application, saved, (application as MoneyApp).repository, application.prefs, Dispatchers.IO, application.online,
    )

    val state: StateFlow<RepoState> = repo.state
    val today = MutableStateFlow(repo.today())
    val toast = MutableStateFlow<Toast?>(null)
    val busy = MutableStateFlow(false)
    val importPreview = MutableStateFlow<ImportPreview?>(null)
    val locked = MutableStateFlow(prefs.hasPin)
    /** The time of the copy the data was brought back from after damage; shown once. */
    val recovered = MutableStateFlow<LocalDateTime?>(null)

    var tab by mutableStateOf(Tab.HOME)
        private set
    val stack = mutableStateListOf<Screen>()
    var draft by mutableStateOf<EditorDraft?>(null)
        private set

    // What the user is looking at on each tab.
    // Starts where the home screen was left, so that the first frame is already right.
    var homeAccount by mutableStateOf(prefs.settings.value.homeAccount?.ifEmpty { null })
    var homeAccountChosen = false
    var homePeriod by mutableStateOf(Period(PeriodKind.ALL, repo.today()))
    var homeIncome by mutableStateOf(false)
    var plotPeriod by mutableStateOf(Period(PeriodKind.MONTH, repo.today()))
    var plotAccount by mutableStateOf<String?>(null)
    var plotPage by mutableStateOf(0)
    var statPage by mutableStateOf(0)
    var logFilter by mutableStateOf(LogFilter())

    /** The entry being written right now: a second tap must not save it again. */
    private var saving: EditorDraft? = null

    /** Whether the app is on screen: nothing goes over the network otherwise. */
    private var visible = true

    private var leftAt = 0L
    private var outside = false

    /** Call before opening the camera, the gallery or a file picker. */
    fun expectResult() {
        outside = true
    }

    init {
        // The entry being typed comes back if the system closed the app (e.g. for the camera).
        saved.get<Bundle>(DRAFT)?.let { bundle ->
            @Suppress("DEPRECATION", "UNCHECKED_CAST")
            val map = bundle.getSerializable(DRAFT) as? HashMap<String, String>
            map?.let { EditorDraft.load(it) }?.let {
                draft = it
                stack.add(Screen.Editor)
            }
        }
        saved.setSavedStateProvider(DRAFT) {
            Bundle().also { bundle -> draft?.let { bundle.putSerializable(DRAFT, it.save()) } }
        }
        viewModelScope.launch {
            repo.load()
            recovered.value = repo.recoveredFrom
            applyDefaults()
            automaticPayments()
            autoSync()
        }
        checkUpdate(manual = false)
        viewModelScope.launch {
            // Some quiet after the last change, so that a series of edits is sent once.
            repo.edits.drop(1).collectLatest {
                delay(SYNC_AFTER)
                autoSync()
            }
        }
    }

    val ledger: Ledger? get() = (state.value as? RepoState.Ready)?.ledger

    val firstDay: DayOfWeek
        get() = when (ledger?.userSettings?.get("firstWeekday")) {
            "sunday" -> DayOfWeek.SUNDAY
            "saturday" -> DayOfWeek.SATURDAY
            else -> DayOfWeek.MONDAY
        }

    /** Start-up choices kept in the ledger. */
    private fun applyDefaults() {
        val l = ledger ?: return
        if (!homeAccountChosen) {
            // What the user left on this phone wins over what the data file says.
            val wanted = prefs.settings.value.homeAccount ?: l.homeAccountChoice ?: l.userSettings["defaultAccountDisplayUid"]
            homeAccount = wanted?.takeIf { id -> l.activeAccounts.any { it.uid == id } }
        }
        val period = when (l.userSettings["defaultPeriod"]) {
            "day" -> PeriodKind.DAY
            "week" -> PeriodKind.WEEK
            "year" -> PeriodKind.YEAR
            else -> PeriodKind.MONTH
        }
        // The chart opens on the chosen period; the list starts with everything.
        homePeriod = Period(if (prefs.settings.value.homeMode == HomeMode.CHART) period else PeriodKind.ALL, today.value)
    }

    fun defaultPeriodKind(): PeriodKind = when (ledger?.userSettings?.get("defaultPeriod")) {
        "day" -> PeriodKind.DAY
        "week" -> PeriodKind.WEEK
        "year" -> PeriodKind.YEAR
        else -> PeriodKind.MONTH
    }

    private suspend fun automaticPayments() {
        guard {
            val added = repo.applyAutomaticPayments()
            if (added > 0) toast.value = Toast(tr("регулярные платежи: добавлена ", "regular payments: added ") + opsCount(added))
        }
    }

    // ---- lifecycle ---------------------------------------------------------------------

    fun onStart() {
        visible = true
        autoSync()
        checkUpdate(manual = false)
        val now = repo.today()
        if (leftAt != 0L && prefs.hasPin) {
            val away = (SystemClock.elapsedRealtime() - leftAt) / 1000
            val allowed = if (outside) maxOf(prefs.settings.value.lockAfter, PICKER_GRACE) else prefs.settings.value.lockAfter
            if (away >= allowed) locked.value = true
        }
        outside = false
        leftAt = 0
        if (now != today.value) {
            today.value = now
            homePeriod = homePeriod.copy(anchor = now)
            plotPeriod = plotPeriod.copy(anchor = now)
            viewModelScope.launch { automaticPayments() }
        }
    }

    fun onStop() {
        visible = false
        leftAt = SystemClock.elapsedRealtime()
    }

    fun unlock() {
        locked.value = false
    }

    // ---- navigation --------------------------------------------------------------------

    fun select(next: Tab) {
        stack.clear()
        draft = null
        tab = next
    }

    fun open(screen: Screen) {
        if (stack.lastOrNull() != screen) stack.add(screen)
    }

    fun back() {
        val top = stack.removeLastOrNull() ?: return
        if (top == Screen.Editor) discardDraft()
    }

    private fun discardDraft() {
        // Photos taken for an entry that was never saved are not needed.
        val dropped = draft?.takeIf { it !== saving }
        dropped?.newPhotos?.forEach { repo.photoFile(it).delete() }
        draft = null
    }

    fun showLog(filter: LogFilter) {
        logFilter = filter
        select(Tab.LOG)
    }

    // ---- editor ------------------------------------------------------------------------

    /** Shows an account (null = all) on the home screen and remembers it for the next start. */
    fun chooseHomeAccount(uid: String?) {
        homeAccount = uid
        homeAccountChosen = true
        prefs.update { it.copy(homeAccount = uid.orEmpty()) }
    }

    private fun defaultAccount(l: Ledger): String? {
        val wanted = homeAccount ?: l.userSettings["defaultAccountUid"]
        return l.activeAccounts.firstOrNull { it.uid == wanted }?.uid ?: l.activeAccounts.firstOrNull()?.uid
    }

    private fun openDraft(d: EditorDraft) {
        discardDraft()
        stack.remove(Screen.Editor)
        d.original = d.fingerprint()
        draft = d
        stack.add(Screen.Editor)
    }

    fun newOperation(kind: DraftKind = DraftKind.EXPENSE, accountId: String? = null, categoryId: String? = null) {
        val l = ledger ?: return
        val d = EditorDraft(kind, null, today.value)
        d.accountId = accountId ?: defaultAccount(l)
        if (kind == DraftKind.TRANSFER) d.toId = l.activeAccounts.firstOrNull { it.uid != d.accountId }?.uid
        d.categoryId = categoryId
        openDraft(d)
    }

    fun edit(op: Op) {
        val l = ledger ?: return
        openDraft(if (op is Tx) EditorDraft.of(op, l) else EditorDraft.of(op as Transfer))
    }

    /** A new entry prefilled from an existing one, dated today. */
    fun duplicate(op: Op) {
        val l = ledger ?: return
        val source = if (op is Tx) EditorDraft.of(op, l) else EditorDraft.of(op as Transfer)
        val map = source.save()
        map["uid"] = ""
        map["date"] = today.value.toString()
        map["photos"] = ""
        EditorDraft.load(map)?.let {
            it.keypad = false
            openDraft(it)
        }
    }

    fun settle(item: DueItem) = openDraft(EditorDraft.due(item, today.value))

    fun skip(item: DueItem) = change { markPlanHandled(item.plan.uid, item.date) }

    /** What is wrong with the draft, or null when it can be saved. */
    fun problem(d: EditorDraft): String? {
        val l = ledger ?: return tr("данные ещё загружаются", "still loading")
        val amount = Calc.evaluate(d.amount)
        if (amount == null || amount <= 0 && !d.adjustment) return tr("введите сумму", "enter an amount")
        if (d.accountId == null) return tr("выберите счёт", "choose an account")
        if (d.kind == DraftKind.TRANSFER) {
            if (d.toId == null) return tr("выберите счёт получателя", "choose the target account")
            if (d.toId == d.accountId) return tr("счета должны различаться", "choose two different accounts")
            val from = l.accountById[d.accountId]?.currency ?: return null
            val to = l.accountById[d.toId]?.currency ?: return null
            if (from != to && received(d, l) == null) return tr("введите сумму зачисления", "enter the received amount")
        } else {
            if (d.categoryId == null && !d.adjustment) return tr("выберите категорию", "choose a category")
            if (amounts(d, l) == null) return tr("нет курса: введите пересчёт", "no rate: enter the converted amount")
        }
        return null
    }

    class Amounts(val typed: Long, val currency: String, val onAccount: Long, val inMain: Long)

    /** The three amounts of an operation: as typed, on the account and in the main currency. */
    fun amounts(d: EditorDraft, l: Ledger): Amounts? {
        val typed = Calc.evaluate(d.amount) ?: return null
        val account = l.accountById[d.accountId] ?: return null
        val currency = d.currency ?: account.currency
        val onAccount = if (currency == account.currency) {
            typed
        } else {
            Calc.evaluate(d.onAccount) ?: l.convert(typed, currency, account.currency) ?: return null
        }
        val inMain = when (l.mainCurrency) {
            currency -> typed
            account.currency -> onAccount
            else -> Calc.evaluate(d.inMain) ?: l.convert(typed, currency, l.mainCurrency) ?: return null
        }
        return Amounts(typed, currency, onAccount, inMain)
    }

    fun received(d: EditorDraft, l: Ledger): Long? {
        val amount = Calc.evaluate(d.amount) ?: return null
        val from = l.accountById[d.accountId]?.currency ?: return null
        val to = l.accountById[d.toId]?.currency ?: return null
        if (from == to) return amount
        return Calc.evaluate(d.received) ?: l.convert(amount, from, to)
    }

    /** A settled regular payment gets the id every device would give it. */
    private fun paymentId(d: EditorDraft, l: Ledger): String? {
        val plan = l.plans.firstOrNull { it.uid == d.planUid && it.kind == PlanKind.PAYMENT } ?: return null
        return d.planDate?.let { Due.entryId(plan.uid, it) }
    }

    fun saveDraft(another: Boolean = false) {
        val d = draft ?: return
        val l = ledger ?: return
        problem(d)?.let {
            toast.value = Toast(it, error = true)
            return
        }
        if (busy.value || saving != null) return
        saving = d
        run {
            val isNew = d.isNew
            val uid = try {
                repo.edit {
                    val saved = if (d.kind == DraftKind.TRANSFER) {
                        val from = l.accountById.getValue(d.accountId!!).currency
                        val to = l.accountById.getValue(d.toId!!).currency
                        saveTransfer(
                            TransferInput(
                                uid = d.uid, fromId = d.accountId!!, toId = d.toId!!,
                                fromAmount = Calc.evaluate(d.amount)!!,
                                toAmount = if (from != to) received(d, l) else null,
                                date = d.date, comment = d.comment.trim(),
                            ),
                        )
                    } else {
                        val a = amounts(d, l)!!
                        saveTx(
                            TxInput(
                                uid = d.uid ?: paymentId(d, l),
                                type = if (d.kind == DraftKind.INCOME) TxType.INCOME else TxType.EXPENSE,
                                accountId = d.accountId!!, categoryId = d.categoryId, amount = a.typed,
                                currency = a.currency, amountOnAccount = a.onAccount, amountMain = a.inMain,
                                date = d.date, comment = d.comment.trim(), tagIds = d.tagIds, photoIds = d.photoIds,
                                newPhotos = d.newPhotos, necessity = d.necessity,
                            ),
                        )
                    }
                    val plan = d.planUid
                    val date = d.planDate
                    if (plan != null && date != null) markPlanHandled(plan, date)
                    saved
                }
            } finally {
                saving = null
            }
            val kind = d.kind
            // The photos now belong to the saved operation.
            d.newPhotos = emptyList()
            if (draft === d) {
                if (another) {
                    val next = EditorDraft(kind, null, d.date)
                    next.accountId = d.accountId
                    next.toId = d.toId
                    next.original = next.fingerprint()
                    draft = next
                } else {
                    draft = null
                    stack.remove(Screen.Editor)
                }
            }
            toast.value = Toast(
                tr("[ok] сохранено", "[ok] saved"),
                undoLabel = if (isNew) tr("отменить", "undo") else null,
                undo = if (isNew) {
                    {
                        change {
                            if (kind == DraftKind.TRANSFER) setTransferRemoved(uid, true) else setTxRemoved(uid, true)
                        }
                    }
                } else {
                    null
                },
            )
        }
    }

    fun delete(op: Op) {
        if (draft?.uid == op.uid) {
            draft = null
            stack.remove(Screen.Editor)
        }
        run {
            val transfer = op is Transfer
            repo.edit { if (transfer) setTransferRemoved(op.uid, true) else setTxRemoved(op.uid, true) }
            toast.value = Toast(
                tr("[ok] удалено", "[ok] deleted"),
                undoLabel = tr("вернуть", "undo"),
                undo = { change { if (transfer) setTransferRemoved(op.uid, false) else setTxRemoved(op.uid, false) } },
            )
        }
    }

    fun addPhoto(source: Uri, temporary: File? = null) {
        val d = draft ?: return
        run {
            val name = withContext(worker) {
                try {
                    Photos.save(getApplication(), source, repo.photoDir)
                } finally {
                    temporary?.delete()
                }
            }
            val current = draft
            if (current != null && (current === d || current.uid == d.uid)) {
                current.newPhotos = current.newPhotos + name
            } else {
                repo.photoFile(name).delete()
            }
        }
    }

    fun removeNewPhoto(name: String) {
        val d = draft ?: return
        d.newPhotos = d.newPhotos - name
        repo.photoFile(name).delete()
    }

    // ---- general changes ---------------------------------------------------------------

    private suspend fun guard(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            toast.value = Toast(tr("[err] не получилось: ", "[err] failed: ") + (e.message ?: e.javaClass.simpleName), error = true)
        }
    }

    private fun run(block: suspend () -> Unit) {
        viewModelScope.launch { guard(block) }
    }

    /** Applies a change to the ledger, then optionally runs [after] with its result. */
    fun <T> change(after: (T) -> Unit = {}, block: Editor.() -> T) {
        run { after(repo.edit(block)) }
    }

    // ---- data in and out ---------------------------------------------------------------

    private fun busyRun(block: suspend () -> Unit) {
        if (busy.value) return
        busy.value = true
        viewModelScope.launch {
            try {
                guard(block)
            } finally {
                busy.value = false
            }
        }
    }

    fun suggestedName(kind: ExportKind): String {
        val now = LocalDateTime.now()
        return when (kind) {
            ExportKind.NATIVE -> NativeBackup.suggestedName(now)
            ExportKind.CSV -> "moneylog_${today.value}.csv"
            ExportKind.XLSX -> "moneylog_${today.value}.xlsx"
        }
    }

    /** Returns how many photos could not be included. */
    private suspend fun write(kind: ExportKind, readBack: (() -> InputStream)?, output: () -> OutputStream): Int {
        when (kind) {
            ExportKind.NATIVE -> return repo.exportNative(prefs.export(), readBack, output)
            ExportKind.CSV, ExportKind.XLSX -> withContext(worker) {
                val l = ledger ?: return@withContext
                output().use {
                    if (kind == ExportKind.CSV) Export.csv(l, it) else Export.xlsx(l, it, LocalDateTime.now())
                }
            }
        }
        return 0
    }

    private fun savedText(missing: Int): Toast =
        if (missing == 0) {
            Toast(tr("[ok] файл сохранён", "[ok] file saved"))
        } else {
            Toast(tr("[warn] сохранено, но не найдено фото: $missing", "[warn] saved, but photos are missing: $missing"), error = true)
        }

    fun export(kind: ExportKind, target: Uri) = busyRun {
        val resolver = getApplication<Application>().contentResolver
        fun unavailable(): Nothing = error(tr("файл недоступен", "file not available"))
        val missing = write(kind, { resolver.openInputStream(target) ?: unavailable() }) {
            resolver.openOutputStream(target, "wt") ?: unavailable()
        }
        // Only a backup that was read back from where it was put counts.
        if (kind == ExportKind.NATIVE) prefs.update { it.copy(lastBackup = today.value.toEpochDay()) }
        toast.value = savedText(missing)
    }

    /** Writes the file into the cache and hands it to [send] (the system share sheet). */
    fun share(kind: ExportKind, send: (File) -> Unit) = busyRun {
        val dir = File(getApplication<Application>().cacheDir, "share").apply {
            deleteRecursively()
            mkdirs()
        }
        val file = File(dir, suggestedName(kind))
        val missing = write(kind, null) { file.outputStream() }
        if (missing != 0) toast.value = savedText(missing)
        send(file)
    }

    fun openImport(source: Uri) = busyRun {
        val resolver = getApplication<Application>().contentResolver
        val preview = withContext(worker) {
            val stream = resolver.openInputStream(source) ?: error(tr("файл недоступен", "file not available"))
            stream.use { repo.prepareImport(it) }
        }
        importPreview.value?.let { repo.discard(it) }
        importPreview.value = preview
    }

    fun cancelImport() {
        importPreview.value?.let { repo.discard(it) }
        importPreview.value = null
    }

    fun applyImport(mode: ImportMode) {
        val preview = importPreview.value ?: return
        importPreview.value = null
        busyRun {
            val count = repo.applyImport(preview, mode)
            if (mode == ImportMode.REPLACE && preview.settings.isNotEmpty()) {
                prefs.import(preview.settings)
                Lang.current = prefs.settings.value.language
            }
            homeAccountChosen = false
            applyDefaults()
            toast.value = Toast(tr("[ok] загружено: ", "[ok] imported: ") + opsCount(count))
            automaticPayments()
        }
    }

    fun restore(snapshot: Snapshot) = busyRun {
        repo.restore(snapshot)
        toast.value = Toast(tr("[ok] копия восстановлена", "[ok] copy restored"))
    }

    /** The way out when the data cannot be opened at all. */
    fun startOver() = busyRun {
        repo.startOver()
        applyDefaults()
    }

    fun wipe() = busyRun {
        repo.wipe()
        homeAccountChosen = false
        homeAccount = null
        applyDefaults()
        toast.value = Toast(tr("[ok] все данные удалены; копия сохранена", "[ok] all data deleted; a copy was kept"))
    }

    fun recalculate() = busyRun {
        val fixed = repo.edit { recalculateBalances() }
        toast.value = Toast(
            if (fixed == 0) tr("[ok] балансы сходятся", "[ok] balances are correct")
            else tr("[ok] исправлено счетов: $fixed", "[ok] accounts fixed: $fixed"),
        )
    }

    // ---- online --------------------------------------------------------------------------

    /** Quiet: the outcome is shown on the sync page and, when a choice is needed, at home. */
    private fun autoSync() {
        if (!visible || ledger == null || !online.autoSyncAllowed) return
        viewModelScope.launch {
            try {
                if (online.synchronise() is SyncResult.Done) refreshDefaults()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Recorded in the sync status; being offline is nothing to interrupt anyone for.
            }
        }
    }

    private fun refreshDefaults() {
        val l = ledger ?: return
        if (l.activeAccounts.none { it.uid == homeAccount }) homeAccount = null
    }

    fun syncNow(mode: SyncMode? = null) {
        run {
            when (val result = online.synchronise(mode)) {
                SyncResult.NeedsChoice -> toast.value = Toast(tr("[warn] выберите, как объединить данные", "[warn] choose how to join the data"))
                SyncResult.NeedsPassword -> toast.value = Toast(tr("[warn] введите пароль шифрования", "[warn] enter the encryption password"))
                is SyncResult.Done -> {
                    if (mode == SyncMode.TAKE_CLOUD) {
                        homeAccountChosen = false
                        applyDefaults()
                    } else {
                        refreshDefaults()
                    }
                    toast.value = if (result.photosMissing > 0) {
                        Toast(tr("[warn] синхронизировано, но не найдено фото: ${result.photosMissing}", "[warn] synced, but photos are missing: ${result.photosMissing}"), error = true)
                    } else {
                        Toast(tr("[ok] синхронизировано", "[ok] synced") + if (result.received > 0) tr(", получено записей: ${result.received}", ", records received: ${result.received}") else "")
                    }
                }
            }
        }
    }

    /** Remembers the key and returns the address of the page that gives the code. */
    fun dropboxSignIn(appKey: String): String? = try {
        online.signInUrl(appKey)
    } catch (e: NetError) {
        toast.value = Toast("[err] " + e.message, error = true)
        null
    }

    fun dropboxConnect(code: String) = busyRun {
        online.finishSignIn(code)
        toast.value = Toast(tr("[ok] Dropbox подключён", "[ok] Dropbox connected"))
        // A key kept from an earlier connection lets it start at once; else the password comes first.
        if (!online.sync.status.value.passwordNeeded) syncNow()
    }

    fun setSyncPassword(password: String) = busyRun {
        online.setPassword(password)
        syncNow()
    }

    fun dropboxDisconnect() = busyRun { online.disconnect() }

    fun checkUpdate(manual: Boolean) = run { online.checkForUpdate(manual) }

    fun downloadUpdate() = run { online.downloadUpdate() }

    private companion object {
        const val DRAFT = "draft"
        const val SYNC_AFTER = 15_000L
        /** Seconds a picker may take before the app asks for the PIN again. */
        const val PICKER_GRACE = 180
    }
}
