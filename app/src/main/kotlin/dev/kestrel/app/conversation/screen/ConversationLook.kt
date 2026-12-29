package dev.kestrel.app.conversation.screen

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The conversation screen's type scale (spec 22.2.1): one size to read ([text]), one for what Kestrel did and for buttons'
 * company ([quiet]), one for the smallest facts ([small]), and a heading ([title]). The past conversations and the Markdown
 * use the same, so that the owner meets four sizes and two weights in all.
 */
internal object ConversationLook {
    val text: TextStyle @Composable get() = MaterialTheme.typography.bodyLarge.copy(letterSpacing = 0.1.sp, lineHeight = 25.sp)
    val quiet: TextStyle @Composable get() = MaterialTheme.typography.bodyMedium.copy(letterSpacing = 0.1.sp)
    val small: TextStyle @Composable get() = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.2.sp)
    val title: TextStyle @Composable get() = MaterialTheme.typography.titleMedium.copy(letterSpacing = 0.1.sp)

    /** The colour of everything that is not the owner's words, the answer or a button. */
    val muted: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
}

/** An icon of the screen, beside words that say the same, so TalkBack skips it; it grows with the words. */
@Composable
internal fun Glyph(icon: ImageVector, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current, size: TextUnit = 20.sp) =
    Icon(icon, contentDescription = null, modifier.size(with(LocalDensity.current) { size.toDp() }), tint)

/** Kestrel's own line icons, drawn as strokes on a 24 by 24 grid. */
internal object Glyphs {
    val CHECK = stroke("M5,12.5 L10,17.5 L19,7")
    val CROSS = stroke("M7,7 L17,17 M17,7 L7,17")
    val DOUBT = stroke("M12,4 L21,19.5 L3,19.5 Z M12,10 V14 M12,16.8 V17")
    val STOP = stroke("M7,7 H17 V17 H7 Z")
    val PAUSE = stroke("M9,6 V18 M15,6 V18")
    val BUBBLE = stroke("M5,5 H19 V16 H11 L7,19.5 V16 H5 Z")
    val DOWN = stroke("M7,10 L12,15 L17,10")
    val UP = stroke("M7,14 L12,9 L17,14")
    val BACK = stroke("M19,12 H5 M11,6 L5,12 L11,18")
    val SEND = stroke("M12,19 V5 M6,11 L12,5 L18,11")
    val MICROPHONE = stroke("M12,4 A2.5,2.5 0 0 1 14.5,6.5 V11 A2.5,2.5 0 0 1 9.5,11 V6.5 A2.5,2.5 0 0 1 12,4 Z M6.5,11 A5.5,5.5 0 0 0 17.5,11 M12,16.5 V20")
    val BIN = stroke("M5,7 H19 M10,7 V4.5 H14 V7 M7,7 L8,19.5 H16 L17,7 M10.5,10.5 V16 M13.5,10.5 V16")
    val CIRCLE = stroke("M12,5 A7,7 0 1 1 11.99,5 Z")
    val DOT = stroke("M12,5 A7,7 0 1 1 11.99,5 Z M12,11 A1,1 0 1 1 11.99,11 Z")

    fun of(icon: StepIcon): ImageVector = STEPS.getValue(icon)

    private val STEPS = mapOf(
        StepIcon.TOUCH to stroke("M12,8.5 A3.5,3.5 0 1 1 11.99,8.5 Z M12,3.5 A8.5,8.5 0 1 1 11.99,3.5 Z"),
        StepIcon.TYPE to stroke("M6,18.5 L7,14.5 L16,5.5 L19,8.5 L10,17.5 Z M14,7.5 L17,10.5"),
        StepIcon.MOVE to stroke("M12,4 V20 M8,8 L12,4 L16,8 M8,16 L12,20 L16,16"),
        StepIcon.OPEN to stroke("M10,5 H5 V19 H19 V14 M13,5 H19 V11 M19,5 L11,13"),
        StepIcon.LOOK to stroke("M3,12 C6,6.5 18,6.5 21,12 C18,17.5 6,17.5 3,12 Z M12,10 A2,2 0 1 1 11.99,10 Z"),
        StepIcon.WEB to stroke("M12,4 A8,8 0 1 1 11.99,4 Z M4,12 H20 M12,4 C8,8 8,16 12,20 C16,16 16,8 12,4 Z"),
        StepIcon.PHONE to stroke("M8,3.5 H16 V20.5 H8 Z M11,17.5 H13"),
        StepIcon.FILE to stroke("M7,4 H14 L18,8 V20 H7 Z M14,4 V8 H18"),
        StepIcon.TALK to BUBBLE,
        StepIcon.WAIT to stroke("M12,4 A8,8 0 1 1 11.99,4 Z M12,8 V12 L15,14"),
        StepIcon.NOTE to stroke("M6,7 H18 M6,12 H18 M6,17 H13"),
    )

    private fun stroke(path: String): ImageVector = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(addPathNodes(path), stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
        .build()
}
