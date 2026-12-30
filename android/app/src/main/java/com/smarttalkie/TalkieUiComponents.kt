package com.smarttalkie

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun TalkieTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = if (dark) darkColorScheme(
        primary = Color(0xFF48D39B), onPrimary = Color(0xFF073B29),
        background = Color(0xFF0E1A17), onBackground = Color(0xFFEFF8F2),
        surface = Color(0xFF192A25), onSurface = Color(0xFFEFF8F2),
        surfaceVariant = Color(0xFF20382F), onSurfaceVariant = Color(0xFFA1B6AE),
        outlineVariant = Color(0xFF2A4038), error = Color(0xFFFF8681),
        secondaryContainer = Color(0xFF183F32), onSecondaryContainer = Color(0xFF81EABC)
    ) else lightColorScheme(
        primary = Color(0xFF13845E), onPrimary = Color.White,
        background = Color(0xFFF7FAF8), onBackground = Color(0xFF182F27),
        surface = Color.White, onSurface = Color(0xFF182F27),
        surfaceVariant = Color(0xFFEEF4F0), onSurfaceVariant = Color(0xFF61736C),
        outlineVariant = Color(0xFFE2EBE6), error = Color(0xFFC43F3B),
        secondaryContainer = Color(0xFFD9F4E7), onSecondaryContainer = Color(0xFF096848)
    )
    MaterialTheme(colorScheme = scheme, content = content)
}

/** Compact portrait phones use a bottom sheet; rotated phones and tablets use a centered panel. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun TalkieSheet(title: String, onDismiss: () -> Unit, onBack: (() -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val config = LocalConfiguration.current
    val centered = config.screenWidthDp > config.screenHeightDp || config.smallestScreenWidthDp >= 600
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = if (centered) Alignment.Center else Alignment.BottomCenter) {
            // The backdrop is a separate sibling so a tap inside the panel never dismisses it.
            Box(Modifier.fillMaxSize().clickable(onClick = onDismiss).clearAndSetSemantics { })
            Surface(shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp,
                bottomStart = if (centered) 28.dp else 0.dp, bottomEnd = if (centered) 28.dp else 0.dp),
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier.widthIn(max = if (centered) 460.dp else 600.dp).fillMaxWidth(if (centered) .88f else 1f)
                    .heightIn(max = (config.screenHeightDp * .9f).dp).semantics { testTagsAsResourceId = true; paneTitle = title }) {
                Column(Modifier.padding(horizontal = 22.dp).imePadding()) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (onBack != null) IconButton(onClick = onBack) { TalkieIcon("back") }
                        Text(title, Modifier.weight(1f).semantics { heading() }, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                        IconButton(onClick = onDismiss, modifier = Modifier.testTag("sheet_close")) { TalkieIcon("close", description = "关闭") }
                    }
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
                    footer?.invoke()
                }
            }
        }
    }
}

@Composable
internal fun UiBlock(content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp), content = content)
    }
}

@Composable
internal fun UiLine(label: String, value: String, onClick: (() -> Unit)? = null, tag: String? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 58.dp)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .then(if (tag != null) Modifier.testTag(tag) else Modifier).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, fontSize = 16.sp)
        Text(value, Modifier.weight(1f), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.End)
        if (onClick != null) TalkieIcon("next", modifier = Modifier.size(18.dp))
    }
}

/** Drawn locally to avoid an icon dependency and to match the prototype's fine strokes. */
@Composable
internal fun TalkieIcon(kind: String, modifier: Modifier = Modifier.size(24.dp),
    color: Color = MaterialTheme.colorScheme.onSurface, description: String? = null) {
    Canvas(modifier.then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)) {
        val scale = size.minDimension / 24f
        fun p(x: Float, y: Float) = Offset(x * scale, y * scale)
        val stroke = 1.8f * scale
        fun line(x: Float, y: Float, xx: Float, yy: Float) = drawLine(color, p(x,y), p(xx,yy), stroke, StrokeCap.Round)
        fun circle(x: Float, y: Float, r: Float) = drawCircle(color, r * scale, p(x,y), style = Stroke(stroke))
        when (kind) {
            "mic", "micSolid", "micOff" -> {
                if (kind == "micSolid") drawRoundRect(color, p(8f,2f), Size(8 * scale, 13 * scale), CornerRadius(4 * scale))
                else drawRoundRect(color, p(8f,2f), Size(8 * scale, 13 * scale), CornerRadius(4 * scale), style = Stroke(stroke))
                drawArc(color, 0f, 180f, false, p(5f,5f), Size(14 * scale, 14 * scale), style = Stroke(stroke, cap = StrokeCap.Round))
                line(12f,19f,12f,23f); line(8f,23f,16f,23f)
                if (kind == "micOff") line(2f,2f,22f,22f)
            }
            "wave" -> listOf(8f,14f,22f,12f,18f).forEachIndexed { i, h -> line(4f+i*4,12-h/2,4f+i*4,12+h/2) }
            "gear" -> {
                circle(12f,12f,7f); circle(12f,12f,2.7f)
                repeat(8) { i ->
                    val angle = i * Math.PI / 4
                    val x = kotlin.math.cos(angle).toFloat(); val y = kotlin.math.sin(angle).toFloat()
                    line(12+x*7,12+y*7,12+x*10,12+y*10)
                }
            }
            "headphones" -> {
                drawArc(color, 180f, 180f, false, p(3f,3f), Size(18*scale,18*scale), style = Stroke(stroke))
                drawRoundRect(color,p(3f,12f),Size(4*scale,8*scale),CornerRadius(2*scale),style=Stroke(stroke))
                drawRoundRect(color,p(17f,12f),Size(4*scale,8*scale),CornerRadius(2*scale),style=Stroke(stroke))
            }
            "float" -> {
                drawRoundRect(color,p(2f,3f),Size(18*scale,16*scale),CornerRadius(3*scale),style=Stroke(stroke))
                circle(17f,17f,5f); line(6f,7f,10f,11f); line(6f,7f,10f,7f); line(10f,7f,10f,11f)
            }
            "speaker" -> {
                val path=Path().apply { moveTo(3*scale,9*scale); lineTo(7*scale,9*scale); lineTo(12*scale,5*scale); lineTo(12*scale,19*scale); lineTo(7*scale,15*scale); lineTo(3*scale,15*scale); close() }
                drawPath(path,color,style=Stroke(stroke)); drawArc(color,-50f,100f,false,p(11f,4f),Size(11*scale,16*scale),style=Stroke(stroke))
            }
            "user" -> { circle(12f,7f,4f); drawArc(color,180f,180f,false,p(4f,14f),Size(16*scale,14*scale),style=Stroke(stroke)) }
            "lock" -> {
                drawRoundRect(color,p(5f,10f),Size(14*scale,12*scale),CornerRadius(2*scale),style=Stroke(stroke))
                drawArc(color,180f,180f,false,p(8f,2f),Size(8*scale,16*scale),style=Stroke(stroke)); line(12f,15f,12f,18f)
            }
            "eye", "eyeOff" -> { drawOval(color,p(2f,6f),Size(20*scale,12*scale),style=Stroke(stroke)); circle(12f,12f,3f); if(kind=="eyeOff")line(3f,3f,21f,21f) }
            "back" -> { line(15f,5f,8f,12f); line(8f,12f,15f,19f) }
            "next" -> { line(9f,5f,16f,12f); line(16f,12f,9f,19f) }
            "close" -> { line(5f,5f,19f,19f); line(5f,19f,19f,5f) }
            "offline" -> { drawArc(color,220f,100f,false,p(1f,4f),Size(22*scale,20*scale),style=Stroke(stroke)); circle(12f,19f,.5f); line(3f,3f,21f,21f) }
            else -> { drawArc(color,-60f,300f,false,p(3f,3f),Size(18*scale,18*scale),style=Stroke(stroke)); line(20f,3f,20f,8f); line(20f,8f,15f,8f) }
        }
    }
}
