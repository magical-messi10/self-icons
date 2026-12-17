package app.quietrelay.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.quietrelay.android.core.*
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

data class RelayConfig(
    val revision: Long = 0, val book: DeviceBook = DeviceBook(), val enabled: Boolean = false,
    val lockedOnly: Boolean = true, val rules: Map<String, Mode> = emptyMap(),
    val logosEnabled: Boolean = false, val sms: SmsPreferences = SmsPreferences(),
    val filters: FilterOptions = FilterOptions(),
    val filterMode: FilterMode = FilterMode.ALLOWLIST,
    val blockedApps: Set<String> = emptySet()
) {
    val hasForwardingRules: Boolean get() = filterMode != FilterMode.ALLOWLIST || rules.isNotEmpty() || sms.hasRemote
    val primary: Destination? get() = book.primary
    val target: RelayTarget? get() = primary?.route
    val verified: Boolean get() = book.selectedForDelivery()?.verified == true
    val ready: Boolean get() = book.selectedForDelivery() != null
}

enum class SaveDeviceResult { SAVED, INVALID, DUPLICATE, UNAVAILABLE }
data class DeviceCredentials(val routeKey: String, val contentKey: String)

internal class RelayStore(context: Context) {
    private val prefs = context.getSharedPreferences("relay_v1", Context.MODE_PRIVATE)
    private val vault = LocalVault()
    private val pkgShape = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")
    private val nameStyle = Regex("[\\p{Cc}\\p{Cf}]")
    private val bookKey = "device_book_v2"
    private var blobs: Map<String, String> = emptyMap()
    private var current: RelayConfig = load()

    @Synchronized fun read(): RelayConfig = current

    private fun load(): RelayConfig {
        val revision = prefs.getLong("revision", 0)
        val rules = runCatching {
            val j = JSONObject(prefs.getString("rules", "{}") ?: "{}")
            j.keys().asSequence().take(120).mapNotNull { key ->
                if (!pkgShape.matches(key)) null else runCatching { key to Mode.valueOf(j.getString(key)) }.getOrNull()
            }.toMap()
        }.getOrDefault(emptyMap())
        val lockedOnly = prefs.getBoolean("locked_only", true)
        val logos = prefs.getBoolean("logos_enabled", false)
        val book = prefs.getString(bookKey, null)?.let { json ->
            runCatching {
                val root = JSONObject(json)
                val rows = root.getJSONArray("devices")
                val decoded = (0 until rows.length().coerceAtMost(DeviceBook.Limit)).map { index ->
                    val row = rows.getJSONObject(index)
                    val device = Destination(row.getString("id"), RelayTarget.valueOf(row.getString("route")),
                        row.getString("name"), row.getLong("keyVersion"), row.getBoolean("available"),
                        row.getBoolean("locked"), row.getBoolean("unlocked"))
                    device to row.getString("vault")
                }
                val unique = decoded.distinctBy { it.first.id }
                blobs = unique.associate { it.first.id to it.second }
                DeviceBook(unique.map { it.first },
                    root.optString("primary").takeIf { id -> unique.any { it.first.id == id } })
            }.getOrElse { DeviceBook() }
        } ?: migrateLegacy()
        val sms = readSms()
        val filters = readFilters()
        val filterMode = prefs.getString("filter_mode", null)?.let {
            runCatching { FilterMode.valueOf(it) }.getOrNull()
        } ?: FilterMode.ALLOWLIST
        val blockedApps = runCatching {
            val arr = JSONArray(prefs.getString("blocked_apps", "[]") ?: "[]")
            (0 until arr.length().coerceAtMost(240)).mapNotNull { idx ->
                arr.optString(idx).takeIf(pkgShape::matches)
            }.toSet()
        }.getOrDefault(emptySet())
        val hasRules = filterMode != FilterMode.ALLOWLIST || rules.isNotEmpty() || sms.hasRemote
        return RelayConfig(revision, book, book.selectedForDelivery() != null && hasRules &&
            filters != null && prefs.getBoolean("enabled", false), lockedOnly, rules, logos, sms,
            filters ?: FilterOptions(), filterMode, blockedApps)
    }

    private fun migrateLegacy(): DeviceBook {
        val routeName = prefs.getString("target", null) ?: return DeviceBook()
        val route = runCatching { RelayTarget.valueOf(routeName) }.getOrNull() ?: return DeviceBook()
        val earlierVault = prefs.getString("vault", null) ?: return DeviceBook()
        val device = Destination("legacy-device", route, defaultName(route), lockedChecked =
            prefs.getBoolean("verified_locked", false), unlockedChecked = prefs.getBoolean("verified_unlocked", false))
        val book = DeviceBook(listOf(device), device.id)
        val oldBlobs = mapOf(device.id to earlierVault)
        val ok = prefs.edit().putString(bookKey, encodeBook(book, oldBlobs))
            .remove("target").remove("vault").remove("verified_locked").remove("verified_unlocked").commit()
        if (ok) {
            blobs = oldBlobs
            return book
        }
        // Do not delete or decrypt the legacy record if migration storage fails.
        return DeviceBook()
    }

    private fun defaultName(route: RelayTarget): String = if (route == RelayTarget.PHONE) "iPhone" else "Apple Watch"

    private fun encodeBook(book: DeviceBook, secrets: Map<String, String>): String {
        val entries = JSONArray()
        book.devices.forEach { d ->
            entries.put(JSONObject().put("id", d.id).put("route", d.route.name)
                .put("name", d.name).put("keyVersion", d.keyVersion).put("available", d.available)
                .put("locked", d.lockedChecked).put("unlocked", d.unlockedChecked)
                .put("vault", secrets.getValue(d.id)))
        }
        return JSONObject().put("devices", entries).put("primary", book.primaryId ?: "").toString()
    }

    private fun persistBook(book: DeviceBook, nextBlobs: Map<String, String> = blobs,
        invalidateDelivery: Boolean = false, enabled: Boolean = current.enabled): Boolean {
        val next = current.copy(book = book, revision = current.revision + if (invalidateDelivery) 1 else 0,
            enabled = enabled && book.selectedForDelivery() != null && current.hasForwardingRules)
        val ok = prefs.edit().putString(bookKey, encodeBook(book, nextBlobs))
            .putBoolean("enabled", next.enabled).putLong("revision", next.revision).commit()
        if (ok) { current = next; blobs = nextBlobs }
        else { current = current.copy(enabled = false) }
        return ok
    }

    @Synchronized fun saveDevice(id: String?, route: RelayTarget, rawName: String,
        newDeviceKey: String?, newContentKey: String?): SaveDeviceResult {
        val prior = id?.let(current.book::find)
        if (id != null && prior == null || id == null && current.book.devices.size >= DeviceBook.Limit) return SaveDeviceResult.UNAVAILABLE
        val name = rawName.replace(nameStyle, "").trim().take(36).ifBlank { defaultName(route) }
        if (prior != null && newDeviceKey == null && newContentKey == null && prior.route == route) {
            val book = current.book.save(prior.copy(name = name)) ?: return SaveDeviceResult.UNAVAILABLE
            return if (persistBook(book)) SaveDeviceResult.SAVED else SaveDeviceResult.UNAVAILABLE
        }
        val previous = prior?.let { openCredentials(it.id) }
        val routeKey = if (newDeviceKey != null) BarkCodec.parseRouteKey(newDeviceKey) ?: return SaveDeviceResult.INVALID else previous?.optString("d").orEmpty()
        val contentKey = newContentKey ?: previous?.optString("c").orEmpty()
        if (!BarkCodec.validRouteKey(routeKey) || !BarkCodec.validContentKey(contentKey)) return SaveDeviceResult.INVALID
        if (current.book.devices.any { it.id != id && openCredentials(it.id)?.optString("d") == routeKey })
            return SaveDeviceResult.DUPLICATE
        val credentialsChanged = prior == null || prior.route != route ||
            previous?.optString("d") != routeKey || previous?.optString("c") != contentKey
        val device = when {
            prior == null -> Destination(UUID.randomUUID().toString(), route, name)
            credentialsChanged -> prior.rotated(route, name)
            else -> prior.copy(name = name)
        }
        val nextBlobs = if (credentialsChanged) {
            val sealed = runCatching { vault.seal(JSONObject().put("d", routeKey).put("c", contentKey).toString()) }
                .getOrNull() ?: return SaveDeviceResult.UNAVAILABLE
            blobs + (device.id to sealed)
        } else blobs
        val newBook = current.book.save(device) ?: return SaveDeviceResult.UNAVAILABLE
        val changedPrimary = credentialsChanged && prior?.id == current.book.primaryId
        val changedDelivery = changedPrimary || current.book.primaryId != newBook.primaryId
        return if (persistBook(newBook, nextBlobs, changedDelivery, current.enabled && !changedPrimary))
            SaveDeviceResult.SAVED else SaveDeviceResult.UNAVAILABLE
    }

    @Synchronized fun choosePrimary(id: String): Boolean {
        val book = current.book.select(id) ?: return false
        if (current.book.primaryId == id) return true
        return persistBook(book, invalidateDelivery = true)
    }

    @Synchronized fun available(id: String, value: Boolean): Boolean {
        val d = current.book.find(id) ?: return false
        if (d.available == value) return true
        val probablyPrimary = current.book.primaryId == id
        val book = current.book.save(d.copy(available = value)) ?: return false
        return persistBook(book, invalidateDelivery = probablyPrimary, enabled = current.enabled && (!probablyPrimary || value))
    }

    @Synchronized fun forget(id: String): Boolean {
        if (current.book.find(id) == null) return false
        val primary = current.book.primaryId == id
        val removed = current.book.remove(id)
        val nextBook = if (primary) {
            removed.devices.firstOrNull { it.available }?.let { removed.select(it.id) } ?: removed
        } else removed
        return persistBook(nextBook, blobs - id, invalidateDelivery = primary, enabled = current.enabled && !primary)
    }

    @Synchronized fun markVerified(id: String, version: Long, state: PhoneState): Boolean {
        val d = current.book.find(id)?.takeIf { it.keyVersion == version } ?: return false
        val changed = if (state == PhoneState.LOCKED) d.copy(lockedChecked = true) else d.copy(unlockedChecked = true)
        val book = current.book.save(changed) ?: return false
        return persistBook(book)
    }

    @Synchronized fun enable(expectedRevision: Long, enabled: Boolean): Boolean {
        if (current.revision != expectedRevision || enabled && (!current.ready || !current.hasForwardingRules)) return false
        return update(current.copy(enabled = enabled), prefs.edit().putBoolean("enabled", enabled))
    }

    @Synchronized fun lockedOnly(value: Boolean): Boolean =
        update(current.copy(lockedOnly = value), prefs.edit().putBoolean("locked_only", value))

    @Synchronized fun logos(value: Boolean): Boolean {
        if (!prefs.edit().putBoolean("logos_enabled", value).commit()) return false
        current = current.copy(logosEnabled = value)
        return true
    }

    @Synchronized fun credentialIssues(): Set<String> = current.book.devices.filter { d ->
        val keys = openCredentials(d.id)
        keys == null || !BarkCodec.validRouteKey(keys.optString("d")) ||
            !BarkCodec.validContentKey(keys.optString("c"))
    }.mapTo(mutableSetOf()) { it.id }

    @Synchronized fun setFilters(value: FilterOptions): Boolean {
        if (!value.valid()) return false
        if (value == current.filters) return true
        val sealed = runCatching {
            vault.seal(JSONObject().put("ads", value.ads).put("duplicates", value.duplicates)
                .put("ongoing", value.ongoing).put("keywords", JSONArray(value.keywords.toList()))
                .put("blockedSenders", JSONArray(value.blockedSenders.toList())).toString())
        }.getOrNull() ?: return false
        return update(current.copy(filters = value), prefs.edit().putString("filters_v1", sealed))
    }

    private fun readFilters(): FilterOptions? {
        val record = prefs.getString("filters_v1", null) ?: return FilterOptions()
        return runCatching {
            val json = JSONObject(vault.open(record))
            fun entries(key: String): Set<String> {
                val list = json.getJSONArray(key)
                return (0 until list.length()).mapTo(mutableSetOf()) { list.getString(it) }
            }
            FilterOptions(json.getBoolean("ads"), json.getBoolean("duplicates"), json.getBoolean("ongoing"),
                entries("keywords"), entries("blockedSenders")).takeIf { it.valid() }
        }.getOrNull()
    }

    @Synchronized fun setRule(source: String, mode: Mode?): Boolean {
        if (!pkgShape.matches(source) || source !in current.rules && current.rules.size >= 120) return false
        val rules = current.rules.toMutableMap()
        if (mode == null) rules.remove(source) else rules[source] = mode
        val serialized = JSONObject().also { obj -> rules.forEach { (k, v) -> obj.put(k, v.name) } }
        val change = prefs.edit().putString("rules", serialized.toString())
        val hasForwardingRules = current.filterMode != FilterMode.ALLOWLIST || rules.isNotEmpty() || current.sms.hasRemote
        if (!hasForwardingRules) change.putBoolean("enabled", false)
        return update(current.copy(rules = rules, enabled = current.enabled && hasForwardingRules), change)
    }

    @Synchronized fun setFilterMode(mode: FilterMode): Boolean {
        if (current.filterMode == mode) return true
        val hasForwardingRules = mode != FilterMode.ALLOWLIST || current.rules.isNotEmpty() || current.sms.hasRemote
        val enabled = current.enabled && hasForwardingRules
        return update(current.copy(filterMode = mode, enabled = enabled),
            prefs.edit().putString("filter_mode", mode.name).putBoolean("enabled", enabled))
    }

    @Synchronized fun setBlockedApp(source: String, blocked: Boolean): Boolean {
        if (!pkgShape.matches(source) || blocked && source !in current.blockedApps && current.blockedApps.size >= 240) return false
        val next = current.blockedApps.toMutableSet()
        if (blocked) next.add(source) else next.remove(source)
        val arr = JSONArray().also { a -> next.forEach(a::put) }
        return update(current.copy(blockedApps = next), prefs.edit().putString("blocked_apps", arr.toString()))
    }

    @Synchronized fun setSms(value: SmsPreferences): Boolean {
        val provider = value.provider ?: return false
        val checked = SmsGuard.configuration(provider, value.senders.joinToString("\n"),
            value.ordinaryText, value.localCode, value.encryptedCode, value.limited) ?: return false
        val sealed = runCatching {
            val names = JSONArray()
            checked.senders.forEach(names::put)
            vault.seal(JSONObject().put("provider", provider).put("senders", names)
                .put("ordinary", checked.ordinaryText).put("local", checked.localCode)
                .put("limited", checked.limited).put("encrypted", checked.encryptedCode).toString())
        }.getOrNull() ?: return false
        val enabled = current.enabled && (current.filterMode != FilterMode.ALLOWLIST || current.rules.isNotEmpty() || checked.hasRemote)
        return update(current.copy(sms = checked, enabled = enabled),
            prefs.edit().putString("sms_scope_v1", sealed).putBoolean("enabled", enabled))
    }

    private fun readSms(): SmsPreferences = prefs.getString("sms_scope_v1", null)?.let { record ->
        runCatching {
            val decoded = JSONObject(vault.open(record))
            val array = decoded.getJSONArray("senders")
            if (array.length() > 10) SmsPreferences()
            else SmsGuard.configuration(decoded.getString("provider"),
                (0 until array.length()).joinToString("\n") { array.getString(it) },
                decoded.getBoolean("ordinary"), decoded.getBoolean("local"), decoded.getBoolean("encrypted"), decoded.optBoolean("limited", array.length() > 0))
                ?: SmsPreferences()
        }.getOrDefault(SmsPreferences())
    } ?: SmsPreferences()

    @Synchronized fun avatar(): AvatarSettings? =
        prefs.getString("avatar_scope_v1", null)?.let { blob -> runCatching {
            val decoded = JSONObject(vault.open(blob))
            AvatarSettings.parse(decoded.getString("origin"), decoded.getString("upload"),
                decoded.getBoolean("enabled"))
        }.getOrNull() }

    @Synchronized fun setAvatar(origin: String, credential: String, enabled: Boolean): Boolean {
        val old = avatar()
        val key = credential.ifBlank { old?.uploadKey.orEmpty() }
        // Reusing a stored upload token for a different host could expose that token.
        val parsed = AvatarSettings.parse(origin, key, enabled) ?: return false
        if (credential.isBlank() && old?.origin != parsed.origin) return false
        val sealed = runCatching {
            vault.seal(JSONObject().put("origin", parsed.origin.toString())
                .put("upload", parsed.uploadKey).put("enabled", parsed.enabled).toString())
        }.getOrNull() ?: return false
        return update(current, prefs.edit().putString("avatar_scope_v1", sealed))
    }

    @Synchronized fun forgetAvatar(): Boolean = update(current, prefs.edit().remove("avatar_scope_v1"))

    private fun update(next: RelayConfig, e: android.content.SharedPreferences.Editor): Boolean {
        val advanced = next.copy(revision = current.revision + 1)
        val ok = e.putLong("revision", advanced.revision).commit()
        current = if (ok) advanced else current.copy(enabled = false)
        return ok
    }

    @Synchronized fun envelope(revision: Long, content: DisplayMessage): String? {
        if (current.revision != revision || !current.enabled) return null
        return current.book.selectedForDelivery()?.let { encodeFor(it, content) }
    }

    @Synchronized fun probeEnvelope(id: String, keyVersion: Long, content: DisplayMessage): String? =
        current.book.find(id)?.takeIf { it.keyVersion == keyVersion }?.let { encodeFor(it, content) }

    @Synchronized fun previewCredentials(id: String): DeviceCredentials? {
        val keys = openCredentials(id) ?: return null
        val routeKey = keys.optString("d").takeIf(BarkCodec::validRouteKey) ?: return null
        val contentKey = keys.optString("c").takeIf(BarkCodec::validContentKey) ?: return null
        return DeviceCredentials(maskSecret(routeKey), maskSecret(contentKey))
    }

    @Synchronized fun readCredentials(id: String): DeviceCredentials? {
        val keys = openCredentials(id) ?: return null
        val routeKey = keys.optString("d").takeIf(BarkCodec::validRouteKey) ?: return null
        val contentKey = keys.optString("c").takeIf(BarkCodec::validContentKey) ?: return null
        return DeviceCredentials(routeKey, contentKey)
    }

    private fun maskSecret(value: String): String =
        if (value.length <= 8) "•".repeat(value.length) else value.take(4) + "••••" + value.takeLast(4)

    @Synchronized fun dedupKey(): ByteArray {
        prefs.getString("dedup_hmac_key_v1", null)?.let { sealed ->
            runCatching { Base64.getDecoder().decode(vault.open(sealed)) }
                .getOrNull()?.takeIf { it.size == 32 }?.let { return it }
        }
        val fresh = ByteArray(32).also(SecureRandom()::nextBytes)
        runCatching { vault.seal(Base64.getEncoder().encodeToString(fresh)) }
            .getOrNull()?.let { prefs.edit().putString("dedup_hmac_key_v1", it).commit() }
        return fresh
    }

    @Synchronized fun loadDedupEntries(now: Long): List<Pair<String, Long>> = runCatching {
        val arr = JSONArray(prefs.getString("dedup_entries_v1", "[]") ?: "[]")
        (0 until arr.length().coerceAtMost(512)).mapNotNull { idx ->
            val row = arr.optJSONArray(idx) ?: return@mapNotNull null
            val token = row.optString(0).takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val ts = row.optLong(1, 0L)
            if (ts > 0L && now - ts in 0L until 86_400_000L) token to ts else null
        }
    }.getOrDefault(emptyList())

    @Synchronized fun saveDedupEntries(entries: List<Pair<String, Long>>) {
        val arr = JSONArray()
        entries.takeLast(512).forEach { (token, ts) ->
            arr.put(JSONArray().put(token).put(ts))
        }
        prefs.edit().putString("dedup_entries_v1", arr.toString()).apply()
    }

    @Synchronized fun loadHistory(): List<ActivityEntry> = runCatching {
        val arr = JSONArray(prefs.getString("activity_history_v1", "[]") ?: "[]")
        (0 until arr.length().coerceAtMost(60)).mapNotNull { idx ->
            val row = arr.optJSONObject(idx) ?: return@mapNotNull null
            ActivityEntry(
                source = row.optString("source"),
                at = row.optLong("at", 0L),
                result = row.optString("result"),
                details = row.optString("details"),
                millis = if (row.has("millis")) row.optLong("millis") else null,
                avatar = row.optString("avatar").takeIf { row.has("avatar") && it.isNotBlank() },
                success = row.optBoolean("success", false)
            )
        }
    }.getOrDefault(emptyList())

    @Synchronized fun saveHistory(entries: List<ActivityEntry>) {
        val arr = JSONArray()
        entries.take(60).forEach { item ->
            val obj = JSONObject().put("source", item.source).put("at", item.at)
                .put("result", item.result).put("details", item.details).put("success", item.success)
            item.millis?.let { obj.put("millis", it) }
            item.avatar?.let { obj.put("avatar", it) }
            arr.put(obj)
        }
        prefs.edit().putString("activity_history_v1", arr.toString()).apply()
    }

    private fun openCredentials(id: String): JSONObject? = blobs[id]?.let { stored ->
        runCatching { JSONObject(vault.open(stored)) }.getOrNull()
    }

    private fun encodeFor(target: Destination, content: DisplayMessage): String? {
        val counter = prefs.getInt("nonce_counter", 0)
        val prefix = prefs.getString("nonce_prefix", null) ?: Nonces.prefix()
        if (counter !in 0 until Nonces.limit) return null
        return runCatching {
            val iv = Nonces.encode(prefix, counter)
            val keys = openCredentials(target.id) ?: return null
            // One monotonically increasing nonce space across all profiles, including migrated ones.
            if (!prefs.edit().putString("nonce_prefix", prefix).putInt("nonce_counter", counter + 1).commit()) return null
            BarkCodec.encode(keys.getString("d"), keys.getString("c"), iv, content)
        }.getOrNull()
    }
}

private class LocalVault {
    private val alias = "quietrelay.device.config.v1"
    private fun cipherKey(allowCreate: Boolean): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val current = ks.getKey(alias, null) as? SecretKey
        if (current != null) return current
        check(allowCreate)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
        }.generateKey()
    }
    fun seal(value: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, cipherKey(true))
        val clear = value.toByteArray(Charsets.UTF_8)
        return try {
            Base64.getEncoder().encodeToString(c.iv + c.doFinal(clear))
        } finally { clear.fill(0) }
    }
    fun open(value: String): String {
        val bytes = Base64.getDecoder().decode(value)
        require(bytes.size >= 28)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, cipherKey(false), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        val clear = c.doFinal(bytes, 12, bytes.size - 12)
        return try { String(clear, Charsets.UTF_8) } finally { clear.fill(0) }
    }
}
