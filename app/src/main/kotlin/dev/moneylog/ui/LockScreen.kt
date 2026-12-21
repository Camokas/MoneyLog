package dev.moneylog.ui

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.moneylog.MainViewModel
import dev.moneylog.core.tr
import dev.moneylog.ui.kit.PanelShape
import dev.moneylog.ui.kit.TText
import dev.moneylog.ui.kit.Term
import dev.moneylog.ui.kit.TermButton
import dev.moneylog.ui.kit.TermDialog
import dev.moneylog.ui.kit.rememberHaptic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun biometricAvailable(context: Context): Boolean = try {
    when {
        Build.VERSION.SDK_INT >= 30 -> context.getSystemService(BiometricManager::class.java)
            ?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS
        Build.VERSION.SDK_INT == 29 -> {
            @Suppress("DEPRECATION")
            context.getSystemService(BiometricManager::class.java)?.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
        }
        // Android 9 has no way to ask: offer it when there is a sensor; the prompt handles the rest.
        else -> context.packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
    }
} catch (e: Exception) {
    false
}

private fun authenticate(activity: Activity, cancel: CancellationSignal, onSuccess: () -> Unit) {
    val executor = activity.mainExecutor
    BiometricPrompt.Builder(activity)
        .setTitle("moneylog")
        .setNegativeButton("PIN", executor) { _, _ -> }
        .build()
        .authenticate(cancel, executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = onSuccess()
        })
}

@Composable
private fun Dots(length: Int, filled: Int) {
    val c = Term.colors
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.semantics { contentDescription = "$filled / $length" }) {
        repeat(length) { i ->
            Box(Modifier.size(14.dp).background(if (i < filled) c.accent else c.border))
        }
    }
}

@Composable
private fun PinPad(onDigit: (Char) -> Unit, onErase: () -> Unit, extra: Pair<String, () -> Unit>?) {
    val c = Term.colors
    val haptic = rememberHaptic()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf(extra?.first ?: "", "0", "⌫"))
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { key ->
                    if (key.isEmpty()) {
                        Spacer(Modifier.size(width = 76.dp, height = 56.dp))
                    } else {
                        Box(
                            Modifier
                                .size(width = 76.dp, height = 56.dp)
                                .clip(PanelShape)
                                .background(c.panel)
                                .border(1.dp, c.border, PanelShape)
                                .testTag("pin:$key")
                                .clickable {
                                    haptic()
                                    when {
                                        key == "⌫" -> onErase()
                                        key.length == 1 && key[0].isDigit() -> onDigit(key[0])
                                        else -> extra?.second?.invoke()
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) { TText(key, size = if (key.length > 1) 12.sp else 22.sp, bold = true) }
                    }
                }
            }
        }
    }
}

@Composable
fun LockScreen(vm: MainViewModel) {
    val c = Term.colors
    val context = LocalContext.current
    val settings by vm.prefs.settings.collectAsStateWithLifecycle()
    val length = vm.prefs.pinLength
    var pin by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var wait by remember { mutableIntStateOf((vm.prefs.pinDelay(System.currentTimeMillis()) / 1000).toInt()) }
    val scope = rememberCoroutineScope()
    val canBiometric = remember { settings.biometric && biometricAvailable(context) }
    var cancel by remember { mutableStateOf<CancellationSignal?>(null) }

    fun fingerprint() {
        val activity = context as? Activity ?: return
        cancel?.cancel()
        val signal = CancellationSignal()
        cancel = signal
        runCatching { authenticate(activity, signal) { vm.unlock() } }
    }
    LaunchedEffect(Unit) { if (canBiometric) fingerprint() }
    DisposableEffect(Unit) { onDispose { cancel?.cancel() } }
    LaunchedEffect(wait) {
        if (wait > 0) {
            delay(1000)
            wait -= 1
        }
    }

    fun enter(digit: Char) {
        if (checking || wait > 0 || pin.length >= length) return
        wrong = false
        pin += digit
        if (pin.length == length) {
            checking = true
            scope.launch {
                val now = System.currentTimeMillis()
                val ok = withContext(Dispatchers.Default) { vm.prefs.checkPin(pin, now) }
                if (ok) {
                    vm.unlock()
                } else {
                    wrong = true
                    pin = ""
                    wait = ((vm.prefs.pinDelay(System.currentTimeMillis()) + 999) / 1000).toInt()
                }
                checking = false
            }
        }
    }

    Column(
        Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        TText("~ $ moneylog unlock", color = c.accent, size = 16.sp, bold = true)
        Spacer(Modifier.height(28.dp))
        Dots(length, pin.length)
        Spacer(Modifier.height(16.dp))
        TText(
            when {
                wait > 0 -> tr("[wait] подождите $wait с", "[wait] wait $wait s")
                wrong -> tr("[err] неверный PIN", "[err] wrong PIN")
                checking -> "…"
                else -> tr("введите PIN", "enter the PIN")
            },
            color = if (wrong || wait > 0) c.err else c.dim,
        )
        Spacer(Modifier.height(28.dp).width(1.dp))
        PinPad(
            ::enter,
            {
                pin = pin.dropLast(1)
                wrong = false
            },
            if (canBiometric) tr("палец", "finger") to ::fingerprint else null,
        )
    }
}

/** Asks for a PIN of 4 to 8 digits. */
@Composable
fun PinDialog(title: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var pin by rememberSaveable(title) { mutableStateOf("") }
    TermDialog(title, onDismiss) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Dots(8, pin.length)
            Spacer(Modifier.height(16.dp))
            PinPad(
                { if (pin.length < 8) pin += it },
                { pin = pin.dropLast(1) },
                null,
            )
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TermButton(tr("отмена", "cancel"), onDismiss)
                TermButton("ok", {
                    val value = pin
                    pin = ""
                    onDone(value)
                }, enabled = pin.length >= 4, modifier = Modifier.testTag("pin-ok"))
            }
        }
    }
}
