package dev.moneylog.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.moneylog.MainViewModel
import dev.moneylog.core.Dates
import dev.moneylog.core.Lang
import dev.moneylog.core.Ledger
import dev.moneylog.core.tr
import dev.moneylog.data.RepoState
import dev.moneylog.data.ThemeMode
import dev.moneylog.ui.kit.ButtonKind
import dev.moneylog.ui.kit.ConfirmDialog
import dev.moneylog.ui.kit.Cursor
import dev.moneylog.ui.kit.PanelShape
import dev.moneylog.ui.kit.TText
import dev.moneylog.ui.kit.Term
import dev.moneylog.ui.kit.TermButton
import dev.moneylog.ui.kit.TermDialog
import dev.moneylog.ui.kit.TermTheme
import dev.moneylog.ui.kit.UiPrefs
import dev.moneylog.ui.kit.rememberHaptic
import kotlinx.coroutines.delay

@Composable
fun AppRoot(vm: MainViewModel, onThemeChange: (dark: Boolean) -> Unit = {}) {
    val settings by vm.prefs.settings.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val locked by vm.locked.collectAsStateWithLifecycle()
    // Set before anything below is composed, so every text uses the chosen language.
    Lang.current = settings.language
    LaunchedEffect(settings.theme) { onThemeChange(settings.theme == ThemeMode.DARK) }

    TermTheme(
        settings.accent, settings.theme, settings.textScale.factor,
        UiPrefs(settings.animations, settings.haptics),
    ) {
        key(settings.language) {
            Box(Modifier.fillMaxSize().background(Term.colors.bg)) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.safeDrawing),
                ) {
                    when (val s = state) {
                        RepoState.Loading -> Boot()
                        is RepoState.Failed -> Failure(vm, s.message)
                        is RepoState.Ready -> if (locked) LockScreen(vm) else Main(vm, s.ledger)
                    }
                    ToastHost(vm, Modifier.align(Alignment.BottomCenter))
                }
            }
        }
    }
}

@Composable
private fun Boot() {
    Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
        TText("~ $ moneylog ", color = Term.colors.accent, size = 15.sp, bold = true)
        Cursor()
    }
}

@Composable
private fun Failure(vm: MainViewModel, message: String) {
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.padding(20.dp)) {
        TText("[err] " + tr("не удалось открыть данные", "cannot open the data"), color = Term.colors.err, size = 15.sp, bold = true)
        Spacer(Modifier.height(10.dp))
        TText(message, color = Term.colors.dim)
        Spacer(Modifier.height(10.dp))
        TText(
            tr(
                "Файлы не удалены. Сначала перезапустите приложение. Если не помогло, начните с пустой базы и загрузите свой бэкап: повреждённый файл останется на телефоне.",
                "Nothing was deleted. Restart the app first. If that does not help, start an empty database and import your backup: the damaged file stays on the phone.",
            ),
            color = Term.colors.dim,
        )
        Spacer(Modifier.height(16.dp))
        TermButton(
            tr("начать с пустой базы", "start an empty database"), { confirm = true },
            Modifier.fillMaxWidth().testTag("start-over"), kind = ButtonKind.DANGER,
        )
    }
    if (confirm) {
        ConfirmDialog(
            title = tr("пустая база", "empty database"),
            message = tr("Открыть приложение с пустой базой?", "Open the app with an empty database?"),
            confirm = tr("начать", "start"),
            onConfirm = {
                confirm = false
                vm.startOver()
            },
            onDismiss = { confirm = false },
            danger = true,
        )
    }
}

/** Tells that damaged data was replaced by a copy, so that lost entries are not a surprise. */
@Composable
private fun RecoveredDialog(vm: MainViewModel) {
    val recovered by vm.recovered.collectAsStateWithLifecycle()
    val time = recovered ?: return
    val stamp = Dates.full(time.toLocalDate()) + " %02d:%02d".format(time.hour, time.minute)
    TermDialog(tr("восстановление", "recovery"), { vm.recovered.value = null }) {
        TText(
            tr(
                "[warn] База данных была повреждена. Восстановлена копия от $stamp. Проверьте последние операции: всё, что внесено после этой копии, нужно ввести заново.",
                "[warn] The database was damaged. The copy of $stamp was restored. Check your latest entries: anything added after that copy must be entered again.",
            ),
            color = Term.colors.warn, size = 13.sp,
        )
        TermButton(
            tr("понятно", "got it"), { vm.recovered.value = null },
            Modifier.fillMaxWidth().padding(top = 12.dp), kind = ButtonKind.PRIMARY,
        )
    }
}

@Composable
private fun Main(vm: MainViewModel, ledger: Ledger) {
    val preview by vm.importPreview.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val today by vm.today.collectAsStateWithLifecycle()
    val animate = Term.prefs.animations
    val holder = rememberSaveableStateHolder()
    val top = vm.stack.lastOrNull()

    BackHandler(enabled = top != null) { vm.back() }
    BackHandler(enabled = top == null && vm.tab != Tab.HOME) { vm.select(Tab.HOME) }
    // The editor asks before dropping what was typed.
    var leaving by remember { mutableStateOf(false) }
    BackHandler(enabled = top == Screen.Editor && vm.draft?.changed == true) { leaving = true }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AnimatedContent(
                targetState = top to vm.tab,
                transitionSpec = {
                    if (!animate) {
                        ContentTransform(EnterTransition.None, ExitTransition.None)
                    } else {
                        val rise = targetState.first != null && initialState.first == null
                        val enter = fadeIn(tween(160)) +
                            slideInVertically(tween(220, easing = FastOutSlowInEasing)) { if (rise) it / 8 else it / 40 }
                        enter togetherWith fadeOut(tween(90))
                    }
                },
                contentKey = { (screen, tab) -> screen?.key ?: tab.name },
                label = "screen",
            ) { (screen, tab) ->
                // Each screen keeps its scroll position while others are on top of it.
                holder.SaveableStateProvider(screen?.key ?: tab.name) {
                    Box(Modifier.fillMaxSize().background(Term.colors.bg)) {
                        if (screen == null) {
                            when (tab) {
                                Tab.HOME -> HomeScreen(vm, ledger, today)
                                Tab.LOG -> LogScreen(vm, ledger, today)
                                Tab.PLOT -> PlotScreen(vm, ledger, today)
                                Tab.STAT -> StatScreen(vm, ledger, today)
                                Tab.CONFIG -> ConfigScreen(vm, ledger)
                            }
                        } else {
                            Overlay(vm, ledger, today, screen)
                        }
                    }
                }
            }
        }
        if (top == null) TabBar(vm.tab, vm::select)
    }

    if (leaving) {
        ConfirmDialog(
            title = tr("выйти", "leave"),
            message = tr("Введённое не сохранено. Закрыть без сохранения?", "Nothing is saved yet. Close anyway?"),
            confirm = tr("закрыть", "close"),
            onConfirm = {
                leaving = false
                vm.back()
            },
            onDismiss = { leaving = false },
            danger = true,
        )
    }
    preview?.let { ImportDialog(vm, ledger, it, today) }
    RecoveredDialog(vm)
    if (busy) BusyCover()
}

@Composable
private fun Overlay(vm: MainViewModel, ledger: Ledger, today: java.time.LocalDate, screen: Screen) {
    when (screen) {
        Screen.Editor -> EditorScreen(vm, ledger, today)
        Screen.Accounts -> AccountsScreen(vm, ledger)
        is Screen.AccountEdit -> AccountEditScreen(vm, ledger, screen.uid)
        is Screen.AccountView -> AccountViewScreen(vm, ledger, today, screen.uid)
        Screen.Categories -> CategoriesScreen(vm, ledger, today)
        is Screen.CategoryEdit -> CategoryEditScreen(vm, ledger, screen.uid, screen.type)
        is Screen.CategoryView -> CategoryViewScreen(vm, ledger, today, screen.uid)
        Screen.Tags -> TagsScreen(vm, ledger)
        is Screen.Plans -> PlansScreen(vm, ledger, today, screen.kind)
        is Screen.PlanEdit -> PlanEditScreen(vm, ledger, today, screen.uid, screen.kind)
        Screen.Rate -> RateScreen(vm, ledger, today)
        is Screen.Settings -> SettingsScreen(vm, ledger, screen.page)
        is Screen.Photo -> PhotoScreen(vm, screen.name)
    }
}

@Composable
private fun TabBar(current: Tab, onSelect: (Tab) -> Unit) {
    val c = Term.colors
    val haptic = rememberHaptic()
    Column {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.border))
        Row(
            Modifier.fillMaxWidth().background(c.panel).padding(horizontal = 6.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (tab in Tab.entries) {
                val selected = tab == current
                Column(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 46.dp)
                        .clip(PanelShape)
                        .background(if (selected) c.accent.copy(alpha = 0.14f) else Color.Transparent)
                        .border(1.dp, if (selected) c.accent.copy(alpha = 0.55f) else Color.Transparent, PanelShape)
                        .semantics { this.selected = selected }
                        .testTag("tab:${tab.label}")
                        .clickable(role = Role.Tab) {
                            haptic()
                            onSelect(tab)
                        }
                        .padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    TText(tab.mark, color = if (selected) c.accent else c.faint, size = 14.sp, bold = true)
                    TText(tab.label, color = if (selected) c.accent else c.dim, size = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun ToastHost(vm: MainViewModel, modifier: Modifier = Modifier) {
    val toast by vm.toast.collectAsStateWithLifecycle()
    val shown = toast
    var last by remember { mutableStateOf(shown) }
    if (shown != null) last = shown
    LaunchedEffect(shown?.id) {
        if (shown != null) {
            delay(if (shown.undo != null || shown.error) 5000 else 2500)
            vm.toast.compareAndSet(shown, null)
        }
    }
    val animate = Term.prefs.animations
    AnimatedVisibility(
        visible = shown != null,
        modifier = modifier.padding(horizontal = 12.dp).padding(bottom = 68.dp),
        enter = if (animate) fadeIn() + slideInVertically { it / 2 } else EnterTransition.None,
        exit = if (animate) fadeOut() + slideOutVertically { it / 2 } else ExitTransition.None,
    ) {
        val t = last ?: return@AnimatedVisibility
        val c = Term.colors
        Row(
            Modifier
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .background(c.raised, PanelShape)
                .border(1.dp, if (t.error) c.err else c.accent.copy(alpha = 0.6f), PanelShape)
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag("toast")
                .clickable { vm.toast.value = null }
                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TText(t.text, modifier = Modifier.weight(1f).padding(vertical = 8.dp), color = if (t.error) c.err else c.text)
            if (t.undo != null) {
                TermButton(t.undoLabel ?: tr("отменить", "undo"), {
                    vm.toast.value = null
                    t.undo.invoke()
                })
            }
        }
    }
}

/** Blocks taps while a file is being read or written. */
@Composable
private fun BusyCover() {
    val c = Term.colors
    Box(
        Modifier
            .fillMaxSize()
            .background(c.bg.copy(alpha = 0.75f))
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } },
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TText(tr("работаю… ", "working… "), color = c.accent, size = 15.sp, align = TextAlign.Center)
            Cursor()
        }
    }
}
