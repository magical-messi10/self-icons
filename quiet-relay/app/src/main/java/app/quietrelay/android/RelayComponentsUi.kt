package app.quietrelay.android

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.quietrelay.android.core.*

internal val Blue = Color(0xFF007AFF)
internal val AppleGreen = Color(0xFF34C759)
internal val AppleOrange = Color(0xFFFF9500)
internal val AppleIndigo = Color(0xFF5856D6)
internal val AppleRed = Color(0xFFFF3B30)
internal val AppleTeal = Color(0xFF30B0C7)

internal val palette @Composable get() = MaterialTheme.colorScheme
internal val ink @Composable get() = palette.onSurface
internal val muted @Composable get() = palette.onSurfaceVariant
internal val accent @Composable get() = palette.primary
internal val curve = RoundedCornerShape(16.dp)

internal enum class Mark(val data: String, val badgeTone: Color) {
    SEND("M3 9.5 21 3l-6.5 18-3.3-8.2L3 9.5Zm8.2 3.3L21 3", AppleGreen),
    TIME("M12 3 C16.97 3 21 7.03 21 12 C21 16.97 16.97 21 12 21 C7.03 21 3 16.97 3 12 C3 7.03 7.03 3 12 3 Z M12 7.5 V12 L15.2 14", AppleOrange),
    GRID("M5 3h4q1 0 1 1v5q0 1-1 1H4q-1 0-1-1V5q0-2 2-2ZM15 3h4q2 0 2 2v4q0 1-1 1h-5q-1 0-1-1V4q0-1 1-1ZM4 14h5q1 0 1 1v5q0 1-1 1H5q-2 0-2-2v-4q0-1 1-1ZM15 14h5q1 0 1 1v4q0 2-2 2h-4q-1 0-1-1v-5q0-1 1-1Z", Blue),
    HOME("M3.5 10.5 10.8 4.2q1.2-1 2.4 0L20.5 10.5V19q0 1.8-1.8 1.8H14.5v-5.5h-5v5.5H5.3Q3.5 20.8 3.5 19Z", Blue),
    FILTER("M4 5h16l-6.2 7.5v5.3l-3.6 1.8v-7.1L4 5Z", AppleIndigo),
    DEVICES("M11 19H5q-2 0-2-2V5q0-2 2-2h7q2 0 2 2v2M8 16h1M15 10h5q1 0 1 1v9q0 1-1 1h-5q-1 0-1-1v-9q0-1 1-1ZM17 18h1", Blue),
    CHEV("M9 6l6 6-6 6", Blue),
    SEARCH("M10.5 4 C14.09 4 17 6.91 17 10.5 C17 14.09 14.09 17 10.5 17 C6.91 17 4 14.09 4 10.5 C4 6.91 6.91 4 10.5 4 Z M15.3 15.3 L20 20", Blue),
    PLUS("M12 4.5v15M4.5 12h15", Blue),
    CHECK("M5 12.5l4.8 4.8L19.5 7.5", Blue),
    X("M6.5 6.5l11 11M17.5 6.5l-11 11", Blue),
    KEY("M8 11 C10.21 11 12 12.79 12 15 C12 17.21 10.21 19 8 19 C5.79 19 4 17.21 4 15 C4 12.79 5.79 11 8 11 Z M10.8 12.2 L19.5 3.5 M16.5 6.5 L19 9 M14 9 L16.5 11.5", AppleIndigo),
    LOCK("M6 10.5h12q2 0 2 2v6.5q0 2-2 2H6q-2 0-2-2v-6.5q0-2 2-2ZM7.5 10.5V8a4.5 4.5 0 0 1 9 0v2.5M12 14.2v2.8", AppleIndigo),
    SHIELD("M12 2.5 3.8 6v5.2q0 6.5 8.2 10.3 8.2-3.8 8.2-10.3V6ZM8.5 12l2.7 2.8 4.8-5.3", AppleGreen),
    COPY("M9 9h10.5v11.5H9ZM6 15.5H4V4h10.5v2", Blue),
    BELL("M5 16.5q1.8-1.8 1.8-6.3a5.2 5.2 0 0 1 10.4 0q0 4.5 1.8 6.3ZM10 19.5q2 2.5 4 0", AppleRed),
    BLOCK("M12 3 C16.97 3 21 7.03 21 12 C21 16.97 16.97 21 12 21 C7.03 21 3 16.97 3 12 C3 7.03 7.03 3 12 3 Z M5.8 5.8 L18.2 18.2", AppleRed),
    HASH("M9.8 4 6.2 20M17.8 4l-3.6 16M4.5 9.2h16M3.5 14.8h16", AppleTeal),
    DOWN("M6.5 9l5.5 5.5 5.5-5.5", Blue),
    BRAND("M6 14a6 6 0 0 1 6-6M6 18a10 10 0 0 0 10-10M12 18A10 10 0 0 0 18 6", Blue)
}

@Composable internal fun Symbol(mark: Mark, size: Int = 20, tint: Color = accent, fill: Boolean = false) {
    val path = remember(mark) { PathParser().parsePathString(mark.data).toPath() }
    Canvas(Modifier.size(size.dp)) {
        scale(this.size.width / 24f, pivot = Offset.Zero) {
            if (fill) drawPath(path, tint)
            drawPath(path, tint, style = Stroke(1.9f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable internal fun Tile(mark: Mark, tone: Color = mark.badgeTone) {
    Box(
        Modifier.size(30.dp).background(tone, RoundedCornerShape(8.dp)),
        Alignment.Center
    ) {
        Symbol(mark, size = 18, tint = Color.White)
    }
}

@Composable internal fun Artwork(target: RelayTarget?, modifier: Modifier) {
    Image(painterResource(if (target == RelayTarget.PHONE) R.drawable.relay_phone else R.drawable.relay_watch),
        null, modifier.aspectRatio(200f / 240f))
}

@Composable internal fun Modifier.tactilePress(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
    pressedScale: Float = 0.97f
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (enabled && pressed) pressedScale else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 750f),
        label = "PressScale"
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

@Composable internal fun Switcher(title: String, value: Boolean, enabled: Boolean = true, set: (Boolean) -> Unit) {
    val haptic = LocalHapticFeedback.current
    val position by animateDpAsState(
        targetValue = if (value) 20.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = 540f),
        label = "SwitchPos"
    )
    val track by animateColorAsState(
        targetValue = when {
            !enabled && value -> palette.secondary.copy(alpha = 0.45f)
            !enabled -> palette.surfaceVariant.copy(alpha = 0.6f)
            value -> palette.secondary
            else -> palette.surfaceVariant
        },
        animationSpec = tween(180),
        label = "SwitchTrack"
    )
    Box(
        Modifier.size(52.dp, 40.dp).toggleable(value, enabled = enabled, role = Role.Switch) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            set(it)
        }.semantics { contentDescription = title },
        Alignment.Center
    ) {
        Box(Modifier.size(50.dp, 30.dp).clip(CircleShape).background(track).padding(2.dp)) {
            Box(
                Modifier.offset { androidx.compose.ui.unit.IntOffset(position.roundToPx(), 0) }
                    .size(26.dp)
                    .shadow(2.dp, CircleShape, clip = false)
                    .background(Color.White, CircleShape)
            )
        }
    }
}

@Composable internal fun Note(text: String, modifier: Modifier = Modifier, color: Color = muted) {
    Text(text, modifier, color, fontSize = 13.sp, lineHeight = 18.sp)
}

@Composable internal fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val dark = isSystemInDarkTheme()
    val shape = curve
    Column(
        modifier.fillMaxWidth()
            .animateContentSize(spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 440f))
            .clip(shape)
            .background(palette.surface)
            .then(if (dark) Modifier.border(0.5.dp, palette.outlineVariant, shape) else Modifier),
        content = content
    )
}

@Composable internal fun Rule(inset: Int = 60) {
    HorizontalDivider(
        Modifier.padding(start = inset.dp, end = 16.dp),
        thickness = 0.5.dp,
        color = palette.outlineVariant
    )
}

@Composable internal fun Heading(text: String, major: Boolean = false, end: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth()
            .padding(
                start = if (major) 2.dp else 12.dp,
                end = 4.dp,
                top = if (major) 14.dp else 18.dp,
                bottom = if (major) 10.dp else 7.dp
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text,
            Modifier.weight(1f).semantics { heading() },
            color = if (major) ink else muted,
            fontSize = if (major) 32.sp else 13.5.sp,
            lineHeight = if (major) 38.sp else 18.sp,
            letterSpacing = if (major) (-0.8).sp else 0.sp,
            fontWeight = if (major) FontWeight.Bold else FontWeight.SemiBold
        )
        end()
    }
}

@Composable internal fun Line(
    title: String, detail: String = "", mark: Mark? = null, value: String = "",
    onClick: (() -> Unit)? = null, icon: (@Composable () -> Unit)? = null,
    success: Boolean = false, end: (@Composable () -> Unit)? = null
) {
    val interaction = remember { MutableInteractionSource() }
    val click = if (onClick == null) Modifier else Modifier
        .tactilePress(interaction, pressedScale = 0.985f)
        .clickable(interactionSource = interaction, indication = LocalIndication.current, role = Role.Button, onClick = onClick)
    Row(
        Modifier.fillMaxWidth().then(click).heightIn(min = 54.dp).padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (icon != null) icon() else if (mark != null) Tile(mark)
        Column(Modifier.weight(1f)) {
            Text(title, color = ink, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 21.sp,
                overflow = TextOverflow.Ellipsis, maxLines = 2)
            if (detail.isNotBlank()) {
                Spacer(Modifier.height(1.dp))
                Note(detail, color = if (success) palette.secondary else muted)
            }
        }
        if (value.isNotBlank()) Note(value, Modifier.widthIn(max = 128.dp))
        if (end != null) end() else if (onClick != null) Symbol(Mark.CHEV, 15, muted.copy(alpha = 0.7f))
    }
}

@Composable internal fun Toggle(title: String, sub: String, checked: Boolean, mark: Mark? = null,
    enabled: Boolean = true, change: (Boolean) -> Unit) {
    val haptic = LocalHapticFeedback.current
    Line(title, sub, mark, onClick = if (enabled) ({
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        change(!checked)
    }) else null, end = { Switcher(title, checked, enabled, change) })
}

@Composable internal fun Option(label: String, active: Boolean, sub: String = "", action: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    Line(label, sub, onClick = {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        action()
    }, end = { Tick(active) })
}

@Composable internal fun Tick(active: Boolean) {
    val bg by animateColorAsState(if (active) accent else Color.Transparent, tween(160), label = "TickBg")
    val border by animateColorAsState(if (active) accent else palette.outline, tween(160), label = "TickBorder")
    Box(
        Modifier.size(22.dp).semantics { selected = active }
            .clip(CircleShape)
            .background(bg)
            .border(1.5.dp, border, CircleShape),
        Alignment.Center
    ) {
        if (active) Symbol(Mark.CHECK, 14, Color.White)
    }
}

@Composable internal fun Primary(label: String, enabled: Boolean = true, compact: Boolean = false,
    send: Boolean = false, click: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    Button(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            click()
        },
        enabled = enabled,
        interactionSource = interaction,
        colors = ButtonDefaults.buttonColors(
            containerColor = accent,
            contentColor = Color.White,
            disabledContainerColor = palette.surfaceVariant,
            disabledContentColor = muted
        ),
        shape = if (compact) CircleShape else RoundedCornerShape(14.dp),
        modifier = Modifier.tactilePress(interaction, enabled = enabled, pressedScale = 0.96f)
            .then(if (compact) Modifier.heightIn(min = 40.dp) else Modifier.fillMaxWidth().heightIn(min = 50.dp)),
        contentPadding = PaddingValues(horizontal = if (compact) 18.dp else 20.dp, vertical = if (compact) 9.dp else 12.dp)
    ) {
        if (send) { Symbol(Mark.SEND, 17, Color.White); Spacer(Modifier.width(7.dp)) }
        Text(label, fontWeight = FontWeight.SemiBold, fontSize = if (compact) 14.5.sp else 15.5.sp)
    }
}

@Composable internal fun <T> Segmented(
    items: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val dark = isSystemInDarkTheme()
    val index = items.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val thumbBg = if (dark) Color(0xFF636366) else Color.White
    BoxWithConstraints(
        modifier.fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(palette.surfaceVariant)
            .padding(3.dp)
    ) {
        val count = items.size.coerceAtLeast(1)
        val width = maxWidth / count
        val offset by animateDpAsState(
            targetValue = width * index,
            animationSpec = spring(dampingRatio = 0.86f, stiffness = 520f),
            label = "SegmentedOffset"
        )
        Box(
            Modifier.offset(x = offset)
                .width(width)
                .fillMaxHeight()
                .then(if (dark) Modifier else Modifier.shadow(2.dp, RoundedCornerShape(8.dp), clip = false))
                .clip(RoundedCornerShape(8.dp))
                .background(thumbBg)
        )
        Row(Modifier.fillMaxSize()) {
            items.forEach { (value, label) ->
                val active = value == selected
                Box(
                    Modifier.weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            if (!active) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(value)
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        label,
                        color = if (active) ink else muted,
                        fontSize = 13.5.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun Sheet(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.background, contentColor = ink, dragHandle = null) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)
            .padding(bottom = 26.dp)) {
            Spacer(Modifier.padding(top = 10.dp).size(36.dp, 4.dp).align(Alignment.CenterHorizontally)
                .background(palette.outline, CircleShape))
            Row(Modifier.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp)
                IconButton(onClick = close, modifier = Modifier.semantics { contentDescription = "关闭" }) {
                    Symbol(Mark.X, 19, ink)
                }
            }
            content()
        }
    }
}
