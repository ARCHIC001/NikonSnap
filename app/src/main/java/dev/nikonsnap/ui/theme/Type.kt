package dev.nikonsnap.ui.theme

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.nikonsnap.R

/**
 * Clean humanist Open Sans typography for general UI labels, telemetry,
 * cards, filenames, and metadata; paired with curated LG1056 camera
 * hardware engravings and SystemSans CJK fallback.
 */
val OpenSansFontFamily = FontFamily(
    Font(R.font.open_sans_regular, FontWeight.Normal),
    Font(R.font.open_sans_semibold, FontWeight.Medium),
    Font(R.font.open_sans_semibold, FontWeight.SemiBold),
    Font(R.font.open_sans_bold, FontWeight.Bold),
)

/**
 * Leica LG1056 geometric camera-engraving typeface reserved selectively for
 * the brand wordmark, connected camera body model, dial stops, transfer
 * top-LCD speed, and subtle format/slot/frame micro-stamps (~10–15%).
 */
val Lg1056FontFamily = FontFamily(
    Font(R.font.lg1056_regular, FontWeight.Normal),
    Font(R.font.lg1056_regular, FontWeight.Medium),
    Font(R.font.lg1056_regular, FontWeight.SemiBold),
    Font(R.font.lg1056_regular, FontWeight.Bold),
)

val SystemSansFontFamily = FontFamily.SansSerif

@Immutable
data class NikonsnapTypeTokens(
    val displayHero: TextStyle,
    val wordmark: TextStyle,
    val telemetryHero: TextStyle,
    val telemetryLarge: TextStyle,
    val telemetryMedium: TextStyle,
    val telemetrySmall: TextStyle,
    val microStamp: TextStyle,
    val badge: TextStyle,
    val pageTitle: TextStyle,
    val sectionTitle: TextStyle,
    val rowTitle: TextStyle,
    val body: TextStyle,
    val caption: TextStyle,
    val ctaLabel: TextStyle,
)

val NikonsnapType = NikonsnapTypeTokens(
    displayHero = TextStyle(
        fontFamily = OpenSansFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 31.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.5).sp,
    ),
    wordmark = TextStyle(
        fontFamily = Lg1056FontFamily,
        fontSize = 20.sp,
        lineHeight = 25.sp,
        letterSpacing = 0.6.sp,
    ),
    telemetryHero = TextStyle(
        fontFamily = OpenSansFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 48.sp,
        lineHeight = 52.sp,
        letterSpacing = (-1.0).sp,
        fontFeatureSettings = "tnum",
    ),
    telemetryLarge = TextStyle(
        fontFamily = OpenSansFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 30.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.3).sp,
        fontFeatureSettings = "tnum",
    ),
    telemetryMedium = TextStyle(
        fontFamily = OpenSansFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 24.sp,
        fontFeatureSettings = "tnum",
    ),
    telemetrySmall = TextStyle(
        fontFamily = OpenSansFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 13.5.sp,
        lineHeight = 18.sp,
        fontFeatureSettings = "tnum",
    ),
    microStamp = TextStyle(
        fontFamily = Lg1056FontFamily,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        letterSpacing = 0.85.sp,
        fontFeatureSettings = "tnum",
    ),
    badge = TextStyle(
        fontFamily = OpenSansFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.35.sp,
        fontFeatureSettings = "tnum",
    ),
    pageTitle = TextStyle(
        fontFamily = OpenSansFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.4).sp,
    ),
    sectionTitle = TextStyle(
        fontFamily = OpenSansFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 22.sp,
    ),
    rowTitle = TextStyle(
        fontFamily = OpenSansFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 15.5.sp,
        lineHeight = 21.sp,
    ),
    body = TextStyle(
        fontFamily = OpenSansFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 14.5.sp,
        lineHeight = 21.sp,
    ),
    caption = TextStyle(
        fontFamily = OpenSansFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.5.sp,
        lineHeight = 18.sp,
    ),
    ctaLabel = TextStyle(
        fontFamily = OpenSansFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.5.sp,
        lineHeight = 20.sp,
    ),
)

val MaterialTypography = Typography(
    headlineLarge = NikonsnapType.displayHero,
    headlineMedium = NikonsnapType.pageTitle,
    headlineSmall = NikonsnapType.pageTitle,
    titleLarge = NikonsnapType.sectionTitle,
    titleMedium = NikonsnapType.sectionTitle,
    titleSmall = NikonsnapType.rowTitle,
    bodyLarge = NikonsnapType.rowTitle,
    bodyMedium = NikonsnapType.body,
    bodySmall = NikonsnapType.caption,
    labelLarge = NikonsnapType.ctaLabel,
    labelMedium = NikonsnapType.caption,
    labelSmall = NikonsnapType.microStamp,
)

private val LATIN_FONT_SYMBOLS = setOf('·', '•', '×', '—', '–', '°', '±', '→', '←')

internal fun isLatinFontGlyph(ch: Char): Boolean =
    ch in '\u0021'..'\u007E' || ch in LATIN_FONT_SYMBOLS

/**
 * Splits [text] into `(segment, isLatinRun)` pairs so Latin/numerals/technical
 * symbols render cleanly in Open Sans (or LG1056 when `cameraAccent = true`)
 * while CJK characters stay in SystemSans.
 */
internal fun splitMixedFontRuns(text: String): List<Pair<String, Boolean>> {
    if (text.isEmpty()) return emptyList()
    val result = ArrayList<Pair<String, Boolean>>()
    val sb = StringBuilder()
    var currentLatin: Boolean? = null

    for (i in text.indices) {
        val ch = text[i]
        val isLatin = if (ch == ' ') {
            val nextNonSpace = text.drop(i + 1).firstOrNull { it != ' ' }
            if (currentLatin == true && nextNonSpace != null && isLatinFontGlyph(nextNonSpace)) {
                true
            } else {
                currentLatin ?: false
            }
        } else {
            isLatinFontGlyph(ch)
        }

        if (currentLatin != null && currentLatin != isLatin && sb.isNotEmpty()) {
            result.add(sb.toString() to currentLatin)
            sb.clear()
        }
        currentLatin = isLatin
        sb.append(ch)
    }
    if (sb.isNotEmpty() && currentLatin != null) {
        result.add(sb.toString() to currentLatin)
    }
    return result
}

fun buildMixedAnnotatedString(
    text: String,
    cameraAccent: Boolean = false,
): AnnotatedString {
    val runs = splitMixedFontRuns(text)
    val latinFamily = if (cameraAccent) Lg1056FontFamily else OpenSansFontFamily
    return buildAnnotatedString {
        for ((segment, isLatin) in runs) {
            if (isLatin) {
                pushStyle(
                    SpanStyle(
                        fontFamily = latinFamily,
                        letterSpacing = if (cameraAccent) 0.35.sp else TextUnit.Unspecified,
                    )
                )
                append(segment)
                pop()
            } else {
                pushStyle(SpanStyle(fontFamily = SystemSansFontFamily))
                append(segment)
                pop()
            }
        }
    }
}

/**
 * Renders mixed CJK + Latin/digit text with intentional font pairing:
 * numerals/Latin/technical symbols in Open Sans by default (or LG1056 when
 * [cameraAccent] is enabled for curated camera-engraving moments), and CJK
 * in SystemSans.
 */
@Composable
fun MixedText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    style: TextStyle = LocalTextStyle.current,
    cameraAccent: Boolean = false,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    textAlign: TextAlign? = null,
) {
    val annotated = remember(text, cameraAccent) { buildMixedAnnotatedString(text, cameraAccent) }
    androidx.compose.material3.Text(
        text = annotated,
        modifier = modifier,
        color = color,
        style = style,
        maxLines = maxLines,
        overflow = overflow,
        textAlign = textAlign,
    )
}
