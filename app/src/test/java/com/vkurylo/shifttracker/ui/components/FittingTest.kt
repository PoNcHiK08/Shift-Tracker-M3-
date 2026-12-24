package com.vkurylo.shifttracker.ui.components

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vkurylo.shifttracker.R
import com.vkurylo.shifttracker.domain.model.Job
import com.vkurylo.shifttracker.domain.model.Shift
import com.vkurylo.shifttracker.domain.model.ShiftWithJob
import com.vkurylo.shifttracker.ui.theme.ShiftTrackerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.LocalTime

/** What used to be cut off or pushed out at a big font on a narrow phone. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "uk-w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FittingTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun buttonsShareTheRowByWeightWhileTheirLabelsFitAndByLabelLengthOtherwise() {
        assertEquals(listOf(100, 100, 100), choiceWidths(300, 20, listOf(50, 80, 30), listOf(1f, 1f, 1f)))
        assertEquals(listOf(160, 100), choiceWidths(260, 20, listOf(50, 50), listOf(1.6f, 1f)))
        // 240 of labels in 300 - 3 * 20: full size, the long label just gets more room.
        assertEquals(listOf(140, 60, 100), choiceWidths(300, 20, listOf(120, 40, 80), listOf(1f, 1f, 1f)))
        // Twice too long: every label gets half its length.
        assertEquals(listOf(140, 60, 100), choiceWidths(300, 20, listOf(240, 80, 160), listOf(1f, 1f, 1f)))
        assertTrue(choiceWidths(0, 20, listOf(10, 10), listOf(1f, 1f)).all { it >= 0 })
    }

    @Test
    fun anAmountWiderThanItsPlaceIsShownWholeAndSmaller() {
        composeRule.setContent {
            ShiftTrackerTheme(darkTheme = false, dynamicColor = false) {
                Column {
                    Box(Modifier.width(80.dp).testTag("narrow")) {
                        RollingText("Прогноз: 12 345,00 zł", 1, MaterialTheme.typography.titleLarge, Modifier.testTag("shrunk"))
                    }
                    Box(Modifier.width(360.dp)) {
                        RollingText("Прогноз: 12 345,00 zł", 1, MaterialTheme.typography.titleLarge, Modifier.testTag("whole"))
                    }
                }
            }
        }
        val whole = composeRule.onNodeWithTag("whole").getUnclippedBoundsInRoot()
        val shrunk = composeRule.onNodeWithTag("shrunk").getUnclippedBoundsInRoot()
        assertTrue("it fits whole at 360 dp", (whole.right - whole.left) in 100.dp..359.dp)
        assertEquals(80f, (shrunk.right - shrunk.left).value, 1f)
        val scale = (shrunk.right - shrunk.left) / (whole.right - whole.left)
        assertEquals("shrunk in proportion", scale, (shrunk.bottom - shrunk.top) / (whole.bottom - whole.top), 0.03f)
    }

    @Test
    fun theMoonOfANightShiftWithABreakKeepsItsSize() {
        val job = Job(id = 1, name = "Кавʼярня", hourlyRateGrosze = 3_000, color = 0xFFFDD835.toInt())
        val shift = Shift(
            id = 1, jobId = 1, date = LocalDate.of(2026, 12, 10), start = LocalTime.of(22, 0), end = LocalTime.of(6, 0),
            unpaidBreakMinutes = 30, hourlyRateGrosze = 3_000,
        )
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.3f)) {
                ShiftTrackerTheme(darkTheme = false, dynamicColor = false) {
                    Box(Modifier.width(336.dp)) { ShiftCard(ShiftWithJob(shift, job), onClick = {}) }
                }
            }
        }
        val label = ApplicationProvider.getApplicationContext<Application>().getString(R.string.overnight_shift)
        val moon = composeRule.onNodeWithContentDescription(label, substring = true, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(16f, (moon.right - moon.left).value, 0.5f)
    }
}
