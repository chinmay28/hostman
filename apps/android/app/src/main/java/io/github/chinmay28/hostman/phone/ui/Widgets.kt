package io.github.chinmay28.hostman.phone.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chinmay28.hostman.core.phone.Badge
import io.github.chinmay28.hostman.core.phone.Display
import io.github.chinmay28.hostman.core.phone.Tone

/** The web's .card: surface, hairline border, 16dp radius, 14dp padding. */
@Composable
fun HmCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalHm.current
    val shape = RoundedCornerShape(Radius)
    Column(
        modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .clip(shape)
            .background(c.surface)
            .border(1.dp, c.border, shape)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(14.dp),
        content = content,
    )
}

@Composable
fun SectionTitle(text: String) {
    Text(
        text.uppercase(),
        color = LocalHm.current.textDim,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.65.sp,
        modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 18.dp, bottom = 10.dp),
    )
}

@Composable
fun Title(text: String, modifier: Modifier = Modifier, mono: Boolean = false) =
    Text(text, modifier = modifier, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, fontFamily = if (mono) Mono else null)

@Composable
fun Sub(text: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE, mono: Boolean = false) =
    Text(text, modifier = modifier, color = LocalHm.current.textDim, fontSize = 13.sp, maxLines = maxLines, overflow = TextOverflow.Ellipsis, fontFamily = if (mono) Mono else null)

@Composable
fun HmBadge(b: Badge) {
    val c = LocalHm.current
    val pulse = if (b.pulse) {
        val t = rememberInfiniteTransition(label = "pulse")
        val a by t.animateFloat(1f, 0.35f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "pulse")
        a
    } else {
        1f
    }
    Row(
        Modifier.clip(RoundedCornerShape(999.dp)).background(c.soft(b.tone)).padding(horizontal = 9.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (b.dot) Box(Modifier.size(7.dp).alpha(pulse).clip(CircleShape).background(c.fg(b.tone)))
        Text(b.text, color = c.fg(b.tone), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
fun Dot(color: Color) = Box(Modifier.size(9.dp).clip(CircleShape).background(color))

/** A labelled bar, amber from 75% and red from 90% as the web's are. */
@Composable
fun Meter(label: String, pct: Double, display: String, modifier: Modifier = Modifier) {
    val c = LocalHm.current
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = c.textDim, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Text(display, color = c.text, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, fontFamily = Mono)
        }
        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(999.dp)).background(c.surface2)) {
            val tone = Display.severity(pct)
            Box(
                Modifier.fillMaxWidth((pct / 100).toFloat().coerceIn(0f, 1f)).height(6.dp).clip(RoundedCornerShape(999.dp))
                    .background(if (tone != null) c.fg(tone) else c.accent),
            )
        }
    }
}

@Composable
fun Banner(text: String, tone: Tone) {
    val c = LocalHm.current
    Text(
        text,
        color = c.fg(tone),
        fontSize = 14.sp,
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp).clip(RoundedCornerShape(12.dp)).background(c.soft(tone)).padding(12.dp),
    )
}

@Composable
fun Detail(label: String, value: String, mono: Boolean = true) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = LocalHm.current.textDim, fontSize = 14.sp)
        Spacer(Modifier.width(12.dp))
        Text(value, fontSize = 14.sp, fontFamily = if (mono) Mono else null, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun Divider() = Box(Modifier.fillMaxWidth().padding(vertical = 10.dp).height(1.dp).background(LocalHm.current.border))

@Composable
fun Actions(content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

@Composable
fun Primary(text: String, enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick, enabled = enabled, shape = RoundedCornerShape(12.dp)) { Text(text) }

@Composable
fun Secondary(text: String, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) =
    OutlinedButton(
        onClick, enabled = enabled, shape = RoundedCornerShape(12.dp),
        colors = if (danger) ButtonDefaults.outlinedButtonColors(contentColor = LocalHm.current.bad) else ButtonDefaults.outlinedButtonColors(),
    ) { Text(text) }

@Composable
fun Empty(message: String, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(message, color = LocalHm.current.textDim, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(16.dp))
            action()
        }
    }
}

/** Monospace text with a Copy button, as the web's .copyable is. */
@Composable
fun Copyable(text: String) {
    val clip = LocalClipboardManager.current
    val c = LocalHm.current
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(12.dp)).background(c.surface2).padding(10.dp)) {
        SelectionContainer { Text(text, fontFamily = Mono, fontSize = 12.5.sp) }
        TextButton(onClick = { clip.setText(AnnotatedString(text)) }, modifier = Modifier.align(Alignment.End)) { Text("Copy") }
    }
}

/** A deployment log, coloured as the web's .log: commands, HostMan's own lines, failures. */
@Composable
fun LogView(log: String, modifier: Modifier = Modifier) {
    val text = buildAnnotatedString {
        for (raw in log.split('\n')) {
            val line = raw.substringAfterLast('\r').replace(Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]"), "")
            val style = when {
                line.startsWith("$ ") -> SpanStyle(color = LogColors.cmd)
                line.startsWith("==> Failed") || line.startsWith("!!") -> SpanStyle(color = LogColors.err)
                line.startsWith("==>") -> SpanStyle(color = LogColors.ok)
                else -> null
            }
            if (style != null) withStyle(style) { append(line) } else append(line)
            append('\n')
        }
    }
    SelectionContainer(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LogColors.bg).padding(12.dp)) {
        Text(text, color = LogColors.text, fontFamily = Mono, fontSize = 12.5.sp, lineHeight = 18.sp)
    }
}

@Composable
fun Confirm(title: String, body: String, confirm: String, danger: Boolean = false, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(onClick = { onDismiss(); onConfirm() }) {
                Text(confirm, color = if (danger) LocalHm.current.bad else MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
