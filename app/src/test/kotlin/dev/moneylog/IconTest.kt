@file:OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)

package dev.moneylog

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.moneylog.data.Accent
import dev.moneylog.data.ThemeMode
import dev.moneylog.ui.kit.IconTile
import dev.moneylog.ui.kit.PixelIcons
import dev.moneylog.ui.kit.TText
import dev.moneylog.ui.kit.Term
import dev.moneylog.ui.kit.TermTheme
import dev.moneylog.ui.kit.UiPrefs
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w393dp-h1400dp-xhdpi")
class IconTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun everyIconIsElevenByEleven() {
        val source = File("src/main/kotlin/dev/moneylog/ui/kit/PixelIcons.kt").readText()
        val found = Regex("\"([a-z0-9_]+)\" to \"([.#|]+)\"").findAll(source).toList()
        assertEquals(PixelIcons.names.size, found.size)
        for (match in found) {
            val rows = match.groupValues[2].split('|')
            assertEquals("rows of ${match.groupValues[1]}", 11, rows.size)
            rows.forEach { assertEquals("width in ${match.groupValues[1]}", 11, it.length) }
        }
    }

    @Test
    fun gallery() {
        rule.setContent {
            TermTheme(Accent.GREEN, ThemeMode.DARK, 1f, UiPrefs(false, false)) {
                FlowRow(
                    Modifier.fillMaxWidth().background(Term.colors.bg).padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PixelIcons.names.forEach { name ->
                        Column(Modifier.width(68.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            IconTile(name, 0xFF3D8C97.toInt(), size = 48.dp)
                            TText(name.take(11), size = 9.sp, color = Term.colors.dim, maxLines = 1)
                        }
                    }
                }
            }
        }
        rule.onRoot().captureRoboImage("build/screenshots/icons.png")
    }
}
