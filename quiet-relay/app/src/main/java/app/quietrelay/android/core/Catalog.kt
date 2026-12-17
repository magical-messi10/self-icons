package app.quietrelay.android.core

enum class SourceLimit { NONE, SMS, SENSITIVE, SYSTEM }

/** Runtime SMS metadata, not a guess at any device brand or model. */
object SourcePolicy {
    private val sensitive = listOf("alipay", "unionpay", ".bank", "bank.", "mobilebank", "ebank",
        "wallet", "paypal", "payment", "icbc", "cmbchina", "ccb", "95599")
    internal val knownSms = setOf("com.android.mms", "com.android.mms.service", "com.android.messaging", "com.google.android.apps.messaging")
    private val coreSystem = setOf("android", "com.android.systemui", "com.android.phone",
        "com.android.dialer", "com.google.android.dialer", "com.android.providers.telephony")
    fun isSelf(packageName: String) = packageName.startsWith("app.quietrelay.")
    fun classify(packageName: String, systemSms: Set<String>): SourceLimit = when {
        packageName in systemSms || packageName in knownSms -> SourceLimit.SMS
        packageName.isBlank() || isSelf(packageName) || packageName in coreSystem -> SourceLimit.SYSTEM
        sensitive.any(packageName.lowercase()::contains) -> SourceLimit.SENSITIVE
        else -> SourceLimit.NONE
    }
}

/** Public, sanitized application marks only. No user-provided URLs, contacts or uploads. */
object AppLogos {
    private const val base = "https://raw.githubusercontent.com/magical-messi10/self-icons/e4187a05af676f2e7948562a3096f4011988b7c3/icons/"
    private val packages = setOf(
        "com.alibaba.android.rimet", "com.android.contacts", "com.android.mms", "com.bbk.calendar",
        "com.sankuai.meituan", "com.tencent.docs", "com.tencent.mm", "com.vivo.email",
        "com.xingin.xhs", "com.xunmeng.pinduoduo", "tv.danmaku.bili"
    )
    private val urls = packages.associateWith { base + it + ".png" }
    fun urlFor(packageName: String?, enabled: Boolean, sms: Boolean = false): String? = when {
        !enabled -> null
        sms || packageName == "com.android.mms.service" -> urls["com.android.mms"]
        else -> urls[packageName]
    }
    fun accepts(url: String): Boolean = url in urls.values
}
