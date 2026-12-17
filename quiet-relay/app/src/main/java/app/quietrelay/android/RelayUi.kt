package app.quietrelay.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.quietrelay.android.core.*
import kotlinx.coroutines.launch
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Light = lightColorScheme(
    primary = Blue, primaryContainer = Color(0xFFE5F1FF), secondary = AppleGreen,
    background = Color(0xFFF2F2F7), surface = Color.White, surfaceVariant = Color(0xFFE5E5EA),
    onBackground = Color(0xFF000000), onSurface = Color(0xFF1C1C1E), onSurfaceVariant = Color(0xFF8E8E93),
    outline = Color(0xFFD1D1D6), outlineVariant = Color(0xFFE5E5EA), error = AppleRed
)
private val Dark = darkColorScheme(
    primary = Color(0xFF0A84FF), primaryContainer = Color(0xFF162C46), secondary = Color(0xFF30D158),
    background = Color(0xFF000000), surface = Color(0xFF1C1C1E), surfaceVariant = Color(0xFF2C2C2E),
    onBackground = Color(0xFFFFFFFF), onSurface = Color(0xFFFFFFFF), onSurfaceVariant = Color(0xFF8E8E93),
    outline = Color(0xFF38383A), outlineVariant = Color(0xFF2C2C2E), error = Color(0xFFFF453A)
)
private enum class Page(val label: String, val mark: Mark, val tag: String) {
    HOME("总览", Mark.HOME, "overview"), RULES("应用", Mark.GRID, "rules"),
    FILTERS("过滤", Mark.FILTER, "filters"), SETUP("设备", Mark.DEVICES, "devices")
}

@Composable fun QuietRelayUi(relay: RelayManager, openNotificationAccess: () -> Boolean, openDetails: () -> Boolean) {
    val state by relay.view.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf(Page.HOME) }
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val notice: (String) -> Unit = { msg -> scope.launch {
        snack.currentSnackbarData?.dismiss()
        snack.showSnackbar(msg)
    } }
    var testing by remember { mutableStateOf(false) }
    val send: (String) -> Unit = { id ->
        if (!testing) {
            testing = true
            scope.launch { try { notice(relay.sendTest(id)) } finally { testing = false } }
        }
    }
    BackHandler(page != Page.HOME) { page = Page.HOME }
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light) {
        val haptic = LocalHapticFeedback.current
        Box(Modifier.fillMaxSize().background(palette.background)) {
            Scaffold(containerColor = Color.Transparent, contentColor = ink, snackbarHost = { SnackbarHost(snack) },
                bottomBar = {
                    Column(Modifier.background(palette.surface.copy(alpha = 0.96f)).navigationBarsPadding()) {
                        HorizontalDivider(thickness = 0.5.dp, color = palette.outlineVariant)
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).selectableGroup()) {
                            Page.entries.forEach { item ->
                                val active = item == page
                                val tint by animateColorAsState(if (active) accent else muted, tween(150), label = "TabTint")
                                Column(Modifier.weight(1f).testTag("tab-" + item.tag)
                                    .selectable(active, role = Role.Tab) {
                                        if (!active) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        page = item
                                    }.heightIn(min = 58.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center) {
                                    Symbol(item.mark, 22, tint, active && item.ordinal < 2)
                                    Spacer(Modifier.height(2.dp))
                                    Text(item.label, color = tint, fontSize = 11.sp, lineHeight = 14.sp,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium)
                                }
                            }
                        }
                    }
                }) { padding ->
                Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(), contentAlignment = Alignment.TopCenter) {
                    val body = Modifier.widthIn(max = 568.dp).fillMaxWidth()
                    AnimatedContent(
                        targetState = page,
                        transitionSpec = {
                            (fadeIn(tween(170)) + slideInVertically(tween(170)) { 10 })
                                .togetherWith(fadeOut(tween(110)))
                        },
                        label = "TabContent"
                    ) { current ->
                        when (current) {
                            Page.HOME -> Home(relay, state, body, { page = it }, openNotificationAccess, testing, send, notice)
                            Page.RULES -> RulesScreen(relay, state, body, notice)
                            Page.FILTERS -> FiltersScreen(relay, state, body, notice)
                            Page.SETUP -> SetupScreen(relay, state, body, openNotificationAccess, openDetails, testing, send, notice)
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun Home(relay: RelayManager, state: RelayView, modifier: Modifier, navigate: (Page) -> Unit,
    access: () -> Boolean, testing: Boolean, send: (String) -> Unit, notice: (String) -> Unit) {
    val cfg = state.config
    val target = cfg.primary
    val issue = target != null && target.id in state.credentialIssues
    val scope = rememberCoroutineScope()
    var sheet by remember { mutableStateOf("") }
    var entry by remember { mutableStateOf<ActivityEntry?>(null) }
    val next = when {
        cfg.book.devices.isEmpty() -> "添加接收设备"
        issue -> "修复设备密钥"
        !cfg.ready -> "选择接收设备"
        !state.granted -> "开启通知使用权"
        !state.connected -> "检查通知连接"
        cfg.filterMode == FilterMode.ALLOWLIST && cfg.rules.isEmpty() && !(cfg.sms.hasRemote && cfg.sms.provider == state.defaultSmsPackage) -> "选择转发应用"
        else -> ""
    }
    fun prepare() {
        when (next) {
            "开启通知使用权" -> {
                notice("请先在系统设置中开启通知使用权")
                if (!access()) notice("请在系统设置中搜索「通知使用权」。")
            }
            "检查通知连接" -> {
                relay.requestRebind(forceToggle = true)
                notice("通知监听未连接，正在尝试重连")
                navigate(Page.SETUP)
            }
            "选择转发应用" -> {
                notice("白名单为空，请先选择要转发的应用")
                navigate(Page.RULES)
            }
            "" -> sheet = "enable"
            else -> {
                notice("请先完成：$next")
                navigate(Page.SETUP)
            }
        }
    }
    fun activate(value: Boolean) {
        scope.launch { if (!relay.setEnabled(value)) notice("未能更改转发状态，请检查设备和授权。") }
    }
    val live = next.isEmpty() && cfg.enabled
    val statusText = when { live -> "已开启"; cfg.enabled -> "未就绪"; target == null -> "待设置"; else -> "已暂停" }
    val statusColor by animateColorAsState(
        when {
            live -> palette.secondary
            cfg.enabled || issue -> AppleOrange
            else -> muted
        },
        tween(200),
        label = "HeroDot"
    )
    val pulseTransition = rememberInfiniteTransition(label = "LivePulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.3f,
        targetValue = 0.08f,
        animationSpec = infiniteRepeatable(tween(1500), RepeatMode.Reverse),
        label = "PulseAlpha"
    )
    Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 62.dp).padding(horizontal = 20.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(32.dp).background(accent, RoundedCornerShape(9.dp)), Alignment.Center) {
                Symbol(Mark.BRAND, 28, Color.White)
            }
            Text("Quiet Relay", Modifier.weight(1f).padding(start = 10.dp), fontWeight = FontWeight.Bold,
                fontSize = 22.sp, letterSpacing = (-0.6).sp)
            Switcher("转发总开关", cfg.enabled) { if (it) prepare() else activate(false) }
        }
        Column(Modifier.padding(horizontal = 20.dp)) {
            Panel(Modifier.padding(top = 4.dp, bottom = 6.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(
                            Modifier.clip(CircleShape)
                                .background(statusColor.copy(alpha = 0.12f))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(Modifier.size(12.dp), Alignment.Center) {
                                if (live) Box(Modifier.size(12.dp).background(statusColor.copy(alpha = pulseAlpha), CircleShape))
                                Box(Modifier.size(7.dp).background(statusColor, CircleShape))
                            }
                            Text(
                                if (live) "监听中" else if (cfg.enabled) "待处理" else "未启用",
                                color = statusColor,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        AnimatedContent(
                            targetState = statusText,
                            transitionSpec = { fadeIn(tween(180)).togetherWith(fadeOut(tween(120))) },
                            label = "StatusText"
                        ) { label ->
                            Text(label, Modifier.semantics { heading() }, fontWeight = FontWeight.Bold,
                                fontSize = 28.sp, lineHeight = 34.sp, letterSpacing = (-0.6).sp)
                        }
                        val deviceInteraction = remember { MutableInteractionSource() }
                        Row(
                            Modifier.heightIn(min = 42.dp)
                                .tactilePress(deviceInteraction)
                                .clickable(interactionSource = deviceInteraction, indication = null) {
                                    if (cfg.book.devices.isEmpty()) navigate(Page.SETUP) else sheet = "device"
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(target?.name ?: "选择设备", Modifier.weight(1f, false), fontSize = 16.sp,
                                color = muted, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.width(5.dp)); Symbol(Mark.DOWN, 14, muted)
                        }
                        Spacer(Modifier.height(6.dp))
                        if (target != null && cfg.ready && !issue)
                            Primary(if (testing) "提交中" else "发测试", !testing, compact = true, send = true) { send(target.id) }
                        else Primary(if (issue) "修复密钥" else if (cfg.book.devices.isEmpty()) "添加设备" else "选择设备",
                            compact = true) { navigate(Page.SETUP) }
                    }
                    Artwork(target?.route, Modifier.width(126.dp))
                }
            }
            Spacer(Modifier.height(10.dp))
            Panel {
                if (next.isNotEmpty() && cfg.ready && !issue) {
                    Line(next, mark = Mark.BELL, onClick = ::prepare)
                    Rule()
                }
                Line("转发时机", mark = Mark.TIME, value = if (cfg.lockedOnly) "锁屏或息屏时" else "始终转发",
                    onClick = { sheet = "time" })
                Rule()
                Line("转发范围", mark = Mark.GRID, value = when (cfg.filterMode) {
                    FilterMode.ALLOWLIST -> "白名单 · ${cfg.rules.size} 个"
                    FilterMode.BLOCKLIST -> "黑名单 · 禁 ${cfg.blockedApps.size} 个"
                    FilterMode.ALL -> "全部允许"
                }, onClick = { navigate(Page.RULES) })
            }
            Heading("最近动态") {
                if (state.history.isNotEmpty()) TextButton(onClick = { sheet = "all" }) { Text("查看全部") }
            }
            if (state.history.isEmpty()) Panel { Line("暂无动态", "这里会显示转发结果和跳过原因", Mark.BELL) }
            else History(state.history.take(3)) { entry = it }
        }
    }

    val close = { sheet = "" }
    when (sheet) {
        "enable" -> AlertDialog(onDismissRequest = close, title = { Text("开启通知转发？") },
            text = { Text("将按当前设置把新通知转发到「${target?.name.orEmpty()}」。") },
            confirmButton = { TextButton(onClick = { close(); activate(true) }) { Text("开启转发") } },
            dismissButton = { TextButton(onClick = close) { Text("取消") } })
        "time" -> Sheet("转发时机", close) {
            Panel {
                listOf(true, false).forEach { locked ->
                    if (!locked) Rule(16)
                    Option(if (locked) "锁屏或息屏时" else "始终转发", cfg.lockedOnly == locked,
                        if (locked) "解锁使用手机时跳过" else "解锁时也转发") {
                        close()
                        scope.launch { if (!relay.setLockOnly(locked)) notice("转发时机未保存") }
                    }
                }
            }
        }
        "device" -> Sheet("接收设备", close) {
            Receivers(state) { device ->
                close()
                if (!device.available || device.id in state.credentialIssues || device.id == cfg.book.primaryId) navigate(Page.SETUP)
                else scope.launch { if (!relay.choosePrimary(device.id)) notice("无法切换设备") }
            }
            TextButton(onClick = { close(); navigate(Page.SETUP) }) { Text("管理设备") }
        }
        "all" -> if (entry == null) Sheet("最近动态", close) {
            History(state.history) { entry = it }
            TextButton(onClick = { relay.clearStatus(); close() }) { Text("清除记录") }
        }
    }
    entry?.let { item ->
        Sheet(sourceName(item.source) + " · " + stamp(item.at), { entry = null }) {
            Panel {
                Line("处理结果", value = item.result)
                if (item.source.isNotBlank()) {
                    Rule(16)
                    Line("来源包名", item.source)
                }
                item.millis?.let { Rule(16); Line("处理耗时", value = "$it ms") }
            }
            Note(item.details, Modifier.padding(12.dp))
            item.avatar?.let { status ->
                Heading("微信头像")
                Panel {
                    status.lines().forEachIndexed { index, stage ->
                        if (index != 0) Rule(16)
                        if ('：' in stage) Line(stage.substringBefore('：'), value = stage.substringAfter('：'))
                        else Text(stage, Modifier.padding(16.dp), color = ink, fontSize = 14.sp)
                    }
                }
            }
        }
    }
}

private fun stamp(at: Long) = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(at))

@Composable private fun History(entries: List<ActivityEntry>, select: (ActivityEntry) -> Unit) {
    Panel {
        entries.forEachIndexed { index, item ->
            if (index > 0) Rule()
            Line(sourceName(item.source), item.result, value = stamp(item.at), success = item.success,
                icon = { PackageIcon(item.source) }, onClick = { select(item) })
        }
    }
}
