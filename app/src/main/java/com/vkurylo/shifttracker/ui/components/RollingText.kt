package com.vkurylo.shifttracker.ui.components

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.LayoutModifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.vkurylo.shifttracker.domain.model.Amounts
import com.vkurylo.shifttracker.ui.util.Formatters
import com.vkurylo.shifttracker.ui.util.currentLocale
import kotlin.math.roundToInt

/** Money that rolls like a mechanical counter ("drum") whenever the amount changes. */
@Composable
fun RollingMoney(
    grosze: Long,
    currency: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    prefix: String = "",
) {
    RollingText(
        text = prefix + Formatters.money(grosze, currency, currentLocale()),
        value = grosze,
        style = style,
        modifier = modifier,
        color = color,
    )
}

/**
 * Totals per currency, one rolling line each, the largest first. With a single currency this is
 * exactly one [RollingMoney]; with none, zero in [fallbackCurrency].
 */
@Composable
fun RollingAmounts(
    amounts: Amounts,
    fallbackCurrency: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    /** The currencies' order, where several figures belong together and must read line by line; null: largest first. */
    order: List<String>? = null,
) {
    val lines = amounts.lines(order, fallbackCurrency)
    if (lines.size == 1) {
        RollingMoney(grosze = lines[0].second, currency = lines[0].first, style = style, modifier = modifier, color = color)
    } else {
        Column(modifier, horizontalAlignment = horizontalAlignment) {
            lines.forEach { (code, value) ->
                key(code) { RollingMoney(grosze = value, currency = code, style = style, color = color) }
            }
        }
    }
}

/**
 * Totals per currency inside a label, e.g. "Forecast: 1 200,00 zł" ([label] is a string with one %1$s for the amount),
 * the amount rolling like [RollingMoney]. The largest currency is in the label; each other one is on its own line
 * under it, so a narrow place never cuts one off. With none, zero in [fallbackCurrency].
 */
@Composable
fun RollingAmountsLabel(
    @StringRes label: Int,
    amounts: Amounts,
    fallbackCurrency: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    /** As in [RollingAmounts]. */
    order: List<String>? = null,
) {
    val locale = currentLocale()
    val lines = amounts.lines(order, fallbackCurrency)
    Column(modifier) {
        lines.forEachIndexed { index, (code, value) ->
            key(code) {
                val money = Formatters.money(value, code, locale)
                RollingText(text = if (index == 0) stringResource(label, money) else money, value = value, style = style, color = color)
            }
        }
    }
}

/**
 * Text whose digits roll vertically when [value] changes: up when it grows, down when it shrinks,
 * every digit in the same direction like an odometer. Digits use tabular figures so the width
 * doesn't jitter. Screen readers and tests see the whole [text] as one value. Where it is wider than its place (a big
 * font, a narrow phone) it shrinks to fit: a cut-off amount would read as another one.
 */
@Composable
fun RollingText(
    text: String,
    value: Long,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
) {
    // Direction of the change that produced this value; computed once per value (no state writes).
    val last = remember { LongArray(1) { value } }
    val direction = remember(value) {
        val d = if (value >= last[0]) 1 else -1
        last[0] = value
        d
    }
    val textColor = color.takeOrElse { style.color.takeOrElse { LocalContentColor.current } }
    val digitStyle = style.copy(color = textColor, fontFeatureSettings = "tnum")
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val sizeSpec = MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>()

    Row(modifier.clearAndSetSemantics { this.text = AnnotatedString(text) }.shrinkToFitWidth()) {
        // Key slots from the right so units stay in place when the number gets longer.
        text.forEachIndexed { index, char ->
            key(text.length - index) {
                AnimatedContent(
                    targetState = char,
                    transitionSpec = {
                        if (initialState.isDigit() && targetState.isDigit()) {
                            (slideInVertically(spatial) { h -> direction * h } + fadeIn(effects)) togetherWith
                                (slideOutVertically(spatial) { h -> -direction * h } + fadeOut(effects)) using
                                SizeTransform(clip = true) { _, _ -> sizeSpec }
                        } else {
                            // A slot switching between a digit and a separator (e.g. hours "88,5" -> "35,25"):
                            // the old glyph goes at once and the new one fades in. Without a fade both glyphs
                            // showed on top of each other for a few frames; a plain cross-fade still blended them.
                            fadeIn(effects) togetherWith fadeOut(snap()) using
                                SizeTransform(clip = true) { _, _ -> sizeSpec }
                        }
                    },
                    label = "rollingDigit",
                ) { c ->
                    Text(c.toString(), style = digitStyle)
                }
            }
        }
    }
}

private fun Amounts.lines(order: List<String>?, fallbackCurrency: String): List<Pair<String, Long>> =
    (if (order == null) sortedByValue() else inOrder(order).byCurrency.toList()).ifEmpty { listOf(fallbackCurrency to 0L) }

/**
 * Content wider than the place it gets is drawn smaller, whole, instead of being cut off. Content that fits is left as
 * it is.
 */
internal fun Modifier.shrinkToFitWidth(): Modifier = this then ShrinkToFitWidth

private object ShrinkToFitWidth : LayoutModifier {
    private fun scale(natural: Int, room: Int) = if (natural > room && natural > 0) room.toFloat() / natural else 1f

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity))
        val scale = scale(placeable.width, constraints.maxWidth)
        val width = (placeable.width * scale).roundToInt().coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = (placeable.height * scale).roundToInt().coerceIn(constraints.minHeight, constraints.maxHeight)
        return layout(width, height) {
            if (scale == 1f) {
                placeable.placeRelative(0, 0)
            } else {
                placeable.placeWithLayer(0, 0) {
                    scaleX = scale
                    scaleY = scale
                    transformOrigin = TransformOrigin(0f, 0f)
                }
            }
        }
    }

    /** The height asked for before measuring (equally tall tiles in a row) is the shrunk one too. */
    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int): Int = shrunkHeight(measurable, width)
    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int): Int = shrunkHeight(measurable, width)

    private fun shrunkHeight(measurable: IntrinsicMeasurable, width: Int): Int {
        val natural = measurable.maxIntrinsicWidth(Constraints.Infinity)
        return (measurable.maxIntrinsicHeight(natural) * scale(natural, width)).roundToInt()
    }
}

private inline fun Color.takeOrElse(block: () -> Color): Color = if (this != Color.Unspecified) this else block()
