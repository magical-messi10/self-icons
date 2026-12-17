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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign

@Composable internal fun Receivers(
    state: RelayView,
    switchTarget: ((Destination) -> Unit)? = null,
    select: (Destination) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    Panel {
        state.config.book.devices.forEachIndexed { index, device ->
            if (index > 0) Rule(96)
            val selected = state.config.book.primaryId == device.id
            val problem = device.id in state.credentialIssues
            val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
            Row(Modifier.fillMaxWidth()
                .tactilePress(interaction, pressedScale = 0.985f)
                .clickable(interactionSource = interaction, indication = LocalIndication.current, role = Role.Button) { select(device) }
                .heightIn(min = 90.dp).padding(start = 12.dp, end = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Artwork(device.route, Modifier.width(68.dp))
                Column(Modifier.weight(1f)) {
                    Text(device.name, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 22.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(3.dp))
                    Note(when {
                        problem -> "密钥不可读，点按修复"
                        !device.available -> "已停用，点按管理"
                        selected -> "当前接收设备" + if (switchTarget != null) " · 点按管理与查看密钥" else ""
                        else -> if (switchTarget != null) "备用设备 · 点按管理，点右侧设为当前" else "设为接收设备"
                    }, color = when {
                        problem -> palette.error
                        selected && device.available -> palette.secondary
                        else -> muted
                    })
                }
                if (switchTarget != null && (!device.available || problem)) {
                    Symbol(Mark.CHEV, 15, muted.copy(alpha = 0.7f))
                } else if (switchTarget != null) {
                    Box(Modifier.size(44.dp).clickable(enabled = !selected, role = Role.RadioButton) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        switchTarget(device)
                    }.semantics { contentDescription = if (selected) "当前接收设备" else "设为当前接收设备" },
                        contentAlignment = Alignment.Center) {
                        Tick(selected)
                    }
                } else {
                    Tick(selected)
                }
            }
        }
    }
}

private enum class Edit(val label: String) {
    NEW("添加接收设备"), KEY("更换设备 Key"), CONTENT("更换内容密钥"),
    NAME("重命名"), REPAIR("修复设备密钥"), ROUTE("更改接收类型")
}

@Composable internal fun SetupScreen(relay: RelayManager, state: RelayView, modifier: Modifier,
    openAccess: () -> Boolean, openDetails: () -> Boolean, testing: Boolean,
    send: (String) -> Unit, notify: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val cfg = state.config
    val book = cfg.book
    var id by remember { mutableStateOf<String?>(null) }
    val chosen = id?.let(book::find)
    var sheet by remember { mutableStateOf("") }
    var edit by remember { mutableStateOf<Edit?>(null) }
    val close = { sheet = "" }
    fun modify(device: Destination?, field: Edit) {
        id = device?.id
        edit = field
        close()
    }
    fun manage(device: Destination) { id = device.id; sheet = "manage" }
    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
        Heading("设备", major = true) {
            if (book.devices.isNotEmpty() && book.devices.size < DeviceBook.Limit) TextButton(onClick = { modify(null, Edit.NEW) }) {
                Symbol(Mark.PLUS, 18)
                Spacer(Modifier.width(4.dp))
                Text("添加")
            }
        }
        Heading("接收设备")
        if (book.devices.isEmpty()) Panel {
            Line("添加设备", "使用 Bark 接收加密通知", Mark.PLUS, onClick = { modify(null, Edit.NEW) })
        } else Receivers(state,
            switchTarget = { device -> scope.launch { if (!relay.choosePrimary(device.id)) notify("无法切换接收设备") } },
            select = { device ->
                if (device.id in state.credentialIssues) modify(device, Edit.REPAIR) else manage(device)
            }
        )
        Heading("系统设置")
        Panel {
            Line("通知使用权", when { !state.granted -> "未授权"; state.connected -> "监听已连接"; else -> "等待连接" },
                Mark.BELL, onClick = { if (!openAccess()) notify("请在系统设置中搜索「通知使用权」") })
            if (state.granted && !state.connected) {
                Rule()
                Line("重新检查监听", mark = Mark.TIME, onClick = { relay.requestRebind(forceToggle = true); notify("已请求重新连接") })
            }
            Rule()
            Toggle("后台检查", if (state.healthScheduled) "已安排定期检查，断开时尝试重连"
                else "监听工作时由系统定期检查连接", state.healthEnabled, Mark.TIME) { value ->
                scope.launch { if (!relay.setHealthEnabled(value)) notify("后台设置未保存") }
            }
            Rule()
            Line("iQOO 后台设置", mark = Mark.SHIELD, onClick = { sheet = "tips" })
            Rule()
            Line("离线提醒示例", mark = Mark.GRID, onClick = { sheet = "preview" })
        }
    }
    when (sheet) {
        "tips" -> Sheet("授权或后台排查", close) {
            Panel {
                Line("允许自启动", "在系统设置搜索「自启动」，允许 Quiet Relay。")
                Rule(16)
                Line("允许后台耗电", "设置 → 电池 → 后台耗电管理，找到 Quiet Relay。")
                Rule(16)
                Line("自动恢复", "开机解锁或更新后尝试恢复监听。强行停止后请手动打开应用。")
            }
            Note("系统可能延后后台检查，断开期间的通知不会补发。", Modifier.padding(12.dp))
            TextButton(onClick = { close(); if (!openDetails()) notify("请手动打开 Quiet Relay 的应用信息") }) {
                Text("打开应用信息")
            }
        }
        "preview" -> Sheet("离线提醒示例", close) {
            Panel { Line("Quiet Relay", "有一条新通知", Mark.BELL) }
            Note("仅提醒模式 · 未发送", Modifier.padding(12.dp))
        }
        "manage" -> chosen?.let { device ->
            Sheet(device.name, close) {
                val broken = device.id in state.credentialIssues
                if (device.id != book.primaryId && device.available && !broken) {
                    Primary("设为当前接收设备") {
                        scope.launch {
                            if (relay.choosePrimary(device.id)) close() else notify("无法切换接收设备")
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                }
                Panel {
                    Toggle("允许用作接收设备", if (device.available) "停用后仍保留密钥" else "已停用", device.available) { enable ->
                        scope.launch { if (!relay.setAvailable(device.id, enable)) { close(); notify("启停状态未保存") } }
                    }
                    Rule(16)
                    Line("重命名", onClick = { modify(device, Edit.NAME) })
                    Rule(16)
                    Line("更改接收类型", value = if (device.route == RelayTarget.PHONE) "iPhone" else "Apple Watch",
                        onClick = { modify(device, Edit.ROUTE) })
                }
                Heading("设备密钥")
                Credentials(relay, device, broken, ::modify)
                Spacer(Modifier.height(16.dp))
                Primary(if (testing) "提交中…" else "发测试", !testing && !broken && device.available, send = true) { close(); send(device.id) }
                TextButton(onClick = { sheet = "delete" }) { Text("移除设备", color = palette.error) }
            }
        }
        "delete" -> chosen?.let { device ->
            val fallback = book.devices.firstOrNull { it.id != device.id && it.available }
            AlertDialog(onDismissRequest = close, title = { Text("移除设备？") },
                text = { Text(if (device.id == book.primaryId && fallback != null)
                    "将从本机删除「${device.name}」的密钥，暂停转发并把默认接收设备切换为「${fallback.name}」。"
                else "将从本机删除「${device.name}」的密钥。移除当前接收设备后会暂停转发。") },
                confirmButton = { TextButton(onClick = {
                    close()
                    scope.launch { if (!relay.forgetDevice(device.id)) notify("未能移除设备") }
                }) { Text("移除", color = palette.error) } },
                dismissButton = { TextButton(onClick = close) { Text("取消") } })
        }
        "saved" -> chosen?.let { device ->
            Sheet("已保存", close) {
                Note("可向「${device.name}」发送一条加密测试通知。", Modifier.padding(bottom = 16.dp))
                Primary("发测试", !testing && device.available, send = true) { close(); send(device.id) }
                TextButton(onClick = close, modifier = Modifier.fillMaxWidth()) { Text("暂不测试") }
            }
        }
    }
    edit?.let { field ->
        if (field == Edit.NEW || chosen != null) TargetDialog(relay, chosen, book.primaryId, field, notify, { edit = null }) {
            edit = null
            id = chosen?.id ?: relay.view.value.config.book.devices.lastOrNull()?.id
            if (field != Edit.NAME && field != Edit.ROUTE) sheet = "saved"
        }
    }
}

@Composable private fun Credentials(relay: RelayManager, device: Destination, broken: Boolean, modify: (Destination?, Edit) -> Unit) {
    val preview = remember(device.id, device.keyVersion, broken) {
        if (broken) null else relay.previewCredentials(device.id)
    }
    Panel {
        listOf(Edit.KEY, Edit.CONTENT).forEach { field ->
            if (field == Edit.CONTENT) Rule()
            val summary = if (broken) "不可读取" else when (field) {
                Edit.KEY -> preview?.routeKey?.let { "已保存 · $it" } ?: "已保存"
                Edit.CONTENT -> preview?.contentKey?.let { "已保存（32 位）· $it" } ?: "已保存"
                else -> "已保存"
            }
            Line(if (field == Edit.KEY) "设备 Key" else "内容密钥", summary,
                if (field == Edit.KEY) Mark.KEY else Mark.LOCK,
                onClick = { modify(device, if (broken) Edit.REPAIR else field) },
                end = { Text(if (broken) "修复" else "查看/更换", color = accent, fontSize = 14.sp) })
        }
    }
}

@Composable private fun TargetDialog(relay: RelayManager, previous: Destination?, primaryId: String?, field: Edit, notify: (String) -> Unit, close: () -> Unit, saved: () -> Unit) {
    val scope = rememberCoroutineScope()
    var route by remember { mutableStateOf(previous?.route ?: RelayTarget.PHONE) }
    var name by remember { mutableStateOf(previous?.name.orEmpty()) }
    val both = previous == null || field == Edit.REPAIR
    val needsDevice = both || field == Edit.KEY
    val needsKey = both || field == Edit.CONTENT
    val existing = remember(previous?.id, previous?.keyVersion, field) {
        if (previous != null && (needsDevice || needsKey)) relay.revealCredentials(previous.id) else null
    }
    var device by remember(previous?.id, field) { mutableStateOf(if (needsDevice) existing?.routeKey.orEmpty() else "") }
    var key by remember(previous?.id, field) { mutableStateOf(if (needsKey) existing?.contentKey.orEmpty() else "") }
    var showDevice by remember { mutableStateOf(false) }
    var showKey by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val parsed = remember(device) { BarkCodec.parseRouteKey(device) }
    val valid = (!needsDevice || parsed != null) && (!needsKey || BarkCodec.validContentKey(key)) &&
        (field != Edit.ROUTE || previous?.route != route)
    AlertDialog(onDismissRequest = { if (!working) close() }, title = { Text(field.label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (field == Edit.NEW || field == Edit.ROUTE) {
                    Option("iPhone", route == RelayTarget.PHONE) { route = RelayTarget.PHONE }
                    Option("Apple Watch", route == RelayTarget.WATCH) { route = RelayTarget.WATCH }
                }
                if (field == Edit.NEW || field == Edit.NAME)
                    OutlinedTextField(name, { name = it.take(36) }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("设备名称（可选）") })
                if (needsDevice) {
                    OutlinedTextField(device, { device = it; error = "" }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("设备 Key") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation = if (showDevice) VisualTransformation.None else PasswordVisualTransformation(),
                        isError = device.isNotEmpty() && parsed == null,
                        supportingText = { Text(when {
                            device.isEmpty() -> "可粘贴完整 Bark 链接"
                            parsed == null -> "请填写有效 Key 或 api.day.app 的 HTTPS 链接"
                            device.trim() != parsed -> "已提取设备 Key"
                            else -> "格式正确"
                        }) })
                    if (device.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { showDevice = !showDevice }) { Text(if (showDevice) "隐藏" else "显示") }
                        TextButton(onClick = {
                            notify(if (relay.copySecret(parsed ?: device.trim())) "设备 Key 已复制" else "复制失败")
                        }) { Text("复制") }
                    }
                }
                if (needsKey) {
                    OutlinedTextField(key, { key = it; error = "" }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("内容密钥") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                        isError = key.isNotEmpty() && !BarkCodec.validContentKey(key),
                        supportingText = { Text("${key.length} / 32　" + when {
                            key.any { it !in '!'..'~' } -> "请使用不含空格的半角可见字符"
                            key.length != 32 -> "需正好 32 位"
                            else -> "长度符合要求"
                        }) })
                    if (key.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "隐藏" else "显示") }
                        TextButton(onClick = {
                            notify(if (relay.copySecret(key)) "内容密钥已复制" else "复制失败")
                        }) { Text("复制") }
                    }
                    Note("请与 Bark 中的加密密钥保持一致。")
                }
                if (previous != null && (needsDevice || needsKey) && previous.id == primaryId)
                    Note("修改当前设备的密钥后会暂停转发，保存后请重新开启。")
                if (error.isNotEmpty()) Note(error, color = palette.error)
            }
        },
        confirmButton = { TextButton(enabled = valid && !working, onClick = {
            working = true
            scope.launch {
                when (relay.saveDevice(previous?.id, route, name, if (needsDevice) parsed else null, if (needsKey) key else null)) {
                    SaveDeviceResult.SAVED -> { device = ""; key = ""; saved() }
                    SaveDeviceResult.DUPLICATE -> error = "此设备 Key 已用于另一台设备。"
                    SaveDeviceResult.INVALID -> error = "凭据格式有误或旧密钥不可读。"
                    SaveDeviceResult.UNAVAILABLE -> error = "无法保存，请重试。"
                }
                working = false
            }
        }) { Text(if (working) "保存中…" else "保存") } },
        dismissButton = { TextButton(enabled = !working, onClick = close) { Text("取消") } })
}
