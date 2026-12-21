package dev.moneylog

import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import dev.moneylog.data.ThemeMode
import dev.moneylog.ui.AppRoot
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bars(viewModel.prefs.settings.value.theme == ThemeMode.DARK)
        // The window background matches the theme from the first frame.
        if (viewModel.prefs.settings.value.theme == ThemeMode.LIGHT) {
            window.setBackgroundDrawableResource(R.color.term_bg_light)
        }
        lifecycleScope.launch {
            viewModel.prefs.settings
                .map { it.hideInRecents }
                .distinctUntilChanged()
                .collect { hide ->
                    if (hide) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    }
                }
        }
        setContent { AppRoot(viewModel, onThemeChange = ::bars) }
    }

    private fun bars(dark: Boolean) {
        val style = if (dark) {
            SystemBarStyle.dark(Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }

    override fun onStart() {
        super.onStart()
        viewModel.onStart()
    }

    override fun onStop() {
        // A rotation is not leaving the app.
        if (!isChangingConfigurations) viewModel.onStop()
        super.onStop()
    }
}
