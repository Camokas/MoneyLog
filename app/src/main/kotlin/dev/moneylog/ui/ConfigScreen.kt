package dev.moneylog.ui

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.moneylog.BuildConfig
import dev.moneylog.ExportKind
import dev.moneylog.MainViewModel
import dev.moneylog.Toast
import dev.moneylog.core.Dates
import dev.moneylog.core.Language
import dev.moneylog.core.Ledger
import dev.moneylog.core.Money
import dev.moneylog.core.PlanKind
import dev.moneylog.core.name
import dev.moneylog.core.opsCount
import dev.moneylog.core.tr
import dev.moneylog.data.Accent
import dev.moneylog.data.BackupFormat
import dev.moneylog.data.CategoryOrder
import dev.moneylog.data.HomeMode
import dev.moneylog.data.ImportMode
import dev.moneylog.data.ImportPreview
import dev.moneylog.data.Photos
import dev.moneylog.data.Snapshot
import dev.moneylog.data.TextScale
import dev.moneylog.data.ThemeMode
import dev.moneylog.ui.kit.ButtonKind
import dev.moneylog.ui.kit.CheckLine
import dev.moneylog.ui.kit.ChipRow
import dev.moneylog.ui.kit.ChoiceDialog
import dev.moneylog.ui.kit.ConfirmDialog
import dev.moneylog.ui.kit.MenuLine
import dev.moneylog.ui.kit.Panel
import dev.moneylog.ui.kit.StatLine
import dev.moneylog.ui.kit.TText
import dev.moneylog.ui.kit.Term
import dev.moneylog.ui.kit.TermButton
import dev.moneylog.ui.kit.TermDialog
import dev.moneylog.ui.kit.TextDialog
import java.io.File
import java.time.LocalDate

@Composable
fun ConfigScreen(vm: MainViewModel, ledger: Ledger) {
    fun settings(page: SettingsPage) = vm.open(Screen.Settings(page))
    ScreenList("moneylog cfg") {
        item {
            Panel(tr("справочники", "manage")) {
                MenuLine(tr("счета", "accounts"), { vm.open(Screen.Accounts) }, value = "${ledger.activeAccounts.size}")
                MenuLine(tr("категории и лимиты", "categories and limits"), { vm.open(Screen.Categories) }, value = "${ledger.categories.count { !it.removed }}")
                MenuLine(tr("теги", "tags"), { vm.open(Screen.Tags) }, value = "${ledger.tags.count { !it.removed }}")
                MenuLine(tr("регулярные платежи", "regular payments"), { vm.open(Screen.Plans(PlanKind.PAYMENT)) }, value = "${ledger.plans.count { it.kind == PlanKind.PAYMENT }}")
                MenuLine(tr("напоминания", "reminders"), { vm.open(Screen.Plans(PlanKind.REMINDER)) }, value = "${ledger.plans.count { it.kind == PlanKind.REMINDER }}")
                MenuLine(tr("разметка необходимости", "rate necessity"), { vm.open(Screen.Rate) })
            }
        }
        item {
            Panel(tr("настройки", "settings")) {
                MenuLine(tr("защита: PIN и отпечаток", "security: PIN and fingerprint"), { settings(SettingsPage.SECURITY) }, value = if (vm.prefs.hasPin) tr("вкл", "on") else tr("выкл", "off"))
                MenuLine(tr("внешний вид", "appearance"), { settings(SettingsPage.APPEARANCE) })
                MenuLine(tr("персонализация", "personalisation"), { settings(SettingsPage.PERSONAL) })
                MenuLine(tr("дополнительно", "advanced"), { settings(SettingsPage.ADVANCED) })
                MenuLine(tr("курсы валют", "exchange rates"), { settings(SettingsPage.RATES) })
                MenuLine(tr("данные: бэкап, импорт, экспорт", "data: backup, import, export"), { settings(SettingsPage.DATA) })
                val sync by vm.online.sync.status.collectAsStateWithLifecycle()
                MenuLine(
                    tr("синхронизация: Dropbox", "sync: Dropbox"), { settings(SettingsPage.SYNC) },
                    value = if (sync.connected) tr("вкл", "on") else tr("выкл", "off"),
                )
                val update by vm.online.update.collectAsStateWithLifecycle()
                MenuLine(
                    tr("обновления", "updates"), { settings(SettingsPage.UPDATES) },
                    value = releaseOf(update)?.version ?: BuildConfig.VERSION_NAME,
                )
                MenuLine(tr("о приложении", "about"), { settings(SettingsPage.ABOUT) })
            }
        }
    }
}

@Composable
fun SettingsScreen(vm: MainViewModel, ledger: Ledger, page: SettingsPage) {
    when (page) {
        SettingsPage.APPEARANCE -> AppearancePage(vm)
        SettingsPage.PERSONAL -> PersonalPage(vm, ledger)
        SettingsPage.ADVANCED -> AdvancedPage(vm, ledger)
        SettingsPage.SECURITY -> SecurityPage(vm)
        SettingsPage.DATA -> DataPage(vm, ledger)
        SettingsPage.RATES -> RatesPage(vm, ledger)
        SettingsPage.SYNC -> SyncPage(vm)
        SettingsPage.UPDATES -> UpdatePage(vm)
        SettingsPage.ABOUT -> AboutPage(vm, ledger)
    }
}

private fun iconAlias(context: Context, accent: Accent) =
    ComponentName(context.packageName, "dev.moneylog.Launcher" + accent.name.lowercase().replaceFirstChar { it.uppercase() })

private fun currentIcon(context: Context): Accent = Accent.entries.firstOrNull {
    val state = context.packageManager.getComponentEnabledSetting(iconAlias(context, it))
    state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
} ?: Accent.GREEN

/** Switches which launcher entry is active; exactly one stays enabled. */
private fun setIcon(context: Context, accent: Accent) {
    val manager = context.packageManager
    manager.setComponentEnabledSetting(
        iconAlias(context, accent), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP,
    )
    Accent.entries.filter { it != accent }.forEach {
        manager.setComponentEnabledSetting(
            iconAlias(context, it), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP,
        )
    }
}

private fun accentName(accent: Accent) = when (accent) {
    Accent.GREEN -> tr("зелёный", "green")
    Accent.AMBER -> tr("янтарь", "amber")
    Accent.CYAN -> tr("голубой", "cyan")
    Accent.VIOLET -> tr("сирень", "violet")
}

@Composable
private fun AppearancePage(vm: MainViewModel) {
    val s by vm.prefs.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var icon by remember { mutableStateOf(currentIcon(context)) }
    ScreenList("moneylog cfg ui", onBack = vm::back) {
        item {
            Panel(tr("язык", "language")) {
                ChipRow(Language.entries, s.language, { if (it == Language.RU) "Русский" else "English" }, { v -> vm.prefs.update { it.copy(language = v) } })
            }
        }
        item {
            Panel(tr("тема", "theme")) {
                ChipRow(ThemeMode.entries, s.theme, { if (it == ThemeMode.DARK) tr("тёмная", "dark") else tr("светлая", "light") }, { v ->
                    vm.prefs.update { it.copy(theme = v) }
                    vm.change { userSetting("selectedThemeMode", v.name.lowercase(), "string") }
                })
                Spacer(Modifier.height(10.dp))
                TText(tr("акцент", "accent"), color = Term.colors.dim, size = 12.sp)
                ChipRow(Accent.entries, s.accent, ::accentName, { v -> vm.prefs.update { it.copy(accent = v) } }, fill = false)
            }
        }
        item {
            Panel(tr("размер шрифта", "text size")) {
                ChipRow(TextScale.entries, s.textScale, {
                    when (it) {
                        TextScale.SMALL -> tr("мелкий", "small")
                        TextScale.NORMAL -> tr("обычный", "normal")
                        TextScale.LARGE -> tr("крупный", "large")
                    }
                }, { v -> vm.prefs.update { it.copy(textScale = v) } })
            }
        }
        item {
            Panel(tr("значок приложения", "app icon")) {
                ChipRow(Accent.entries, icon, ::accentName, { v ->
                    runCatching { setIcon(context, v) }.onSuccess { icon = v }
                        .onFailure { vm.toast.value = Toast(tr("[err] не удалось сменить значок", "[err] cannot change the icon"), error = true) }
                }, fill = false)
                TText(tr("лаунчер может обновить значок не сразу", "the launcher may take a moment"), color = Term.colors.faint, size = 11.sp)
            }
        }
        item {
            Panel(tr("ощущения", "feel")) {
                CheckLine(tr("анимации", "animations"), s.animations, { v -> vm.prefs.update { it.copy(animations = v) } })
                CheckLine(tr("виброотклик", "haptics"), s.haptics, { v -> vm.prefs.update { it.copy(haptics = v) } })
            }
        }
    }
}

@Composable
private fun PersonalPage(vm: MainViewModel, ledger: Ledger) {
    val s by vm.prefs.settings.collectAsStateWithLifecycle()
    var pick by rememberSaveable { mutableStateOf(0) }
    val home = (ledger.homeAccountChoice ?: ledger.userSettings["defaultAccountDisplayUid"])?.takeIf { id -> ledger.activeAccounts.any { it.uid == id } }
    val entry = ledger.userSettings["defaultAccountUid"]
    val period = ledger.userSettings["defaultPeriod"] ?: "month"
    fun periodName(key: String) = when (key) {
        "day" -> tr("день", "day")
        "week" -> tr("неделя", "week")
        "year" -> tr("год", "year")
        else -> tr("месяц", "month")
    }
    ScreenList("moneylog cfg me", onBack = vm::back) {
        item {
            Panel(tr("главный экран", "home screen")) {
                MenuLine(tr("показывать счёт", "show account"), { pick = 1 }, value = home?.let { ledger.accountById[it]?.name } ?: tr("все счета", "all"))
                MenuLine(tr("период круговой диаграммы", "chart period"), { pick = 2 }, value = periodName(period))
                TText(tr("вид по умолчанию", "default view"), color = Term.colors.dim, size = 12.sp)
                ChipRow(HomeMode.entries, s.homeMode, { if (it == HomeMode.LIST) tr("список", "list") else tr("круг", "chart") }, { v -> vm.prefs.update { it.copy(homeMode = v) } })
                CheckLine(tr("сводка и советы за месяц", "month summary and tips"), s.homeTips, { v -> vm.prefs.update { it.copy(homeTips = v) } })
            }
        }
        item {
            Panel(tr("новая операция", "new entry")) {
                MenuLine(
                    tr("счёт по умолчанию", "default account"), { pick = 3 },
                    value = ledger.accountById[entry]?.name ?: "—",
                    hint = tr("если на главном выбраны все счета", "when home shows all accounts"),
                )
                CheckLine(tr("спрашивать необходимость", "ask for necessity"), s.askNecessity, { v -> vm.prefs.update { it.copy(askNecessity = v) } })
                TText(tr("порядок категорий", "category order"), color = Term.colors.dim, size = 12.sp)
                ChipRow(CategoryOrder.entries, s.categoryOrder, { if (it == CategoryOrder.MANUAL) tr("как в списке", "as listed") else tr("по частоте", "by use") }, { v -> vm.prefs.update { it.copy(categoryOrder = v) } })
            }
        }
    }
    val ids = ledger.activeAccounts.map { it.uid }
    when (pick) {
        1 -> ChoiceDialog(tr("счёт на главном", "home account"), listOf("") + ids, home ?: "", { if (it.isEmpty()) tr("все счета", "all accounts") else ledger.accountById[it]?.name.orEmpty() }, { v ->
            vm.homeAccount = v.ifEmpty { null }
            vm.homeAccountChosen = true
            vm.change { setHomeAccount(v) }
        }, { pick = 0 })
        2 -> ChoiceDialog(tr("период", "period"), listOf("day", "week", "month", "year"), period, ::periodName, { v -> vm.change { userSetting("defaultPeriod", v, "string") } }, { pick = 0 })
        3 -> ChoiceDialog(tr("счёт по умолчанию", "default account"), ids, entry, { ledger.accountById[it]?.name.orEmpty() }, { v -> vm.change { userSetting("defaultAccountUid", v, "string") } }, { pick = 0 })
    }
}

@Composable
private fun AdvancedPage(vm: MainViewModel, ledger: Ledger) {
    val s by vm.prefs.settings.collectAsStateWithLifecycle()
    val first = ledger.userSettings["firstWeekday"] ?: "monday"
    ScreenList("moneylog cfg more", onBack = vm::back) {
        item {
            Panel(tr("список операций", "operation list")) {
                CheckLine(tr("показывать корректировки баланса", "show balance adjustments"), s.showAdjustments, { v -> vm.prefs.update { it.copy(showAdjustments = v) } }, hint = tr("на главном экране", "on the home screen"))
                CheckLine(tr("компактный вид", "compact view"), s.compactList, { v -> vm.prefs.update { it.copy(compactList = v) } })
            }
        }
        item {
            Panel(tr("первый день недели", "first day of week")) {
                ChipRow(listOf("monday", "saturday", "sunday"), first, {
                    when (it) {
                        "monday" -> tr("понедельник", "Monday")
                        "saturday" -> tr("суббота", "Saturday")
                        else -> tr("воскресенье", "Sunday")
                    }
                }, { v -> vm.change { userSetting("firstWeekday", v, "string") } }, fill = false)
            }
        }
    }
}

@Composable
private fun SecurityPage(vm: MainViewModel) {
    val s by vm.prefs.settings.collectAsStateWithLifecycle()
    var step by rememberSaveable { mutableStateOf(0) }
    var firstEntry by rememberSaveable { mutableStateOf("") }
    var enabled by remember { mutableStateOf(vm.prefs.hasPin) }
    val context = LocalContext.current
    val fingerprint = remember { biometricAvailable(context) }
    ScreenList("moneylog cfg lock", onBack = vm::back) {
        item {
            Panel("PIN", trailing = if (enabled) tr("вкл", "on") else tr("выкл", "off")) {
                TermButton(
                    if (enabled) tr("сменить PIN", "change PIN") else tr("задать PIN", "set a PIN"),
                    { step = 1 }, Modifier.fillMaxWidth().testTag("set-pin"), kind = ButtonKind.PRIMARY,
                )
                if (enabled) {
                    TermButton(tr("отключить PIN", "turn PIN off"), { step = 3 }, Modifier.fillMaxWidth().padding(top = 8.dp), kind = ButtonKind.DANGER)
                }
                TText(
                    tr("Забытый PIN восстановить нельзя: поможет только переустановка и ваш бэкап.", "A forgotten PIN cannot be recovered: only reinstalling and your backup help."),
                    color = Term.colors.faint, size = 11.sp, modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
        if (enabled) {
            item {
                Panel(tr("блокировка", "locking")) {
                    if (fingerprint) CheckLine(tr("разблокировка отпечатком / лицом", "unlock with biometrics"), s.biometric, { v -> vm.prefs.update { it.copy(biometric = v) } })
                    TText(tr("запирать после отсутствия", "lock after being away"), color = Term.colors.dim, size = 12.sp)
                    ChipRow(listOf(0, 30, 60, 300), s.lockAfter, {
                        when (it) {
                            0 -> tr("сразу", "at once")
                            30 -> tr("30 с", "30 s")
                            60 -> tr("1 мин", "1 min")
                            else -> tr("5 мин", "5 min")
                        }
                    }, { v -> vm.prefs.update { it.copy(lockAfter = v) } })
                }
            }
        }
        item {
            CheckLine(
                tr("прятать содержимое в списке приложений", "hide content in recent apps"),
                s.hideInRecents, { v -> vm.prefs.update { it.copy(hideInRecents = v) } },
                hint = tr("также запрещает снимки экрана", "also blocks screenshots"),
            )
        }
    }
    if (step == 1 || step == 2) {
        PinDialog(
            title = if (step == 1) tr("новый PIN (4–8 цифр)", "new PIN (4–8 digits)") else tr("повторите PIN", "repeat the PIN"),
            onDismiss = { step = 0; firstEntry = "" },
        ) { pin ->
            if (step == 1) {
                firstEntry = pin
                step = 2
            } else {
                if (pin == firstEntry) {
                    vm.prefs.setPin(pin)
                    enabled = true
                    vm.toast.value = Toast(tr("[ok] PIN задан", "[ok] PIN set"))
                } else {
                    vm.toast.value = Toast(tr("[err] не совпадает", "[err] does not match"), error = true)
                }
                step = 0
                firstEntry = ""
            }
        }
    }
    if (step == 3) {
        ConfirmDialog(
            "PIN", tr("Отключить защиту PIN-кодом?", "Turn the PIN off?"), tr("отключить", "turn off"),
            {
                vm.prefs.clearPin()
                enabled = false
                step = 0
            },
            { step = 0 }, danger = true,
        )
    }
}

private fun shareFile(context: Context, file: File, mime: String) {
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val intent = Intent(Intent.ACTION_SEND)
        .setType(mime)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val chooser = Intent.createChooser(intent, file.name)
    if (context !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(chooser)
}

@Composable
private fun DataPage(vm: MainViewModel, ledger: Ledger) {
    val c = Term.colors
    val context = LocalContext.current
    var pendingKind by rememberSaveable { mutableStateOf(ExportKind.NATIVE) }
    var ask by rememberSaveable { mutableStateOf<ExportKind?>(null) }
    var wipe by rememberSaveable { mutableStateOf(0) }
    var restoreName by rememberSaveable { mutableStateOf<String?>(null) }
    val busy by vm.busy.collectAsStateWithLifecycle()
    val snapshots by computed(ledger, busy) { vm.repo.snapshots() }

    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
        if (uri != null) vm.export(pendingKind, uri)
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) vm.openImport(uri)
    }
    fun save(kind: ExportKind) {
        pendingKind = kind
        vm.expectResult()
        runCatching { create.launch(vm.suggestedName(kind)) }
            .onFailure { vm.toast.value = Toast(tr("[err] нет приложения для выбора файла", "[err] no file picker"), error = true) }
    }
    fun send(kind: ExportKind) = vm.share(kind) { file ->
        runCatching { shareFile(context, file, kind.mime) }
            .onFailure { vm.toast.value = Toast(tr("[err] не получилось отправить", "[err] cannot share"), error = true) }
    }

    ScreenList("moneylog cfg data", onBack = vm::back) {
        item {
            Panel(tr("загрузить", "import")) {
                TText(
                    tr("Бэкапы MoneyLog (.mlog) и приложения «Budget: expense tracker» (.mybkp). Сначала вы увидите, что внутри.", "Backups of MoneyLog (.mlog) and of “Budget: expense tracker” (.mybkp). You see what is inside first."),
                    color = c.dim, size = 12.sp,
                )
                TermButton(
                    tr("выбрать файл", "choose a file"),
                    {
                        vm.expectResult()
                        runCatching { open.launch(arrayOf("*/*")) }
                            .onFailure { vm.toast.value = Toast(tr("[err] нет приложения для выбора файла", "[err] no file picker"), error = true) }
                    },
                    Modifier.fillMaxWidth().padding(top = 8.dp).testTag("import"), kind = ButtonKind.PRIMARY,
                )
            }
        }
        item {
            Panel(tr("бэкап MoneyLog (.mlog)", "MoneyLog backup (.mlog)")) {
                TText(tr("Всё: операции, фото, оценки необходимости, лимиты и настройки. Сжато, с контрольными суммами.", "Everything: entries, photos, ratings, limits and settings. Compressed, with checksums."), color = c.dim, size = 12.sp)
                val saved = vm.prefs.settings.collectAsStateWithLifecycle().value.lastBackup
                StatLine(
                    tr("сохранён в файл", "saved to a file"),
                    if (saved == 0L) tr("ещё ни разу", "never") else Dates.full(LocalDate.ofEpochDay(saved)),
                    valueColor = if (saved == 0L) c.warn else c.dim,
                )
                TText(tr("«сохранить» проверяет записанный файл. Храните копию вне телефона.", "“save” verifies the written file. Keep a copy off the phone."), color = c.faint, size = 11.sp)
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TermButton(tr("сохранить", "save"), { save(ExportKind.NATIVE) }, Modifier.weight(1f).testTag("export-native"), kind = ButtonKind.PRIMARY)
                    TermButton(tr("отправить", "share"), { send(ExportKind.NATIVE) }, Modifier.weight(1f))
                }
            }
        }
        item {
            Panel(tr("таблицы", "spreadsheets")) {
                MenuLine("Excel (.xlsx)", { ask = ExportKind.XLSX }, hint = tr("все операции", "all operations"))
                MenuLine("CSV (.csv)", { ask = ExportKind.CSV }, hint = tr("все операции", "all operations"))
            }
        }
        item {
            Panel(tr("копии на телефоне", "copies on the phone"), trailing = "${snapshots?.size ?: 0}") {
                TText(
                    tr("Копия базы перед первым изменением дня и перед импортом. Удаляются вместе с приложением.", "A copy before the first change of a day and before imports. Removed with the app."),
                    color = c.dim, size = 12.sp,
                )
                snapshots.orEmpty().take(8).forEach { snapshot ->
                    val time = snapshot.time
                    MenuLine(
                        Dates.full(time.toLocalDate()) + " %02d:%02d".format(time.hour, time.minute),
                        { restoreName = snapshot.file.name },
                        value = if (snapshot.automatic) tr("за день", "daily") else tr("страховка", "safety"),
                    )
                }
            }
        }
        item {
            Panel(tr("обслуживание", "maintenance")) {
                MenuLine(tr("пересчитать балансы", "recalculate balances"), { vm.recalculate() }, hint = tr("по всем операциям", "from all operations"))
                MenuLine(tr("удалить все данные", "delete all data"), { wipe = 1 }, color = c.err)
            }
        }
    }

    ask?.let { kind ->
        ChoiceDialog(
            if (kind == ExportKind.CSV) "CSV" else "Excel", listOf(0, 1), null,
            { if (it == 0) tr("сохранить в файл", "save to a file") else tr("отправить", "share") },
            { if (it == 0) save(kind) else send(kind) }, { ask = null },
        )
    }
    val restoring = snapshots?.firstOrNull { it.file.name == restoreName }
    if (restoring != null) {
        ConfirmDialog(
            tr("восстановить", "restore"),
            tr("Вернуть данные к этой копии? Текущее состояние сохранится как страховочная копия.", "Go back to this copy? The current state is kept as a safety copy."),
            tr("восстановить", "restore"),
            {
                restoreName = null
                vm.restore(restoring)
            },
            { restoreName = null },
        )
    }
    if (wipe == 1) {
        ConfirmDialog(
            "rm -rf",
            tr("Удалить все операции, счета и категории? Перед этим сделайте бэкап.", "Delete all entries, accounts and categories? Make a backup first."),
            tr("дальше", "next"), { wipe = 2 }, { wipe = 0 }, danger = true,
        )
    }
    if (wipe == 2) {
        val word = tr("УДАЛИТЬ", "DELETE")
        TextDialog(
            "rm -rf", "",
            {
                if (it.trim().equals(word, ignoreCase = true)) vm.wipe() else vm.toast.value = Toast(tr("не удалено", "nothing deleted"))
                wipe = 0
            },
            { wipe = 0 },
            message = tr("Для подтверждения введите $word", "Type $word to confirm"),
        )
    }
}

/** Shows what a chosen file holds before anything changes. */
@Composable
fun ImportDialog(vm: MainViewModel, current: Ledger, preview: ImportPreview, today: LocalDate) {
    val c = Term.colors
    val l = preview.ledger
    var confirm by rememberSaveable { mutableStateOf(false) }
    TermDialog(tr("импорт", "import"), vm::cancelImport) {
        TText(
            "[ok] " + when (preview.format) {
                BackupFormat.LEGACY -> tr("бэкап Budget: expense tracker", "Budget: expense tracker backup")
                BackupFormat.NATIVE -> tr("бэкап MoneyLog", "MoneyLog backup")
                BackupFormat.DATABASE -> tr("база данных", "database")
            },
            color = c.ok,
        )
        Spacer(Modifier.height(8.dp))
        StatLine(tr("операций", "operations"), "${l.txs.size}")
        StatLine(tr("переводов", "transfers"), "${l.transfers.size}")
        StatLine(tr("счетов", "accounts"), "${l.activeAccounts.size}")
        StatLine(tr("категорий", "categories"), "${l.categories.count { !it.removed }}")
        StatLine(tr("фото", "photos"), "${preview.photoCount}")
        preview.span?.let { StatLine(tr("даты", "dates"), "${Dates.full(it.from)} – ${Dates.full(it.to)}") }
        StatLine(tr("общий баланс", "total balance"), Money.format(l.totalBalance(), l.mainCurrency))
        l.activeAccounts.forEach { StatLine("  ${it.name}", Money.format(it.balance, it.currency), valueColor = c.dim) }
        if (!current.isEmpty) {
            Spacer(Modifier.height(6.dp))
            StatLine(tr("новых для вас", "new to you"), "${preview.onlyInFile}", valueColor = c.accent)
            StatLine(tr("есть только у вас", "only here"), "${preview.onlyHere}", valueColor = if (preview.onlyHere > 0) c.warn else c.dim)
        }
        if (preview.missingPhotos > 0) {
            TText(
                tr("[warn] в файле не хватает фото: ${preview.missingPhotos}", "[warn] photos missing from the file: ${preview.missingPhotos}"),
                color = c.warn, size = 12.sp, modifier = Modifier.padding(top = 6.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
        if (current.isEmpty) {
            TermButton(tr("загрузить", "import"), { vm.applyImport(ImportMode.REPLACE) }, Modifier.fillMaxWidth().testTag("apply-replace"), kind = ButtonKind.PRIMARY)
        } else {
            TermButton(tr("объединить с моими", "merge with mine"), { vm.applyImport(ImportMode.MERGE) }, Modifier.fillMaxWidth().testTag("apply-merge"), kind = ButtonKind.PRIMARY)
            TText(tr("добавит новое; из двух версий записи берётся более поздняя", "adds new records; the later edit wins"), color = c.faint, size = 11.sp, modifier = Modifier.padding(vertical = 4.dp))
            TermButton(tr("заменить всё", "replace everything"), { confirm = true }, Modifier.fillMaxWidth().testTag("apply-replace"), kind = ButtonKind.DANGER)
            TText(tr("оценки необходимости сохранятся; перед заменой будет копия", "ratings are kept; a safety copy is made"), color = c.faint, size = 11.sp, modifier = Modifier.padding(vertical = 4.dp))
        }
        TermButton(tr("отмена", "cancel"), vm::cancelImport, Modifier.fillMaxWidth().padding(top = 6.dp))
    }
    if (confirm) {
        ConfirmDialog(
            tr("заменить", "replace"),
            tr("Текущие данные заменятся содержимым файла (${preview.onlyHere} ваших операций в нём нет).", "Your data becomes the file's content (${preview.onlyHere} of your entries are not in it)."),
            tr("заменить", "replace"),
            {
                confirm = false
                vm.applyImport(ImportMode.REPLACE)
            },
            { confirm = false }, danger = true,
        )
    }
}

@Composable
private fun RatesPage(vm: MainViewModel, ledger: Ledger) {
    val c = Term.colors
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var choosingMain by rememberSaveable { mutableStateOf(false) }
    val main = ledger.mainCurrency
    val used = (ledger.activeAccounts.map { it.currency } + ledger.txs.mapNotNull { it.realCurrency } + ledger.rates.flatMap { listOf(it.from, it.to) })
        .distinct().filter { it != main }.sorted()
    ScreenList(
        "moneylog cfg rates", onBack = vm::back,
        bottom = { TermButton(tr("+ валюта", "+ currency"), { adding = true }, Modifier.fillMaxWidth()) },
    ) {
        item {
            TText(
                tr(
                    "Основная валюта: $main. Курсы задаются вручную; они нужны для общего баланса и подсказки при вводе. Уже записанные операции курс не меняет.",
                    "Main currency: $main. Rates are set by hand; they are used for totals and entry hints. Saved operations keep their amounts.",
                ),
                color = c.dim, size = 12.sp,
            )
        }
        // Amounts are stored in the main currency, so it is fixed once something is recorded.
        if (ledger.isEmpty) {
            item {
                Panel(tr("основная валюта", "main currency")) {
                    MenuLine(tr("в ней считаются итоги", "totals are counted in it"), { choosingMain = true }, value = main)
                }
            }
        }
        item {
            Panel(tr("курсы", "rates")) {
                if (used.isEmpty()) TText(tr("других валют нет", "no other currencies"), color = c.faint, size = 12.sp)
                used.forEach { code ->
                    val rate = ledger.rate(code, main)
                    MenuLine(
                        "1 $code",
                        { editing = code },
                        value = rate?.let { "${formatRate(it)} $main" } ?: tr("не задан", "not set"),
                    )
                }
            }
        }
    }
    editing?.let { code ->
        TextDialog(
            "1 $code = ? $main",
            ledger.rate(code, main)?.let { formatRate(it) } ?: "",
            { text ->
                editing = null
                val value = text.replace(',', '.').replace(" ", "").toDoubleOrNull()
                if (value != null && value > 0 && value.isFinite()) {
                    vm.change { setRate(code, main, value) }
                } else {
                    vm.toast.value = Toast(tr("[err] нужен курс больше нуля", "[err] the rate must be positive"), error = true)
                }
            },
            { editing = null },
            number = true,
        )
    }
    if (adding) {
        ChoiceDialog(tr("валюта", "currency"), Money.CODES.filter { it != main && it !in used }, null, { it }, { editing = it }, { adding = false })
    }
    if (choosingMain) {
        ChoiceDialog(
            tr("основная валюта", "main currency"), Money.CODES, main, { "$it  ${Money.symbol(it).takeIf { s -> s != it }.orEmpty()}" },
            { code -> vm.change { setMainCurrency(code) } }, { choosingMain = false },
        )
    }
}

private fun formatRate(value: Double): String {
    val digits = when {
        value >= 100 -> 2
        value >= 1 -> 4
        else -> 6
    }
    return "%.${digits}f".format(java.util.Locale.US, value).trimEnd('0').trimEnd('.')
}

@Composable
private fun AboutPage(vm: MainViewModel, ledger: Ledger) {
    val c = Term.colors
    ScreenList("moneylog about", onBack = vm::back) {
        item {
            Panel("moneylog ${BuildConfig.VERSION_NAME}") {
                TText(tr("Учёт денег, который никуда их не отправляет.", "A money log that sends nothing anywhere."), size = 14.sp)
                Spacer(Modifier.height(10.dp))
                listOf(
                    tr("интернет — только обновления и ваш Dropbox", "internet only for updates and your Dropbox"),
                    tr("без работы в фоне и уведомлений", "no background work or notifications"),
                    tr("без рекламы и аналитики", "no ads, no tracking"),
                    tr("данные только на телефоне", "data stays on the phone"),
                ).forEach { TText("[ok] $it", color = c.ok, size = 12.sp) }
                Spacer(Modifier.height(10.dp))
                StatLine(tr("операций", "operations"), opsCount(ledger.txs.size + ledger.transfers.size))
                StatLine(tr("основная валюта", "main currency"), ledger.mainCurrency)
            }
        }
        item {
            Panel(tr("необходимость", "necessity")) {
                TText(
                    tr(
                        "0–4 — необязательное, 5–7 — полезное, 8–10 — необходимое. «Можно было не тратить» = сумма × (10 − оценка) / 10. Без своей оценки берётся обычная для категории.",
                        "0–4 optional, 5–7 useful, 8–10 necessary. Avoidable = amount × (10 − score) / 10. Without its own score an entry takes the category's usual one.",
                    ),
                    size = 12.sp,
                )
            }
        }
        item {
            Panel(tr("лицензии", "licences")) {
                TText("JetBrains Mono — SIL Open Font License 1.1", color = c.dim, size = 12.sp)
                TText("AndroidX, Jetpack Compose, Kotlin — Apache 2.0", color = c.dim, size = 12.sp)
            }
        }
    }
}

/** A receipt photo, zoomable with two fingers. */
@Composable
fun PhotoScreen(vm: MainViewModel, name: String) {
    val bitmap by computed(name) { Photos.load(vm.repo.photoFile(name), 2048)?.asImageBitmap() }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Column(Modifier.fillMaxSize()) {
        Header("moneylog photo", onBack = vm::back)
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .pointerInput(name) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 8f)
                        val limitX = size.width * (scale - 1) / 2
                        val limitY = size.height * (scale - 1) / 2
                        val moved = offset + pan
                        offset = Offset(moved.x.coerceIn(-limitX, limitX), moved.y.coerceIn(-limitY, limitY))
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val image = bitmap
            if (image != null) {
                Image(
                    image, tr("фото чека", "photo"),
                    Modifier.fillMaxSize().graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
                    contentScale = ContentScale.Fit,
                )
            } else {
                TText(tr("файл фото недоступен", "photo file is missing"), color = Term.colors.faint)
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
