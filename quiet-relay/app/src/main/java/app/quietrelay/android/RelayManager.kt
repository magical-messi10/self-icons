package app.quietrelay.android

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import app.quietrelay.android.core.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AppOption(val name: String, val pkg: String, val limit: SourceLimit = SourceLimit.NONE,
    val defaultSms: Boolean = false)
enum class RelayStatus { NONE, SENT, REJECTED, UNCERTAIN, EXPIRED, PAUSED, KEY_PROBLEM }
data class LastResult(val status: RelayStatus, val millis: Long? = null)
data class ActivityEntry(
    val source: String, val at: Long, val result: String, val details: String,
    val millis: Long? = null, val avatar: String? = null, val success: Boolean = false
)
data class AvatarView(val origin: String = "", val enabled: Boolean = false)
data class RelayView(
    val config: RelayConfig = RelayConfig(), val granted: Boolean = false, val connected: Boolean = false,
    val last: LastResult = LastResult(RelayStatus.NONE), val history: List<ActivityEntry> = emptyList(),
    val credentialIssues: Set<String> = emptySet(), val healthEnabled: Boolean = true, val healthScheduled: Boolean = false,
    val defaultSmsPackage: String? = null, val hasLocalSmsCode: Boolean = false, val avatar: AvatarView = AvatarView()
)
internal class Capture(val header: NoticeHeader, val revision: Long, val generation: Long, val received: Long, val mode: Mode,
    val sms: Boolean = false, val smsNetwork: Boolean = false, val smsSerial: Long = 0L)
private class LocalCode(val digits: String, val savedAt: Long, val source: String)
private data class Outstanding(val manual: Boolean, val cancel: () -> Unit)
private data class Photo(val icon: PrivateIcon? = null, val reason: String? = null)

class RelayManager(private val context: Context) {
    private val store = RelayStore(context)
    private val healthSettings = context.getSharedPreferences("relay_health", Context.MODE_PRIVATE)
    private val clock get() = SystemClock.elapsedRealtime()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val transport = BarkTransport.official()
    private val avatarTransport = AvatarTransport()
    private val duplicates = DuplicateGuard(
        expiryMillis = 24 * 60 * 60_000L,
        capacity = 512,
        initialKey = store.dedupKey(),
        initialEntries = store.loadDedupEntries(System.currentTimeMillis())
    )
    private val permits = Semaphore(4)
    private val queue = DeliveryQueue(scope)
    private val generation = AtomicLong()
    private val smsSerial = AtomicLong()
    private val stateLock = Any()
    private val outstanding = mutableMapOf<String, Outstanding>()
    @Volatile private var connected = false
    @Volatile private var grantedLast = false
    @Volatile private var lastRebind = -60_000L
    @Volatile private var smsCandidates: Set<String> = emptySet()
    private var localCode: LocalCode? = null
    private var latestLocalSerial = 0L
    private val _view = MutableStateFlow(RelayView(config = store.read(), history = store.loadHistory()))
    val view = _view.asStateFlow()
    val component = ComponentName(context, RelayNotificationListener::class.java)

    init {
        refresh()
        scope.launch { refreshCredentials() }
    }

    private fun refreshCredentials() {
        val invalid = store.credentialIssues()
        _view.update { it.copy(credentialIssues = invalid) }
        val c = store.read()
        if (c.enabled && c.primary?.id in invalid) pauseForKeyProblem(c.revision)
    }

    private fun granted(): Boolean = runCatching {
        context.getSystemService(NotificationManager::class.java)?.isNotificationListenerAccessGranted(component) == true
    }.getOrDefault(false)

    @Synchronized fun refresh() {
        val has = granted()
        if (!has && (grantedLast || store.read().enabled)) {
            cancelPending(false)
            // Revocation pauses real delivery, requiring explicit re-enable.
            val config = store.read()
            if (config.enabled) store.enable(config.revision, false)
        }
        grantedLast = has
        val config = store.read()
        val provider = defaultSms()
        if (!has || !connected || !config.sms.localCode || config.sms.provider != provider) clearLocalCode()
        val photo = store.avatar()?.let { AvatarView(it.origin.toString(), it.enabled) } ?: AvatarView()
        val enabled = healthSettings.getBoolean("check", true)
        val scheduled = RelayHealth.sync(context, enabled && has && needsListener(config, provider))
        _view.update { it.copy(config = config, granted = has, connected = has && connected, defaultSmsPackage = provider,
            avatar = photo, healthEnabled = enabled, healthScheduled = scheduled) }
    }

    private fun needsListener(config: RelayConfig, provider: String?): Boolean =
        config.enabled || config.sms.localCode && config.sms.provider == provider

    fun checkListener() {
        refresh()
        val state = view.value
        if (state.granted && !state.connected) requestRebind()
    }

    suspend fun setHealthEnabled(enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        val ok = healthSettings.edit().putBoolean("check", enabled).commit()
        refresh()
        ok
    }

    fun listenerChanged(value: Boolean) {
        if (connected && !value) record("app.quietrelay.android", "监听断开", "已暂停接收新通知，等待系统重新连接")
        connected = value
        if (!value) cancelPending(false)
        refresh()
    }

    @Synchronized fun requestRebind(forceToggle: Boolean = false) {
        refresh()
        if (!_view.value.granted || connected) return
        val now = clock
        if (!forceToggle && now - lastRebind < 15_000L) return
        lastRebind = now
        runCatching { NotificationListenerService.requestRebind(component) }
        scope.launch(Dispatchers.Main) {
            delay(1500L)
            if (!connected && granted()) {
                runCatching {
                    val pm = context.packageManager
                    pm.setComponentEnabledSetting(
                        component,
                        android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        android.content.pm.PackageManager.DONT_KILL_APP
                    )
                    pm.setComponentEnabledSetting(
                        component,
                        android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        android.content.pm.PackageManager.DONT_KILL_APP
                    )
                    NotificationListenerService.requestRebind(component)
                }
            }
        }
    }

    private fun screen() = DeviceState(
        runCatching { context.getSystemService(PowerManager::class.java)?.isInteractive }.getOrNull(),
        runCatching { context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked }.getOrNull()
    )

    private fun defaultSms(): String? = runCatching {
        Telephony.Sms.getDefaultSmsPackage(context)
    }.getOrNull()

    private fun smsProviders(defaultProvider: String? = defaultSms()): Set<String> =
        smsCandidates + SourcePolicy.knownSms + setOfNotNull(defaultProvider)

    private fun systemBlocklist(): Set<String> = smsProviders()

    private fun policy(c: RelayConfig, extra: Set<String> = systemBlocklist()) =
        Policy(c.enabled, granted(), connected, c.ready, c.lockedOnly, c.rules, extra, c.filters.ongoing,
            c.filterMode, c.blockedApps)

    private fun record(source: String, result: String, details: String, start: Long? = null,
                       avatar: String? = null, success: Boolean = false) {
        // Fixed descriptions only. No title, body, raw notification ID, sender, token or image URL.
        val item = ActivityEntry(source, System.currentTimeMillis(), result, details, start?.let { clock - it }, avatar, success)
        var updated: List<ActivityEntry> = emptyList()
        _view.update {
            updated = (listOf(item) + it.history).take(60)
            it.copy(history = updated)
        }
        store.saveHistory(updated)
    }

    fun reconnectListener() {
        scope.launch(Dispatchers.Main) {
            for (wait in listOf(800L, 16_000L, 32_000L)) {
                delay(wait)
                if (connected || !granted()) break
                requestRebind()
            }
        }
    }

    internal fun capture(header: NoticeHeader, posted: Long): Capture? {
        val c = store.read()
        if (!connected || !header.currentProfile || (!c.enabled && !c.sms.localCode)) return null
        val default = defaultSms()
        val providers = smsProviders(default)
        val sms = c.sms.applies(header.source, default, providers)
        val appMode = if (sms) null else RelayRules.modeFor(
            header.source,
            policy(c, providers).copy(enabled = true, accessGranted = true, listenerConnected = true, verified = true)
        )
        if (!sms && (!c.enabled || appMode == null)) return null
        if (!granted() || sms && !c.sms.localCode && !(c.enabled && c.sms.hasRemote)) return null
        fun skip(reason: String): Capture? {
            record(header.source, if (reason == "手机已解锁") "解锁中，已跳过" else reason, reason)
            return null
        }
        if (posted <= 0 || System.currentTimeMillis() - posted !in -3000L..60_000L) return skip("通知已过期")
        if (!RelayRules.safeHeader(header, c.filters.ongoing)) return skip(when {
            header.summary -> "分组摘要"
            header.ongoing -> "常驻通知"
            else -> "通话或系统通知"
        })
        val remote = c.enabled && c.ready && (!sms || c.sms.hasRemote) &&
            RelayRules.screenAllowed(policy(c, emptySet()), screen())
        if (!remote && (!sms || !c.sms.localCode)) return skip(if (!c.ready) "接收设备不可用" else "手机已解锁")
        return Capture(header, c.revision, generation.get(), clock, if (sms) Mode.FULL else appMode!!,
            sms, sms && remote, if (sms) smsSerial.incrementAndGet() else 0L)
    }

    private fun captureCurrent(c: Capture): Boolean {
        val now = store.read()
        val default = defaultSms()
        return c.revision == now.revision && c.generation == generation.get() && clock - c.received in 0..60_000 &&
            connected && granted() && now.sms.applies(c.header.source, default, smsProviders(default)) &&
            RelayRules.safeHeader(c.header, now.filters.ongoing)
    }

    private fun stillEligible(p: Capture): Boolean {
        val c = store.read()
        if (c.revision != p.revision || generation.get() != p.generation || clock - p.received !in 0..60_000) return false
        return if (p.sms) p.smsNetwork && captureCurrent(p) && c.sms.hasRemote && c.enabled && c.ready &&
            RelayRules.screenAllowed(policy(c, emptySet()), screen())
        else RelayRules.canInspect(p.header, policy(c), screen())
    }

    internal fun offer(capture: Capture, input: MessageInput, avatar: (() -> ByteArray?)? = null) {
        val source = capture.header.source
        val token = UUID.randomUUID().toString()
        // Maintain ordering per notification, without stalling other conversations during a retry.
        synchronized(stateLock) {
            if (capture.generation != generation.get()) return
            val admitted = queue.offer(capture.header.key) {
                try {
                    process(capture, input, avatar, token)
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { record(source, "处理失败", "未能完成转发", capture.received) }
            }
            if (!admitted) record(source, "队列已满", "已有 20 条通知处理中", capture.received)
        }
    }

    private suspend fun process(p: Capture, input: MessageInput, avatar: (() -> ByteArray?)?, id: String) {
        val c = store.read()
        val source = p.header.source
        fun skip(why: String) = record(source, if (why.length > 12) "已跳过" else why, why, p.received)
        fun changed() = skip(when {
            clock - p.received > 60_000 -> "排队超过 60 秒"
            !connected -> "通知监听已断开"
            !granted() -> "通知权限已关闭"
            !RelayRules.screenAllowed(policy(store.read(), emptySet()), screen()) -> "手机已解锁"
            else -> "转发条件已改变"
        })
        if (if (p.sms) !captureCurrent(p) else !stillEligible(p)) return changed()
        if (!RelayRules.isMessageFresh(p.header, input.messageTime, System.currentTimeMillis(), p.sms)) return skip("旧消息未变更")
        c.filters.skip(input)?.let { return skip(it) }
        if (c.filters.duplicates && duplicates.contains(p.header, input, System.currentTimeMillis())) return skip("重复通知")
        val message = if (p.sms) {
            val allowed = stillEligible(p)
            val decision = SmsGuard.decide(c.sms, input, allowed)
            if (decision.transientCode != null && captureCurrent(p)) rememberLocalCode(decision.transientCode, p)
            decision.body ?: return skip(when {
                !allowed && c.enabled && c.sms.hasRemote -> "手机已解锁或转发条件已改变"
                decision.transientCode != null -> "验证码仅供本机复制"
                else -> decision.reason
            })
        } else RelayRules.message(p.mode, input)
        if (!stillEligible(p)) return changed()
        val photo = if (source != "com.tencent.mm") Photo()
            else if (!_view.value.avatar.enabled) Photo(reason = if (_view.value.avatar.origin.isEmpty()) "未配置头像图源" else "头像已关闭")
            else if (!mayUseAvatar(source, p.mode, message)) Photo(reason = "仅提醒，未读取头像")
            else permits.withPermit { privateIcon(p, avatar) }
        if (!stillEligible(p)) return changed()
        val wire = store.envelope(p.revision, message.copy(appLogo = AppLogos.urlFor(source, store.read().logosEnabled, p.sms), privateIcon = photo.icon))
        if (wire == null) {
            if (store.read().revision == p.revision) {
                record(source, "加密失败", "请检查主设备密钥", p.received)
                pauseForKeyProblem(p.revision)
            }
            return
        }
        suspend fun submit(): SubmitResult? = permits.withPermit {
            if (!stillEligible(p)) return@withPermit null
            try {
                transport.send(wire) { cancel ->
                    synchronized(stateLock) {
                        if (!stillEligible(p)) false
                        else { outstanding[id] = Outstanding(false, cancel); true }
                    }
                }
            } finally { synchronized(stateLock) { outstanding.remove(id) } }
        }
        var result = submit() ?: return changed()
        val wait = result.retryAfterMillis
        if (result.kind == SubmitKind.RETRYABLE_REJECT && wait > 0 && clock - p.received + wait < 59_000L) {
            delay(wait)
            result = submit() ?: return changed()
        }
        if (result.kind == SubmitKind.ACCEPTED) {
            val wallNow = System.currentTimeMillis()
            duplicates.record(p.header, input, wallNow)
            store.saveDedupEntries(duplicates.snapshot(wallNow))
        }
        if (store.read().revision != p.revision || generation.get() != p.generation) return
        setLast(result.kind.asRelayStatus(), clock - p.received)
        val accepted = result.kind == SubmitKind.ACCEPTED
        val (status, detail) = when (result.kind) {
            SubmitKind.ACCEPTED -> when {
                !p.sms && p.mode == Mode.FULL && message == RelayRules.generic ->
                    "仅提醒" to if (input.text.isBlank()) "通知未提供正文" else "已隐藏敏感内容"
                else -> "已提交" to when {
                    p.sms -> "按短信规则已提交至 Bark"
                    p.mode == Mode.FULL -> "按「全文」已提交至 Bark"
                    else -> "按「仅提醒」已提交至 Bark（仅提示有新通知）"
                }
            }
            SubmitKind.UNCERTAIN -> "结果未知" to "网络超时或响应异常，未重复发送"
            SubmitKind.RETRYABLE_REJECT -> "发送受限" to "推送服务限制了发送频率"
            else -> "未提交" to "推送服务拒绝请求，请检查设备 Key"
        }
        val avatarNote = if (photo.icon != null) "取图：成功\n上传：成功\n提交：" +
            (if (accepted) "已受理\n头像显示：请在接收端确认" else "未确认") else photo.reason
        record(source, status, detail, p.received, avatarNote, accepted)
    }

    private fun privateIcon(capture: Capture, supply: (() -> ByteArray?)?): Photo {
        if (!stillEligible(capture)) return Photo()
        val settings = store.avatar()?.takeIf { it.enabled } ?: return Photo(reason = "头像服务未启用")
        val copy = runCatching { supply?.invoke() }.getOrNull() ?: return Photo(reason = "未取得可用头像，已回退")
        val id = UUID.randomUUID().toString()
        try {
            val icon = avatarTransport.put(settings, copy) { cancel ->
                synchronized(stateLock) {
                    if (!stillEligible(capture)) false
                    else { outstanding[id] = Outstanding(false, cancel); true }
                }
            }
            return Photo(icon, if (icon == null) "已取图，上传失败，已回退" else null)
        } finally {
            copy.fill(0)
            synchronized(stateLock) { outstanding.remove(id) }
        }
    }

    suspend fun saveAvatar(origin: String, credential: String, enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        val result = store.setAvatar(origin, credential, enabled)
        if (result) cancelPending(false)
        refresh()
        result
    }

    suspend fun forgetAvatar(): Boolean = withContext(Dispatchers.IO) {
        val result = store.forgetAvatar()
        cancelPending(false)
        refresh()
        result
    }

    suspend fun sendSyntheticAvatar(): String = withContext(Dispatchers.IO) {
        val c = store.read()
        val target = c.book.selectedForDelivery()
            ?: return@withContext "请先选择接收设备。"
        val settings = store.avatar() ?: return@withContext "先保存自己的 HTTPS 图源。"
        val image = NoticeAvatar.synthetic() ?: return@withContext "不能生成合成图，请再试。"
        val id = UUID.randomUUID().toString()
        val start = clock
        fun register(cancel: () -> Unit): Boolean = synchronized(stateLock) {
            if (store.read().revision != c.revision || store.read().book.selectedForDelivery()?.id != target.id) false
            else { outstanding[id] = Outstanding(false, cancel); true }
        }
        try {
            val icon = avatarTransport.put(settings, image, ::register)
                ?: run {
                    record("", "头像上传失败", "请检查图源地址、网络和上传密钥", start, "测试图：已生成\n上传：失败\n提交：未发送")
                    return@withContext "测试图上传失败，请检查图源"
                }
            val wire = store.probeEnvelope(target.id, target.keyVersion,
                DisplayMessage("Quiet Relay · 合成头像", "这张双环标记是测试图，请在收件设备确认是否显示。", privateIcon = icon))
                ?: return@withContext "设备已切换或密钥不可用。"
            val result = transport.send(wire, ::register)
            val ok = result.kind == SubmitKind.ACCEPTED
            val message = if (ok) "已提交，请在接收端查看图标" else "测试未确认，请检查设备和网络"
            record("", if (ok) "头像测试已提交" else "头像测试未确认", message, start,
                "测试图：已生成\n上传：成功\n提交：" + (if (ok) "已受理\n头像显示：请在接收端确认" else "未确认"), ok)
            message
        } finally {
            image.fill(0)
            synchronized(stateLock) { outstanding.remove(id) }
        }
    }

    private fun rememberLocalCode(code: String, capture: Capture) {
        val entry = LocalCode(code, clock, capture.header.source)
        synchronized(stateLock) {
            if (!captureCurrent(capture) || !store.read().sms.localCode || capture.smsSerial <= latestLocalSerial) return
            latestLocalSerial = capture.smsSerial
            localCode = entry
            _view.update { it.copy(hasLocalSmsCode = true) }
        }
        scope.launch {
            delay(90_000L)
            synchronized(stateLock) {
                if (localCode === entry) clearLocalCode()
            }
        }
    }

    private fun clearLocalCode() {
        synchronized(stateLock) {
            localCode = null
            _view.update { it.copy(hasLocalSmsCode = false) }
        }
    }

    fun copyLocalSmsCode(): Boolean {
        if (!granted() || screen().deviceLocked != false) return false
        synchronized(stateLock) {
            val entry = localCode ?: return false
            val prefs = store.read().sms
            val default = defaultSms()
            if (clock - entry.savedAt !in 0..90_000L || !prefs.localCode || !prefs.applies(entry.source, default, smsProviders(default))) {
                clearLocalCode()
                return false
            }
            val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
            val clip = ClipData.newPlainText("Quiet Relay", entry.digits)
            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
            val copied = runCatching { clipboard.setPrimaryClip(clip) }.isSuccess
            if (copied) clearLocalCode()
            return copied
        }
    }

    suspend fun setSms(ordinary: Boolean, local: Boolean, transmit: Boolean, limited: Boolean): Boolean = withContext(Dispatchers.IO) {
        val old = store.read().sms
        val provider = defaultSms()
        if (limited && old.provider != provider) return@withContext false
        val senders = if (limited) old.senders.joinToString("\n") else ""
        val config = SmsGuard.configuration(provider, senders, ordinary, local, transmit, limited) ?: return@withContext false
        if (config == old) return@withContext true
        val result = store.setSms(config)
        clearLocalCode()
        cancelPending(false)
        refresh()
        result
    }

    suspend fun setFilters(value: FilterOptions): Boolean = withContext(Dispatchers.IO) {
        if (value == store.read().filters) return@withContext true
        val result = store.setFilters(value)
        clearLocalCode()
        cancelPending(false)
        refresh()
        result
    }

    private fun pauseForKeyProblem(revision: Long) {
        if (store.read().revision == revision) {
            store.enable(revision, false)
            cancelPending(true)
            refresh()
            setLast(RelayStatus.KEY_PROBLEM)
        }
    }

    private fun cancelPending(includeManual: Boolean) {
        synchronized(stateLock) {
            generation.incrementAndGet()
            val cancelled = queue.cancel()
            outstanding.entries.removeAll {
                if (includeManual || !it.value.manual) { it.value.cancel(); true } else false
            }
            if (cancelled > 0) record("app.quietrelay.android", "已取消待发任务", "转发条件改变，已停止处理 $cancelled 项")
        }
    }

    private fun setLast(status: RelayStatus, millis: Long? = null) {
        _view.update { it.copy(last = LastResult(status, millis)) }
    }
    fun clearStatus() {
        _view.update { it.copy(last = LastResult(RelayStatus.NONE), history = emptyList()) }
        store.saveHistory(emptyList())
    }

    fun previewCredentials(id: String): DeviceCredentials? = store.previewCredentials(id)
    fun revealCredentials(id: String): DeviceCredentials? = store.readCredentials(id)
    fun copySecret(value: String): Boolean {
        if (value.isBlank()) return false
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
        val clip = ClipData.newPlainText("Quiet Relay", value)
        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        return runCatching { clipboard.setPrimaryClip(clip) }.isSuccess
    }

    suspend fun saveDevice(id: String?, route: RelayTarget, name: String, deviceKey: String?, key: String?): SaveDeviceResult =
        withContext(Dispatchers.IO) {
            val before = store.read()
            val result = store.saveDevice(id, route, name, deviceKey, key)
            finishDeviceChange(before)
            result
        }

    suspend fun forgetDevice(id: String): Boolean = withContext(Dispatchers.IO) {
        val before = store.read()
        val ok = store.forget(id)
        finishDeviceChange(before)
        ok
    }

    suspend fun choosePrimary(id: String): Boolean = withContext(Dispatchers.IO) {
        val before = store.read()
        val ok = store.choosePrimary(id)
        finishDeviceChange(before)
        ok
    }

    suspend fun setAvailable(id: String, value: Boolean): Boolean = withContext(Dispatchers.IO) {
        val before = store.read()
        val ok = store.available(id, value)
        finishDeviceChange(before)
        ok
    }

    private fun finishDeviceChange(before: RelayConfig) {
        val now = store.read()
        if (before.revision != now.revision || before.enabled && !now.enabled) {
            cancelPending(false)
            setLast(RelayStatus.NONE)
        }
        refreshCredentials()
        refresh()
    }

    suspend fun setEnabled(value: Boolean): Boolean = withContext(Dispatchers.IO) {
        refresh()
        if (value && (store.read().primary?.id in _view.value.credentialIssues || !_view.value.granted || !connected ||
                store.read().let {
                    it.filterMode == FilterMode.ALLOWLIST && it.rules.isEmpty() && (!it.sms.hasRemote || it.sms.provider != defaultSms())
                })) return@withContext false
        val ok = store.enable(store.read().revision, value)
        cancelPending(false)
        refresh()
        if (!value) setLast(RelayStatus.PAUSED)
        ok
    }

    suspend fun setFilterMode(mode: FilterMode): Boolean = withContext(Dispatchers.IO) {
        if (store.read().filterMode == mode) return@withContext true
        val ok = store.setFilterMode(mode)
        cancelPending(false)
        refresh()
        ok
    }

    suspend fun setBlockedApp(source: String, blocked: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (RelayRules.blocked(source, systemBlocklist())) return@withContext false
        if ((source in store.read().blockedApps) == blocked) return@withContext true
        val ok = store.setBlockedApp(source, blocked)
        cancelPending(false)
        refresh()
        ok
    }

    suspend fun setLockOnly(value: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (value == store.read().lockedOnly) return@withContext true
        val ok = store.lockedOnly(value)
        cancelPending(false)
        refresh()
        ok
    }

    suspend fun setLogos(value: Boolean): Boolean = withContext(Dispatchers.IO) {
        val ok = store.logos(value)
        refresh()
        ok
    }

    suspend fun setRule(source: String, mode: Mode?): Boolean = withContext(Dispatchers.IO) {
        if (mode != null && RelayRules.blocked(source, systemBlocklist())) return@withContext false
        if (store.read().rules[source] == mode) return@withContext true
        val ok = store.setRule(source, mode)
        cancelPending(false)
        refresh()
        ok
    }

    suspend fun sendTest(id: String): String = withContext(Dispatchers.IO) {
        val d = store.read().book.find(id)?.takeIf { it.available } ?: return@withContext "请先启用这台设备"
        val wire = store.probeEnvelope(id, d.keyVersion, DisplayMessage("Quiet Relay", "测试通知已到达"))
            ?: return@withContext "密钥不可用，请重新设置"
        val start = clock
        val token = UUID.randomUUID().toString()
        try {
            val result = transport.send(wire) { cancel ->
                synchronized(stateLock) {
                    val current = store.read().book.find(id)
                    if (current?.keyVersion != d.keyVersion || !current.available) false
                    else { outstanding[token] = Outstanding(true, cancel); true }
                }
            }
            val accepted = result.kind == SubmitKind.ACCEPTED
            val msg = when (result.kind) {
                SubmitKind.ACCEPTED -> "测试已提交，请在设备上查看"
                SubmitKind.UNCERTAIN -> "测试结果未知，请检查网络"
                else -> "测试被拒绝，请检查设备 Key"
            }
            record("", if (accepted) "测试已提交" else "测试未确认", msg, start, success = accepted)
            msg
        } finally { synchronized(stateLock) { outstanding.remove(token) } }
    }

    @Suppress("DEPRECATION")
    suspend fun options(): List<AppOption> = withContext(Dispatchers.IO) {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val pm = context.packageManager
        val nativeSms = defaultSms()
        smsCandidates = runCatching {
            pm.queryBroadcastReceivers(Intent(Telephony.Sms.Intents.SMS_DELIVER_ACTION), 0)
                .mapNotNull { it.activityInfo?.packageName }.toSet()
        }.getOrDefault(emptySet())
        val sms = smsCandidates + setOfNotNull(nativeSms)
        val discovered = runCatching { pm.queryIntentActivities(intent, 0) }.getOrDefault(emptyList())
            .mapNotNull { entry ->
                val pkg = entry.activityInfo?.packageName ?: return@mapNotNull null
                if (SourcePolicy.isSelf(pkg)) null else AppOption(entry.loadLabel(pm).toString(), pkg, SourcePolicy.classify(pkg, sms), pkg == nativeSms)
            }
        fun independentOption(pkg: String): AppOption {
            val name = runCatching { pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString() }
                .getOrDefault(if (pkg == nativeSms) "系统默认短信应用" else pkg)
            return AppOption(name, pkg, SourcePolicy.classify(pkg, sms), pkg == nativeSms)
        }
        val cfg = store.read()
        val recentSources = _view.value.history.map { it.source }.filter { it.isNotBlank() }
        val known = (discovered + (sms + cfg.rules.keys + cfg.blockedApps + recentSources).filterNot(SourcePolicy::isSelf).map(::independentOption))
            .distinctBy { it.pkg }
        val hasPrimaryMms = known.any { it.pkg == "com.android.mms" }
        val deduped = if (hasPrimaryMms) known.filterNot { it.pkg == "com.android.mms.service" } else known
        val visible = if (deduped.none { it.limit == SourceLimit.SMS }) deduped + AppOption("短信", "", SourceLimit.SMS) else deduped
        visible.sortedWith(compareByDescending<AppOption> { it.defaultSms }.thenBy { it.name.lowercase() })
    }

    private fun SubmitKind.asRelayStatus() = when (this) {
        SubmitKind.ACCEPTED -> RelayStatus.SENT
        SubmitKind.REJECTED, SubmitKind.RETRYABLE_REJECT -> RelayStatus.REJECTED
        SubmitKind.UNCERTAIN -> RelayStatus.UNCERTAIN
    }
}
