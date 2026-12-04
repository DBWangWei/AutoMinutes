package com.autominutes

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import kotlinx.coroutines.delay

/** Shared tokens. Values mirror the teacher dashboard (server/autominutes/web/style.css). */
object Am {
    val blue = Color(0xFF365EDB); val blueInk = Color(0xFF254DC9); val blueSoft = Color(0xFFE4EBFF); val blueWash = Color(0xFFEEF2FF)
    val ink = Color(0xFF202938); val muted = Color(0xFF687385); val faint = Color(0xFF9AA3B2)
    val line = Color(0xFFE7EBF1); val lineStrong = Color(0xFFCDD5E2); val panel = Color(0xFFF3F5F8)
    val danger = Color(0xFFB83442); val dangerSoft = Color(0xFFFBECEE)
    val ok = Color(0xFF1F7A55); val okSoft = Color(0xFFE5F4EC)
    val warn = Color(0xFF8B5C17); val warnSoft = Color(0xFFFFF4DC)
    val speakers = listOf(Color(0xFF365EDB), Color(0xFF0F7F6A), Color(0xFFB05A12), Color(0xFF8A4FD8))
    val gutter = 20.dp
}

enum class ChipTone { Local, Blue, Live, Fail, Ok, Wait }

@Composable fun StatusChip(text: String, tone: ChipTone, dot: Boolean = true, modifier: Modifier = Modifier) {
    val (fg, bg) = when (tone) {
        ChipTone.Local -> Am.muted to Am.panel
        ChipTone.Blue -> Am.blueInk to Am.blueSoft
        ChipTone.Live, ChipTone.Fail -> Am.danger to Am.dangerSoft
        ChipTone.Ok -> Am.ok to Am.okSoft
        ChipTone.Wait -> Am.warn to Am.warnSoft
    }
    Row(modifier.clip(RoundedCornerShape(50)).background(bg).padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        if (dot) Box(Modifier.size(6.dp).clip(CircleShape).background(fg))
        Text(text, color = fg, fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
}

/** One upload state per recording, shared wording with the dashboard. */
fun Entry.uploadChip(deliveries: List<Entry>): Pair<String, ChipTone> = when {
    isDraft -> "待保存" to ChipTone.Wait
    deletePending -> "等待撤回" to ChipTone.Local
    status == "recording" || status == "paused" -> "录音中" to ChipTone.Live
    deliveries.any { it.error != null && !it.audioVerified } -> "上传失败" to ChipTone.Fail
    deliveries.any { !it.audioVerified } -> {
        val d = deliveries.first { !it.audioVerified }
        val pct = if (d.parts.isEmpty()) 0 else d.receivedParts.size * 100 / d.parts.size
        "上传中 $pct%" to ChipTone.Blue
    }
    deliveries.size > 1 -> "已交到 ${deliveries.size} 个组" to ChipTone.Blue
    deliveries.size == 1 -> "已交到组" to ChipTone.Blue
    else -> "仅手机" to ChipTone.Local
}

@Composable fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(start = Am.gutter, end = Am.gutter, top = 16.dp, bottom = 6.dp),
        fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Am.muted)
}

@Composable fun PageTitle(text: String, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = Am.gutter, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold,
            color = Am.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

@Composable fun Glyph(kind: String, color: Color = Am.ink, size: Dp = 22.dp, description: String? = null) {
    Canvas(Modifier.size(size).then(if (description == null) Modifier else Modifier.semantics { contentDescription = description })) {
        val s = this.size.width / 24f
        fun p(x: Float, y: Float) = Offset(x * s, y * s)
        val st = Stroke(2f * s, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun path(vararg pts: Pair<Float, Float>) = Path().apply { moveTo(pts[0].first * s, pts[0].second * s); pts.drop(1).forEach { lineTo(it.first * s, it.second * s) } }
        when (kind) {
            "search" -> { drawCircle(color, 6.5f * s, p(11f, 11f), style = st); drawLine(color, p(15.8f, 15.8f), p(20f, 20f), 2f * s, StrokeCap.Round) }
            "more" -> listOf(5f, 12f, 19f).forEach { drawCircle(color, 1.8f * s, p(12f, it)) }
            "back" -> drawPath(path(15f to 6f, 9f to 12f, 15f to 18f), color, style = st)
            "next" -> drawPath(path(9f to 6f, 15f to 12f, 9f to 18f), color, style = st)
            "down" -> drawPath(path(6f to 9f, 12f to 15f, 18f to 9f), color, style = st)
            "close" -> { drawLine(color, p(6f, 6f), p(18f, 18f), 2f * s, StrokeCap.Round); drawLine(color, p(18f, 6f), p(6f, 18f), 2f * s, StrokeCap.Round) }
            "plus" -> { drawLine(color, p(12f, 5f), p(12f, 19f), 2.2f * s, StrokeCap.Round); drawLine(color, p(5f, 12f), p(19f, 12f), 2.2f * s, StrokeCap.Round) }
            "download" -> drawPath(path(12f to 4f, 12f to 15f), color, style = st).also { drawPath(path(7f to 10f, 12f to 15f, 17f to 10f), color, style = st); drawLine(color, p(5f, 20f), p(19f, 20f), 2f * s, StrokeCap.Round) }
            "folder" -> drawPath(Path().apply {
                moveTo(3.5f * s, 7.5f * s); lineTo(3.5f * s, 18f * s); quadraticTo(3.5f * s, 19.5f * s, 5f * s, 19.5f * s)
                lineTo(19f * s, 19.5f * s); quadraticTo(20.5f * s, 19.5f * s, 20.5f * s, 18f * s); lineTo(20.5f * s, 9f * s)
                quadraticTo(20.5f * s, 7.5f * s, 19f * s, 7.5f * s); lineTo(12f * s, 7.5f * s); lineTo(10f * s, 5f * s); lineTo(5f * s, 5f * s)
                quadraticTo(3.5f * s, 5f * s, 3.5f * s, 6.5f * s); close() }, color, style = Stroke(1.9f * s, join = StrokeJoin.Round))
            "phone" -> drawRoundRect(color, p(7f, 3f), Size(10f * s, 18f * s), CornerRadius(2f * s), style = st)
            "qr" -> { listOf(4f to 4f, 14f to 4f, 4f to 14f).forEach { (x, y) -> drawRect(color, p(x, y), Size(6f * s, 6f * s), style = Stroke(2f * s)) }
                drawRect(color, p(14f, 14f), Size(2.5f * s, 2.5f * s)); drawRect(color, p(17.5f, 17.5f), Size(2.5f * s, 2.5f * s)) }
            "play" -> drawPath(Path().apply { moveTo(8f * s, 5f * s); lineTo(19f * s, 12f * s); lineTo(8f * s, 19f * s); close() }, color)
            "pause" -> { drawRoundRect(color, p(6.5f, 5f), Size(4f * s, 14f * s), CornerRadius(1f * s)); drawRoundRect(color, p(13.5f, 5f), Size(4f * s, 14f * s), CornerRadius(1f * s)) }
            "stop" -> drawRoundRect(color, p(6f, 6f), Size(12f * s, 12f * s), CornerRadius(2f * s))
            "alert" -> { drawCircle(color, 9f * s, p(12f, 12f), style = st); drawLine(color, p(12f, 7.5f), p(12f, 13f), 2f * s, StrokeCap.Round); drawCircle(color, 1.2f * s, p(12f, 16.5f)) }
            "dot" -> { drawCircle(color, 9f * s, p(12f, 12f), style = st); drawCircle(color, 3.5f * s, p(12f, 12f)) }
        }
    }
}

@Composable fun IconTile(kind: String, active: Boolean = true, size: Dp = 36.dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(10.dp)).background(if (active) Am.blueSoft else Am.panel),
        contentAlignment = Alignment.Center) { Glyph(kind, if (active) Am.blueInk else Am.muted, 18.dp) }
}

/** Compact player shared with the dashboard: round play key, thin track, position / duration. */
@Composable fun PlayerBar(entry: Entry, audio: AudioPlayer, tasks: UiTasks, seekRequest: Long? = null, onSeekHandled: () -> Unit = {}) {
    var state by remember(entry.id) { mutableStateOf(PlaybackState()) }
    var drag by remember(entry.id) { mutableStateOf<Float?>(null) }
    LaunchedEffect(entry.id) { while (true) { state = audio.snapshot(); delay(200) } }
    LaunchedEffect(seekRequest) { if (seekRequest != null) { tasks.run { audio.play(entry, seekRequest) }; onSeekHandled() } }
    val duration = (state.durationMs.takeIf { it > 0 } ?: entry.durationMs).coerceAtLeast(1)
    val position = drag?.let { (it * duration).toLong() } ?: state.positionMs.coerceIn(0, duration)
    val fraction = (position.toFloat() / duration).coerceIn(0f, 1f)
    val enabled = !entry.localAudioRemoved
    fun seekTo(f: Float) { val ms = (f.coerceIn(0f, 1f) * duration).toLong(); tasks.run { audio.play(entry, ms) } }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Am.panel).padding(start = 6.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(48.dp).clip(CircleShape).clickable(enabled = enabled && !state.preparing, role = Role.Button,
            onClickLabel = if (state.playing) "暂停" else "播放") {
            tasks.run { when { state.playing -> audio.pause(); state.durationMs > 0 && state.positionMs < state.durationMs -> audio.resume(); else -> audio.play(entry) } }
        }, contentAlignment = Alignment.Center) {
            Box(Modifier.size(36.dp).clip(CircleShape).background(if (enabled) Am.blue else Am.lineStrong), contentAlignment = Alignment.Center) {
                Glyph(if (state.playing) "pause" else "play", Color.White, 16.dp, if (state.playing) "暂停" else "播放")
            }
        }
        BoxWithConstraints(Modifier.weight(1f).height(32.dp)
            .semantics {
                contentDescription = "播放进度"
                stateDescription = "${formatTime(position)}，共 ${formatTime(duration)}"
                progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                setProgress { seekTo(it); true }
            }
            .pointerInput(entry.id, enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { seekTo(it.x / size.width) }
            }
            .pointerInput(entry.id, enabled) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { drag = (it.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = { drag?.let(::seekTo); drag = null },
                    onDragCancel = { drag = null }
                ) { change, _ -> drag = (change.position.x / size.width).coerceIn(0f, 1f) }
            }, contentAlignment = Alignment.CenterStart) {
            val w = maxWidth
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Am.lineStrong))
            Box(Modifier.width(w * fraction).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Am.blue))
            Box(Modifier.offset(x = (w * fraction - 6.dp).coerceAtLeast(0.dp)).size(12.dp).clip(CircleShape).background(Am.blue)
                .border(2.dp, Color.White, CircleShape))
        }
        Text("${formatTime(position)} / ${formatTime(duration)}", fontSize = 12.sp, color = Am.muted,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
    }
}

/** Speaker labels like "说话人 2" map to a stable hue; unknown labels fall back by hash. */
fun speakerColor(label: String?): Color {
    if (label == null) return Am.muted
    val n = Regex("(\\d+)").find(label)?.value?.toIntOrNull()
    val i = if (n != null) (n - 1).mod(Am.speakers.size) else label.hashCode().mod(Am.speakers.size)
    return Am.speakers[i]
}

@Composable fun TranscriptTurn(speaker: String?, startMs: Long, text: String, muted: Boolean = false, onTime: (() -> Unit)? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.then(if (onTime != null) Modifier.clickable(onClickLabel = "从这里播放", onClick = onTime) else Modifier),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (speaker != null) Text(speaker, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = speakerColor(speaker))
            Text(formatTime(startMs), fontSize = 13.sp, color = Am.muted,
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"))
        }
        Text(text, fontSize = 16.sp, lineHeight = 27.sp, color = if (muted) Am.muted else Am.ink)
    }
}

@Composable fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
                              color: Color = Am.blue, leading: (@Composable () -> Unit)? = null) {
    Button(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth().heightIn(min = 48.dp),
        shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = Color.White),
        contentPadding = PaddingValues(horizontal = 16.dp)) {
        if (leading != null) { leading(); Spacer(Modifier.width(8.dp)) }
        Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
                                leading: (@Composable () -> Unit)? = null) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(12.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Am.lineStrong),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Am.ink)) {
        if (leading != null) { leading(); Spacer(Modifier.width(8.dp)) }
        Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Bottom area that stays above the navigation bar, separated by a hairline. */
@Composable fun Dock(divider: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Color.White)) {
        if (divider) HorizontalDivider(color = Am.line)
        Column(Modifier.padding(horizontal = Am.gutter, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable fun Banner(text: String, action: String?, warn: Boolean = true, onClick: () -> Unit = {}) {
    Row(Modifier.padding(horizontal = Am.gutter, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp))
        .background(if (warn) Am.warnSoft else Am.blueSoft).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val c = if (warn) Am.warn else Am.blueInk
        Glyph("alert", c, 16.dp)
        Text(text, Modifier.weight(1f), fontSize = 13.sp, color = c)
        if (action != null) Text(action, fontSize = 13.sp, color = c, fontWeight = FontWeight.SemiBold)
    }
}

fun shortDate(iso: String): String = runCatching {
    val t = java.time.OffsetDateTime.parse(iso).atZoneSameInstant(java.time.ZoneId.systemDefault())
    "${t.monthValue}月${t.dayOfMonth}日 %02d:%02d".format(t.hour, t.minute)
}.getOrElse { runCatching { val t = java.time.Instant.parse(iso).atZone(java.time.ZoneId.systemDefault()); "${t.monthValue}月${t.dayOfMonth}日 %02d:%02d".format(t.hour, t.minute) }.getOrDefault(iso.take(16)) }

fun clockTime(iso: String): String = runCatching {
    val t = java.time.Instant.parse(iso).atZone(java.time.ZoneId.systemDefault()); "%02d:%02d".format(t.hour, t.minute)
}.getOrDefault(iso.drop(11).take(5))

fun dayLabel(iso: String): String = runCatching {
    val d = java.time.Instant.parse(iso).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    val today = java.time.LocalDate.now()
    when (d) { today -> "今天"; today.minusDays(1) -> "昨天"; else -> if (d.year == today.year) "${d.monthValue}月${d.dayOfMonth}日" else "${d.year}年${d.monthValue}月${d.dayOfMonth}日" }
}.getOrDefault(iso.take(10))

/** Auto titles like "录音 2026-12-02 16:35" repeat the metadata row; show the time only. */
fun displayTitle(title: String): String = title.replace(Regex("^(录音|Recording) \\d{4}-\\d{2}-\\d{2} "), "录音 ")

fun isAutoTitle(title: String): Boolean = Regex("^(录音|Recording) \\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}$").matches(title)
