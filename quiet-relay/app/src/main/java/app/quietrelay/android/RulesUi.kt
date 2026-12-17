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
import android.graphics.Bitmap
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable internal fun sourceName(pkg: String): String {
    if (pkg.isBlank()) return "测试通知"
    if (pkg == "app.quietrelay.android") return "Quiet Relay"
    val pm = LocalContext.current.packageManager
    val label by key(pkg) { produceState(pkg, pkg) {
        value = withContext(Dispatchers.IO) {
            runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
        }
    }
    }
    return label
}

@Composable internal fun PackageIcon(pkg: String) {
    val pm = LocalContext.current.packageManager
    val icon by key(pkg) { produceState<Bitmap?>(null, pkg) {
        value = if (pkg.isEmpty()) null else withContext(Dispatchers.IO) {
            runCatching {
                val drawable = pm.getApplicationIcon(pkg)
                Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888).also {
                    drawable.setBounds(0, 0, 120, 120)
                    drawable.draw(android.graphics.Canvas(it))
                }
            }.getOrNull()
        }
    }
    }
    val bitmap = icon
    if (bitmap == null) Tile(if (pkg.isEmpty()) Mark.SEND else Mark.BELL)
    else Image(bitmap.asImageBitmap(), null, Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)))
}

private enum class AppListFilter(val label: String) {
    ALL("全部"), ALLOWED("仅允许"), BLOCKED("已禁止")
}

@Composable internal fun RulesScreen(relay: RelayManager, state: RelayView, modifier: Modifier, notify: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val cfg = state.config
    var search by rememberSaveable { mutableStateOf("") }
    var listFilter by rememberSaveable { mutableStateOf(AppListFilter.ALL) }
    var options by remember { mutableStateOf<List<AppOption>?>(null) }
    var selected by remember { mutableStateOf<AppOption?>(null) }
    var sms by remember { mutableStateOf(false) }
    var displayOptions by remember { mutableStateOf(false) }
    var avatar by remember { mutableStateOf(false) }
    var pendingBlock by remember { mutableStateOf<AppOption?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(state.defaultSmsPackage, state.history.size) {
        options = relay.options()
    }
    fun isAllowed(app: AppOption): Boolean = when (app.limit) {
        SourceLimit.SMS -> cfg.sms.hasRemote &&
            (app.pkg == cfg.sms.provider || app.pkg in SourcePolicy.knownSms || app.defaultSms)
        SourceLimit.SYSTEM, SourceLimit.SENSITIVE -> false
        SourceLimit.NONE -> when (cfg.filterMode) {
            FilterMode.ALLOWLIST -> app.pkg in cfg.rules
            FilterMode.BLOCKLIST -> app.pkg !in cfg.blockedApps
            FilterMode.ALL -> true
        }
    }
    val allowedNormalCount = remember(options, cfg.filterMode, cfg.rules, cfg.blockedApps) {
        options.orEmpty().count { it.limit == SourceLimit.NONE && isAllowed(it) }
    }
    val apps = remember(options, search, cfg.filterMode, cfg.rules, cfg.blockedApps, cfg.sms, listFilter) {
        val q = search.trim()
        options.orEmpty().filter { item ->
            val matchQuery = q.isEmpty() || item.name.contains(q, true) || item.pkg.contains(q, true) ||
                item.limit == SourceLimit.SMS && "短信 信息 SMS".contains(q, true)
            val matchTab = when (listFilter) {
                AppListFilter.ALL -> true
                AppListFilter.ALLOWED -> isAllowed(item)
                AppListFilter.BLOCKED -> !isAllowed(item)
            }
            matchQuery && matchTab
        }.sortedWith(
            compareBy<AppOption> { it.limit != SourceLimit.NONE }
                .thenByDescending { isAllowed(it) }
                .thenBy { it.name.lowercase() }
        )
    }
    fun set(app: AppOption, mode: Mode?) {
        scope.launch {
            if (!relay.setRule(app.pkg, mode)) notify("无法保存此应用的转发设置")
        }
    }
    fun toggleApp(app: AppOption, allow: Boolean) {
        scope.launch {
            val ok = when (cfg.filterMode) {
                FilterMode.ALLOWLIST -> relay.setRule(app.pkg, if (allow) Mode.REMINDER else null)
                FilterMode.BLOCKLIST -> relay.setBlockedApp(app.pkg, !allow)
                FilterMode.ALL -> {
                    if (allow) true
                    else {
                        pendingBlock = app
                        true
                    }
                }
            }
            if (!ok) notify("无法保存此应用的转发设置")
        }
    }
    LazyColumn(modifier.testTag("app-rules-list"), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 26.dp)) {
        item {
            Heading("应用", major = true)
            BasicTextField(search, { search = it.take(80) },
                modifier = Modifier.fillMaxWidth().background(palette.surfaceVariant, RoundedCornerShape(12.dp)),
                textStyle = TextStyle(color = ink, fontSize = 15.5.sp), singleLine = true, cursorBrush = SolidColor(accent),
                decorationBox = { input ->
                    Row(Modifier.heightIn(min = 42.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Symbol(Mark.SEARCH, 18, muted)
                        Box(Modifier.weight(1f).padding(start = 8.dp)) {
                            if (search.isEmpty()) Text("搜索应用", color = muted, fontSize = 15.5.sp)
                            input()
                        }
                        if (search.isNotEmpty()) IconButton(onClick = { search = "" },
                            modifier = Modifier.size(32.dp).semantics { contentDescription = "清空搜索" }) { Symbol(Mark.X, 16, muted) }
                    }
                })
            Spacer(Modifier.height(14.dp))
            val smsActive = cfg.sms.provider != null && cfg.sms.provider == state.defaultSmsPackage
            val smsParts = listOfNotNull(
                if (smsActive && cfg.sms.ordinaryText) "普通短信" else null,
                if (smsActive && cfg.sms.localCode) "复制验证码" else null,
                if (smsActive && cfg.sms.encryptedCode) "转发验证码" else null
            )
            Panel {
                Line("短信", when {
                    cfg.sms.provider != null && cfg.sms.provider != state.defaultSmsPackage -> "默认短信应用已变更，需重新设置"
                    smsParts.isNotEmpty() -> "已开启：" + smsParts.joinToString(" · ")
                    else -> "普通短信与验证码"
                }, icon = { PackageIcon(state.defaultSmsPackage.orEmpty()) }, success = smsActive && cfg.sms.hasRemote,
                    onClick = { sms = true })
                if (state.hasLocalSmsCode) {
                    Rule()
                    Line("复制最近识别的验证码", mark = Mark.COPY, onClick = {
                        notify(if (relay.copyLocalSmsCode()) "已复制到本机剪贴板" else "请解锁手机或检查验证码是否过期")
                    })
                }
                Rule()
                Line("图标与头像",
                    "应用图标：" + (if (cfg.logosEnabled) "已开启" else "已关闭") +
                        " · 微信头像：" + (if (state.avatar.enabled) "已开启" else "已关闭"),
                    Mark.GRID, onClick = { displayOptions = true })
            }
            Heading("应用列表") {
                Note("已开启 $allowedNormalCount 个")
            }
            Segmented(
                items = listOf(
                    FilterMode.ALLOWLIST to "白名单",
                    FilterMode.BLOCKLIST to "黑名单",
                    FilterMode.ALL to "全部允许"
                ),
                selected = cfg.filterMode,
                onSelect = { mode -> scope.launch { if (!relay.setFilterMode(mode)) notify("模式未保存") } }
            )
            Note(when (cfg.filterMode) {
                FilterMode.ALLOWLIST -> "只转发下面已开启的应用。"
                FilterMode.BLOCKLIST -> "除已禁止外，其余普通应用均转发（默认仅提醒）。"
                FilterMode.ALL -> "全部普通应用均转发（默认仅提醒）。"
            }, Modifier.padding(start = 6.dp, top = 6.dp, bottom = 10.dp))
            Segmented(
                items = AppListFilter.entries.map { it to it.label },
                selected = listFilter,
                onSelect = { listFilter = it },
                modifier = Modifier.padding(bottom = 12.dp)
            )
        }
        if (options == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        else if (apps.isEmpty()) item { Note(if (search.isNotBlank()) "未找到应用" else "当前筛选下暂无应用") }
        itemsIndexed(apps, key = { _, app -> app.pkg + ":" + app.limit.name }) { index, app ->
            val allowed = isAllowed(app)
            val mode = if (app.limit == SourceLimit.NONE && allowed) cfg.rules[app.pkg] ?: Mode.REMINDER else null
            val subtitle = when (app.limit) {
                SourceLimit.SMS -> if (allowed) "短信应用 · 已启用短信规则" else "短信应用 · 点上方「短信」设置"
                SourceLimit.SENSITIVE -> "金融保护 · 已禁止"
                SourceLimit.SYSTEM -> "系统服务 · 已禁止"
                SourceLimit.NONE -> when {
                    !allowed -> "已禁止"
                    mode == Mode.FULL -> "允许 · 全文"
                    else -> "允许 · 仅提醒"
                }
            }
            val top = if (index == 0) 16.dp else 0.dp
            val bottom = if (index == apps.lastIndex) 16.dp else 0.dp
            Column(Modifier.clip(RoundedCornerShape(top, top, bottom, bottom)).background(palette.surface)) {
                if (index > 0) Rule()
                Line(app.name, subtitle,
                    icon = { PackageIcon(app.pkg) },
                    onClick = {
                        when (app.limit) {
                            SourceLimit.NONE -> selected = app
                            SourceLimit.SMS -> sms = true
                            else -> notify("受系统或金融保护，不可开启转发")
                        }
                    },
                    end = {
                        if (app.limit == SourceLimit.NONE) {
                            Switcher(app.name + "转发", allowed) { toggleApp(app, it) }
                        } else {
                            Symbol(if (app.limit == SourceLimit.SMS) Mark.BELL else Mark.LOCK, 18, muted)
                        }
                    })
            }
        }
    }
    if (displayOptions) Sheet("通知显示", { displayOptions = false }) {
            Panel {
                Toggle("显示应用图标", "支持的应用可在接收端显示图标", cfg.logosEnabled, Mark.GRID) {
                    scope.launch { if (!relay.setLogos(it)) notify("图标设置未保存") }
                }
                Rule()
                Line("微信头像", if (state.avatar.enabled) "隐藏正文时也隐藏头像" else "配置私有图源",
                    Mark.LOCK, onClick = { displayOptions = false; avatar = true })
                if (state.avatar.origin.isNotBlank()) {
                    Rule()
                    Line(if (busy) "正在试发…" else "试发合成头像", "仅使用合成图，发送到当前设备", Mark.SEND,
                        onClick = if (busy) null else ({
                            busy = true
                            displayOptions = false
                            scope.launch { try { notify(relay.sendSyntheticAvatar()) } finally { busy = false } }
                        }))
                }
            }
    }
    fun setContentMode(app: AppOption, chosen: Mode) {
        scope.launch {
            val unblocked = if (cfg.filterMode == FilterMode.BLOCKLIST && app.pkg in cfg.blockedApps) {
                relay.setBlockedApp(app.pkg, false)
            } else true
            if (!unblocked || !relay.setRule(app.pkg, chosen)) notify("无法保存此应用的转发设置")
        }
    }
    selected?.let { app ->
        val allowed = isAllowed(app)
        val mode = if (allowed) cfg.rules[app.pkg] ?: Mode.REMINDER else null
        val close = { selected = null }
        Sheet(app.name, close) {
            Note(app.pkg, Modifier.padding(bottom = 10.dp))
            Panel {
                Toggle("允许转发", "", allowed) { toggleApp(app, it) }
            }
            Heading("转发内容")
            Panel {
                Option("仅提醒", mode == Mode.REMINDER, "只提示收到新通知") { setContentMode(app, Mode.REMINDER); close() }
                Rule(16)
                Option("全文", mode == Mode.FULL, "允许转发标题和内容，敏感通知降级为仅提醒") {
                    setContentMode(app, Mode.FULL); close()
                }
            }
            Note("选择模式即开启转发。全文可能显示在接收设备的锁屏上。", Modifier.padding(10.dp))
            if (app.pkg == "com.tencent.mm" && mode == Mode.FULL) Panel {
                Line("微信头像", "隐藏正文时也隐藏头像", Mark.LOCK, onClick = { close(); avatar = true })
            }
        }
    }
    if (sms) SmsSheet(relay, state, { sms = false }, notify)
    if (avatar) AvatarDialog(relay, state.avatar, { avatar = false }, notify)
    pendingBlock?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingBlock = null },
            title = { Text("切为黑名单并禁止「${target.name}」？") },
            text = { Text("当前处于「全部允许」模式，禁止单个应用会切换为「黑名单」模式，其余应用仍保持允许。") },
            confirmButton = {
                TextButton(onClick = {
                    val app = target
                    pendingBlock = null
                    scope.launch {
                        val switched = relay.setFilterMode(FilterMode.BLOCKLIST)
                        val blocked = if (switched) relay.setBlockedApp(app.pkg, true) else false
                        notify(if (switched && blocked) "已切为黑名单并禁止「${app.name}」" else "未能保存转发模式")
                    }
                }) { Text("确认禁止") }
            },
            dismissButton = { TextButton(onClick = { pendingBlock = null }) { Text("取消") } }
        )
    }
}

@Composable private fun SmsSheet(relay: RelayManager, state: RelayView, close: () -> Unit, notify: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val original = state.config.sms
    val provider = state.defaultSmsPackage
    val active = original.provider == provider && provider != null
    var confirming by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val ordinary = active && original.ordinaryText
    val local = active && original.localCode
    val remote = active && original.encryptedCode
    val limited = active && original.limited
    fun save(text: Boolean = ordinary, copy: Boolean = local, send: Boolean = remote, restrict: Boolean = limited) {
        busy = true
        scope.launch {
            try { failed = !relay.setSms(text, copy, send, restrict) } finally { busy = false }
        }
    }
    Sheet("短信", close) {
        val enabled = !busy && provider != null
        Panel {
            Toggle("转发普通短信", if (limited) "仅转发原名单中的普通短信" else "接收所有发件人的普通短信",
                ordinary, enabled = enabled) { save(text = it) }
            Rule(16)
            Toggle("复制验证码", "解锁后可一键复制到本机", local, enabled = enabled) { save(copy = it) }
            Rule(16)
            Toggle("转发验证码", "只转发低风险验证码，不附短信原文", remote, enabled = enabled) { save(send = it) }
            if (limited) {
                Rule(16)
                Toggle("仅原名单", "沿用原来的发件人范围", true, enabled = enabled) { confirming = true }
            }
        }
        if (provider == null) Note("请先设置系统默认短信应用。", Modifier.padding(12.dp))
        if (failed) Note("设置未保存，请检查默认短信应用。", Modifier.padding(12.dp), palette.error)
        if (state.hasLocalSmsCode && local) TextButton(onClick = {
            val copied = relay.copyLocalSmsCode()
            close()
            notify(if (copied) "已复制到本机剪贴板" else "请解锁手机或检查验证码是否过期")
        }) { Text("复制最近识别的验证码") }
    }
    if (confirming) AlertDialog(onDismissRequest = { confirming = false }, title = { Text("取消原名单限制？") },
        text = { Text("已开启的短信转发将覆盖所有发件人，原名单会被移除。") },
        confirmButton = { TextButton(onClick = { confirming = false; save(restrict = false) }) { Text("取消限制") } },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text("保留名单") } })
}

@Composable private fun AvatarDialog(relay: RelayManager, current: AvatarView, close: () -> Unit, notify: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var origin by remember { mutableStateOf(current.origin) }
    var key by remember { mutableStateOf("") }
    var enabled by remember { mutableStateOf(current.enabled) }
    var accepted by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val same = current.origin.isNotEmpty() && origin.trim().trimEnd('/') == current.origin.trimEnd('/')
    val valid = key.matches(Regex("[A-Za-z0-9_-]{32,128}")) || same && key.isEmpty()
    val consent = enabled && !(current.enabled && same)
    AlertDialog(onDismissRequest = close,
        title = { Text("微信头像") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Note("只给显示全文的微信消息附上头像。保存后可在「通知显示」试发测试图。")
                OutlinedTextField(origin, { origin = it; accepted = false }, singleLine = true,
                    label = { Text("自己的 HTTPS 图源") })
                OutlinedTextField(key, { key = it }, singleLine = true,
                    label = { Text(if (same) "上传密钥（不更换可留空）" else "单独的上传密钥") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation(),
                    supportingText = { Text("32–128 位字母、数字、下划线或短横线") })
                Toggle("使用微信头像", "", enabled) { enabled = it }
                if (consent) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(accepted, { accepted = it })
                    Note("同意此图源接收头像，Bark 可能缓存图片。")
                }
                if (error) Note("保存失败，请核对图源和上传密钥。", color = palette.error)
                if (current.origin.isNotEmpty()) TextButton(onClick = {
                    scope.launch {
                        if (relay.forgetAvatar()) { close(); notify("图源已移除") } else error = true
                    }
                }) { Text("移除图源并关闭") }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
        confirmButton = { TextButton(enabled = valid && origin.trim().startsWith("https://") && (!consent || accepted),
            onClick = { scope.launch {
                if (relay.saveAvatar(origin, key, enabled)) { close(); notify("图源已保存") } else error = true
            } }) { Text("保存图源") } })
}

@Composable internal fun FiltersScreen(relay: RelayManager, state: RelayView, modifier: Modifier, notify: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val f = state.config.filters
    var editor by remember { mutableStateOf("") }
    fun save(next: FilterOptions) {
        scope.launch { if (!relay.setFilters(next)) notify("过滤设置未保存") }
    }
    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
        Heading("过滤", major = true)
        Heading("内容过滤")
        Panel {
            Toggle("过滤广告", "跳过含营销关键词的通知", f.ads, Mark.SHIELD) { save(f.copy(ads = it)) }
            Rule()
            Line("自定义关键词", mark = Mark.HASH, value = "${f.keywords.size} 个", onClick = { editor = "自定义关键词" })
            Rule()
            Line("屏蔽发件人", mark = Mark.BLOCK, value = "${f.blockedSenders.size} 个", onClick = { editor = "屏蔽发件人" })
        }
        Heading("通知类型")
        Panel {
            Toggle("忽略重复通知", "短时间内相同内容只转发一次", f.duplicates, Mark.COPY) { save(f.copy(duplicates = it)) }
            Rule()
            Toggle("忽略常驻通知", "跳过持续显示的后台服务通知", f.ongoing, Mark.BELL) { save(f.copy(ongoing = it)) }
        }
    }
    if (editor.isNotEmpty()) {
        val keywords = editor == "自定义关键词"
        var input by remember { mutableStateOf((if (keywords) f.keywords else f.blockedSenders).joinToString("\n")) }
        val values = input.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val next = if (keywords) f.copy(keywords = values) else f.copy(blockedSenders = values)
        val close = { editor = "" }
        AlertDialog(onDismissRequest = close,
            title = { Text(editor) },
            text = {
                Column {
                    Note(if (keywords) "标题或正文包含任一关键词时跳过。" else "填写通知中显示的完整名称或号码。")
                    OutlinedTextField(input, { input = it }, minLines = 3, maxLines = 7, label = { Text("每行一项") },
                        supportingText = { Text("最多 100 项，每项不超过 100 字。清空后保存即可移除。") },
                        isError = !next.valid())
                }
            },
            confirmButton = { TextButton(enabled = next.valid(), onClick = { save(next); close() }) { Text("保存") } },
            dismissButton = { TextButton(onClick = close) { Text("取消") } })
    }
}
