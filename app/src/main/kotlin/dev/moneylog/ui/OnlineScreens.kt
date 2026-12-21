package dev.moneylog.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.moneylog.BuildConfig
import dev.moneylog.MainViewModel
import dev.moneylog.Toast
import dev.moneylog.UpdateState
import dev.moneylog.core.Dates
import dev.moneylog.core.tr
import dev.moneylog.net.CloudKey
import dev.moneylog.net.Release
import dev.moneylog.net.SyncMode
import dev.moneylog.net.SyncStatus
import dev.moneylog.net.Updates
import dev.moneylog.ui.kit.BlockBar
import dev.moneylog.ui.kit.ButtonKind
import dev.moneylog.ui.kit.CheckLine
import dev.moneylog.ui.kit.ConfirmDialog
import dev.moneylog.ui.kit.MenuLine
import dev.moneylog.ui.kit.Panel
import dev.moneylog.ui.kit.StatLine
import dev.moneylog.ui.kit.TText
import dev.moneylog.ui.kit.Term
import dev.moneylog.ui.kit.TermButton
import dev.moneylog.ui.kit.TermField
import java.io.File
import java.time.Instant
import java.time.ZoneId

/** The version an update state is about, if there is one. */
fun releaseOf(state: UpdateState): Release? = when (state) {
    is UpdateState.Available -> state.release
    is UpdateState.Downloading -> state.release
    is UpdateState.Ready -> state.release
    is UpdateState.Failed -> state.release
    else -> null
}

private fun openPage(vm: MainViewModel, context: Context, url: String) {
    // The user comes back from the browser; the PIN should not greet them at once.
    vm.expectResult()
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { vm.toast.value = Toast(tr("[err] нет браузера", "[err] no browser"), error = true) }
}

private fun stamp(millis: Long): String {
    val time = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())
    return Dates.full(time.toLocalDate()) + " %02d:%02d".format(time.hour, time.minute)
}

// ---- Dropbox ----------------------------------------------------------------------------

@Composable
fun SyncPage(vm: MainViewModel) {
    val status by vm.online.sync.status.collectAsStateWithLifecycle()
    ScreenList("moneylog cfg sync", onBack = vm::back) {
        if (status.connected) connected(vm, status) else disconnected(vm, status)
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.disconnected(vm: MainViewModel, status: SyncStatus) {
    item {
        TText(
            tr(
                "Общая копия данных в вашем Dropbox: переносит операции и фото между телефонами и хранит их вне телефона. Всё шифруется на телефоне вашим паролем, Dropbox не видит содержимого. Приложение видит только свою папку. Синхронизация идёт, только пока приложение открыто.",
                "A shared copy of your data in your Dropbox: carries entries and photos between phones and keeps them off the phone. Everything is encrypted on the phone with your password, so Dropbox cannot see it. The app sees only its own folder. It syncs only while the app is open.",
            ),
            color = Term.colors.dim, size = 12.sp,
        )
    }
    status.lastError?.let { error -> item { TText("[err] $error", color = Term.colors.err, size = 12.sp) } }
    item { SignInPanel(vm, status) }
}

@Composable
private fun SignInPanel(vm: MainViewModel, status: SyncStatus) {
    val context = LocalContext.current
    val c = Term.colors
    var key by rememberSaveable { mutableStateOf(status.appKey) }
    var code by rememberSaveable { mutableStateOf("") }
    var help by rememberSaveable { mutableStateOf(false) }
    val busy by vm.busy.collectAsStateWithLifecycle()
    Panel(tr("подключение", "connect")) {
        if (BuildConfig.DROPBOX_KEY.isEmpty()) {
            TText(tr("App key вашего приложения Dropbox", "App key of your Dropbox app"), color = c.dim, size = 12.sp)
            TermField(key, { key = it }, Modifier.padding(top = 6.dp).testTag("app-key"), hint = "app key", maxLength = 40)
            MenuLine(
                tr("где взять App key", "where to get an app key"), { help = !help },
                mark = if (help) "▲" else "▼",
            )
            if (help) {
                TText(
                    tr(
                        "Это делается один раз:\n1. Откройте dropbox.com/developers/apps → Create app.\n2. Scoped access → App folder → любое свободное имя.\n3. Вкладка Permissions: включите files.metadata.read, files.content.read и files.content.write, нажмите Submit.\n4. Вкладка Settings: скопируйте App key сюда.",
                        "Once only:\n1. Open dropbox.com/developers/apps → Create app.\n2. Scoped access → App folder → any free name.\n3. Permissions tab: enable files.metadata.read, files.content.read and files.content.write, press Submit.\n4. Settings tab: copy the App key here.",
                    ),
                    size = 12.sp,
                )
                TermButton(
                    tr("открыть страницу Dropbox", "open the Dropbox page"),
                    { openPage(vm, context, "https://www.dropbox.com/developers/apps") },
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        }
        TermButton(
            tr("1. получить код в браузере", "1. get a code in the browser"),
            { vm.dropboxSignIn(key)?.let { openPage(vm, context, it) } },
            Modifier.fillMaxWidth().padding(top = 8.dp).testTag("get-code"),
            kind = if (status.awaitingCode) ButtonKind.NORMAL else ButtonKind.PRIMARY,
        )
        if (status.awaitingCode) {
            TermField(code, { code = it }, Modifier.padding(top = 10.dp).testTag("code"), hint = tr("вставьте код сюда", "paste the code here"), maxLength = 300)
            TermButton(
                tr("2. подключить", "2. connect"),
                { vm.dropboxConnect(code) },
                Modifier.fillMaxWidth().padding(top = 8.dp).testTag("connect"),
                kind = ButtonKind.PRIMARY,
                enabled = code.isNotBlank() && !busy,
            )
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.connected(vm: MainViewModel, status: SyncStatus) {
    item { ConnectedPanels(vm, status) }
}

@Composable
private fun ConnectedPanels(vm: MainViewModel, status: SyncStatus) {
    val c = Term.colors
    val syncing by vm.online.syncing.collectAsStateWithLifecycle()
    var confirm by rememberSaveable { mutableStateOf<String?>(null) }
    androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Panel("dropbox", trailing = tr("подключён", "connected")) {
            StatLine(
                tr("синхронизировано", "synced"),
                if (status.lastSync == 0L) tr("ещё ни разу", "never") else stamp(status.lastSync),
                valueColor = if (status.lastSync == 0L) c.warn else c.dim,
            )
            if (!status.passwordNeeded) StatLine(tr("шифрование", "encryption"), tr("включено", "on"), valueColor = c.ok)
            status.lastError?.let { TText("[err] $it", color = c.err, size = 12.sp, modifier = Modifier.padding(top = 6.dp)) }
            if (!status.blocked) {
                TermButton(
                    if (syncing) tr("синхронизирую…", "syncing…") else tr("синхронизировать сейчас", "sync now"),
                    { vm.syncNow() },
                    Modifier.fillMaxWidth().padding(top = 8.dp).testTag("sync-now"),
                    kind = ButtonKind.PRIMARY, enabled = !syncing,
                )
                CheckLine(
                    tr("синхронизировать самому", "sync by itself"), status.auto, { vm.online.sync.auto = it },
                    hint = tr("при открытии и после изменений, пока приложение на экране", "on opening and after changes, while the app is on screen"),
                )
            }
        }
        if (status.passwordNeeded) PasswordPanel(vm)
        if (status.choiceNeeded && !status.passwordNeeded) {
            Panel(tr("как объединить?", "how to join them?"), borderColor = c.warn) {
                TText(
                    tr(
                        "В Dropbox уже есть данные, а на телефоне — другие или заменённые. Пока вы не выберете, ничего не синхронизируется.",
                        "Dropbox already holds data, and the phone holds other or replaced data. Nothing syncs until you choose.",
                    ),
                    size = 12.sp,
                )
                TermButton(
                    tr("объединить (ничего не пропадёт)", "merge (nothing is lost)"), { vm.syncNow(SyncMode.MERGE) },
                    Modifier.fillMaxWidth().padding(top = 8.dp).testTag("sync-merge"), kind = ButtonKind.PRIMARY, enabled = !syncing,
                )
            }
        }
        if (!status.passwordNeeded) Panel(tr("заменить одно другим", "overwrite one side")) {
            MenuLine(
                tr("взять из Dropbox", "take from Dropbox"), { if (!syncing) confirm = "cloud" },
                hint = tr("данные на телефоне заменятся; перед этим будет копия", "replaces the phone's data; a copy is kept first"),
            )
            MenuLine(
                tr("отправить с телефона", "send from the phone"), { if (!syncing) confirm = "phone" },
                hint = tr("данные в Dropbox заменятся; прежние версии Dropbox хранит у себя", "replaces the data in Dropbox, which keeps earlier versions"),
            )
        }
        Panel(tr("доступ", "access")) {
            MenuLine(tr("отключить Dropbox", "disconnect Dropbox"), { confirm = "off" }, color = c.err, hint = tr("данные на телефоне и в Dropbox остаются", "data stays on the phone and in Dropbox"))
        }
    }
    when (confirm) {
        "cloud" -> ConfirmDialog(
            tr("взять из Dropbox", "take from Dropbox"),
            tr("Все данные на телефоне заменятся теми, что лежат в Dropbox. Продолжить?", "All data on the phone is replaced by what Dropbox holds. Continue?"),
            tr("заменить", "replace"),
            {
                confirm = null
                vm.syncNow(SyncMode.TAKE_CLOUD)
            },
            { confirm = null }, danger = true,
        )
        "phone" -> ConfirmDialog(
            tr("отправить с телефона", "send from the phone"),
            tr(
                "Данные в Dropbox заменятся теми, что на телефоне. Другие телефоны при следующей синхронизации могут вернуть свои записи. Продолжить?",
                "The data in Dropbox is replaced by the phone's. Other phones may bring their records back at their next sync. Continue?",
            ),
            tr("заменить", "replace"),
            {
                confirm = null
                vm.syncNow(SyncMode.TAKE_PHONE)
            },
            { confirm = null }, danger = true,
        )
        "off" -> ConfirmDialog(
            "Dropbox", tr("Отключить синхронизацию?", "Turn the sync off?"), tr("отключить", "disconnect"),
            {
                confirm = null
                vm.dropboxDisconnect()
            },
            { confirm = null }, danger = true,
        )
    }
}

/** The one password everything in Dropbox is encrypted with. */
@Composable
private fun PasswordPanel(vm: MainViewModel) {
    val c = Term.colors
    // Deliberately not saved: a password should not end up in the system's saved state.
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(false) }
    val busy by vm.busy.collectAsStateWithLifecycle()
    val long = CloudKey.acceptable(password)
    val same = password == again
    Panel(tr("пароль шифрования", "encryption password"), borderColor = c.warn) {
        TText(
            tr(
                "Всё, что уходит в Dropbox, шифруется на телефоне этим паролем. Придумайте его; если копия в Dropbox уже зашифрована (с другого телефона), введите тот же.",
                "Everything sent to Dropbox is encrypted on the phone with this password. Choose one; if the copy in Dropbox is already encrypted (from another phone), enter the same.",
            ),
            size = 12.sp,
        )
        TermField(
            password, { password = it }, Modifier.padding(top = 10.dp).testTag("password"),
            hint = tr("пароль", "password"), secret = !shown, maxLength = 100,
        )
        TermField(
            again, { again = it }, Modifier.padding(top = 8.dp).testTag("password-again"),
            hint = tr("ещё раз", "once more"), secret = !shown, maxLength = 100,
        )
        CheckLine(tr("показать пароль", "show the password"), shown, { shown = it })
        val problem = when {
            password.isNotEmpty() && !long -> tr("не короче ${CloudKey.MIN_PASSWORD} символов", "at least ${CloudKey.MIN_PASSWORD} characters")
            again.isNotEmpty() && !same -> tr("пароли не совпадают", "the passwords differ")
            else -> null
        }
        if (problem != null) TText("[warn] $problem", color = c.warn, size = 12.sp)
        TermButton(
            tr("зашифровать и синхронизировать", "encrypt and sync"),
            { vm.setSyncPassword(password) },
            Modifier.fillMaxWidth().padding(top = 8.dp).testTag("set-password"),
            kind = ButtonKind.PRIMARY, enabled = long && same && !busy,
        )
        TText(
            tr(
                "Запишите пароль: восстановить его нельзя. Если забудете, данные на телефоне останутся, а копию в Dropbox придётся удалить вручную и создать заново.",
                "Write it down: it cannot be recovered. If you forget it, the data on the phone stays, but the copy in Dropbox has to be deleted by hand and made again.",
            ),
            color = c.faint, size = 11.sp, modifier = Modifier.padding(top = 8.dp),
        )
    }
}

// ---- updates ----------------------------------------------------------------------------

/** Hands the downloaded file to the system installer, which asks the user itself. */
private fun install(vm: MainViewModel, context: Context, file: File) {
    vm.expectResult()
    runCatching {
        if (!context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            vm.toast.value = Toast(tr("разрешите установку и нажмите «установить» ещё раз", "allow installing, then press install again"))
        } else {
            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
            context.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }.onFailure { vm.toast.value = Toast(tr("[err] не получилось открыть установщик", "[err] cannot open the installer"), error = true) }
}

@Composable
fun UpdatePage(vm: MainViewModel) {
    val context = LocalContext.current
    val c = Term.colors
    val state by vm.online.update.collectAsStateWithLifecycle()
    val auto by vm.online.autoCheck.collectAsStateWithLifecycle()
    val skipped by vm.online.skipped.collectAsStateWithLifecycle()
    val release = releaseOf(state)
    val notes = remember(release) { release?.notes?.replace("\r", "")?.trim()?.take(4000).orEmpty() }
    ScreenList("moneylog update", onBack = vm::back) {
        item {
            Panel(tr("версии", "versions")) {
                StatLine(tr("установлена", "installed"), BuildConfig.VERSION_NAME)
                if (release != null) StatLine(tr("доступна", "available"), release.version, valueColor = c.accent)
                when (val s = state) {
                    UpdateState.Checking -> TText(tr("проверяю…", "checking…"), color = c.dim, size = 12.sp)
                    UpdateState.UpToDate -> TText(tr("[ok] это последняя версия", "[ok] this is the latest version"), color = c.ok, size = 12.sp)
                    is UpdateState.Failed -> TText("[err] ${s.message}", color = c.err, size = 12.sp)
                    is UpdateState.Downloading -> {
                        TText(tr("скачиваю… ", "downloading… ") + "${(s.progress * 100).toInt()}%", color = c.dim, size = 12.sp)
                        BlockBar(s.progress, Modifier.fillMaxWidth().padding(top = 4.dp), color = c.accent)
                    }
                    else -> Unit
                }
                val size = release?.let { " · %.1f".format(it.size / 1_048_576.0) + tr(" МБ", " MB") }.orEmpty()
                when (val s = state) {
                    is UpdateState.Ready -> {
                        TText(tr("[ok] файл скачан и проверен", "[ok] downloaded and verified"), color = c.ok, size = 12.sp)
                        TermButton(
                            tr("установить", "install"), { install(vm, context, s.file) },
                            Modifier.fillMaxWidth().padding(top = 8.dp).testTag("install"), kind = ButtonKind.PRIMARY,
                        )
                    }
                    is UpdateState.Available, is UpdateState.Failed -> if (release != null) {
                        TermButton(
                            tr("скачать и проверить", "download and verify") + size, { vm.downloadUpdate() },
                            Modifier.fillMaxWidth().padding(top = 8.dp).testTag("download"), kind = ButtonKind.PRIMARY,
                        )
                    }
                    else -> Unit
                }
                if (state !is UpdateState.Downloading) {
                    TermButton(
                        tr("проверить сейчас", "check now"), { vm.checkUpdate(manual = true) },
                        Modifier.fillMaxWidth().padding(top = 8.dp).testTag("check-update"),
                        enabled = state != UpdateState.Checking,
                    )
                }
            }
        }
        if (release != null) {
            item {
                Panel(tr("что нового", "what is new")) {
                    TText(notes.ifEmpty { "—" }, size = 12.sp)
                    if (release.version != skipped) {
                        TermButton(
                            tr("не напоминать об этой версии", "do not remind me of this one"), { vm.online.skip(release.version) },
                            Modifier.fillMaxWidth().padding(top = 8.dp),
                        )
                    }
                }
            }
        }
        item {
            CheckLine(
                tr("проверять при открытии", "check when the app opens"), auto, { vm.online.setAutoCheck(it) },
                hint = tr("не чаще раза в день; в фоне ничего не происходит", "at most once a day; nothing happens in the background"),
            )
        }
        item {
            MenuLine(
                tr("все версии на GitHub", "all versions on GitHub"),
                { openPage(vm, context, "https://github.com/${Updates.REPOSITORY}/releases") },
            )
        }
    }
}
