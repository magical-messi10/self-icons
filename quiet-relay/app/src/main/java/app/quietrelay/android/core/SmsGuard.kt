package app.quietrelay.android.core

import java.text.Normalizer
import java.util.Locale

data class SmsPreferences(
    val provider: String? = null,
    val senders: Set<String> = emptySet(),
    val ordinaryText: Boolean = false,
    val localCode: Boolean = false,
    val encryptedCode: Boolean = false,
    val limited: Boolean = senders.isNotEmpty()
) {
    val hasRemote: Boolean get() = provider != null && (!limited || senders.isNotEmpty()) && (ordinaryText || encryptedCode)
    fun applies(source: String, defaultProvider: String?): Boolean =
        provider != null && provider == source && provider == defaultProvider
    fun applies(source: String, defaultProvider: String?, candidates: Set<String>): Boolean =
        provider != null && (applies(source, defaultProvider) ||
            (defaultProvider == null || defaultProvider == provider) && source in candidates)
}

internal class SmsOutcome(val body: DisplayMessage? = null, val transientCode: String? = null, val reason: String = "短信内容为空或不完整")

internal object SmsGuard {
    // Comparison helps scope forwarding; a displayed sender name is not identity authentication.
    private val invisible = Regex("""[\p{Cc}\p{Cf}&&[^\n\t]]""")
    private val suspicious = Regex(
        """(?iu)(验证码|驗證碼|認證碼|认证码|动态码|動態碼|校验码|安全码|一次性|口令|核验|核驗|验证您的|驗證您的|verification|verify|passcode|confirmation\s+code|security\s+code|one[ -]?time|\botp\b|password|密码|密碼|账号保护|身份验证|登陆码|登录码|授權碼|授权码|动态密码|\bpin\b|do not share|请勿泄露|请勿告诉|請勿泄露)"""
    )
    private val clearCode = Regex(
        """(?iu)(?:验证码|驗證碼|認證碼|认证码|校验码|动态码|動態碼|动态密码|動態密碼|登录码|登錄碼|登陆码|安全码|安全碼|口令|verification\s+code|security\s+code|one[ -]?time\s+(?:code|passcode)|\botp\b)(?:\s|是|为|為|:|：|=|\[|【){0,7}([0-9]{4,8})(?![0-9])"""
    )
    private val standaloneNumber = Regex("""(?<![0-9])[0-9]{4,8}(?![0-9])""")
    private val reservedRisk = Regex(
        """(?iu)(银行|銀行|钱|錢|汇款|匯款|付款|支付|转账|轉帳|资金|資金|证券|證券|贷款|貸款|信用卡|银行卡|銀聯|民生|工行|建行|农行|交行|中行|邮储|招商|登录|登入|登錄|账户|帳戶|帐号|賬號|账户恢复|重置|密码|密碼|\bbank\b|payment|wire\s+transfer|credit\s+card|recovery|sign[ -]?in|log[ -]?in|password|authentication|paypal|alipay)"""
    )
    private val validSender = Regex("""[\p{L}\p{N}+ _()\-.]{2,48}""")
    private val packageName = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")

    fun senderId(raw: String): String? {
        val value = text(raw).trim().lowercase(Locale.ROOT)
        if (!validSender.matches(value)) return null
        return value
    }

    fun configuration(provider: String?, rawSenders: String, ordinaryText: Boolean, localCode: Boolean, encryptedCode: Boolean, limited: Boolean = rawSenders.isNotBlank()): SmsPreferences? {
        if (provider == null || !packageName.matches(provider) || rawSenders.length > 600) return null
        val entries = rawSenders.split('\n').map(String::trim).filter(String::isNotEmpty)
        if (entries.size > 10) return null
        val canonical = entries.map { senderId(it) ?: return null }.toSet()
        if (limited && canonical.isEmpty()) return null
        return SmsPreferences(provider, if (limited) canonical else emptySet(), ordinaryText, localCode, encryptedCode, limited)
    }

    fun decide(p: SmsPreferences, input: MessageInput, permitTransport: Boolean): SmsOutcome {
        if (input.text.length !in 1..549) return SmsOutcome()
        val body = text(input.text).trim()
        if (body.isBlank()) return SmsOutcome()
        val sender = senderId(input.sender ?: input.title)
        val scoped = permitTransport && (!p.limited || sender != null && sender in p.senders)
        val combined = text(input.title).take(180) + "\n" + text(input.sender.orEmpty()) + "\n" + body
        val sensitive = suspicious.containsMatchIn(combined)
        val candidates = clearCode.findAll(body).map { it.groupValues[1] }.toList()
        val known = candidates.singleOrNull()?.takeIf {
            val standalone = standaloneNumber.findAll(body).toList()
            standalone.size == 1 && standalone[0].value == it
        }
        val currentCode = known?.takeIf { p.localCode }
        if (sensitive || standaloneNumber.matches(body) || body.matches(Regex("""(?:[0-9][ -]?){4,8}"""))) {
            // Even ordinary allowed sources do not send ambiguous or code-like text.
            val wire = known?.takeIf { scoped && p.encryptedCode && !reservedRisk.containsMatchIn(combined) }
                ?.let { DisplayMessage("短信验证码", it) }
            return SmsOutcome(wire, currentCode, when {
                !scoped -> "不在短信转发范围"
                !p.encryptedCode -> "未开启验证码转发"
                known == null -> "无法确认唯一验证码"
                else -> "已过滤高风险验证码"
            })
        }
        if (!scoped || !p.ordinaryText) return SmsOutcome(transientCode = currentCode, reason = if (!scoped) "不在短信转发范围" else "未开启普通短信")
        // The SMS code gate above is independent of ordinary numbers and optional user filters.
        val title = input.sender?.takeIf { it.isNotBlank() } ?: input.title
        return SmsOutcome(DisplayMessage(title.replace(invisible, "").trim().take(72).ifBlank { "短信" },
            input.text.replace(invisible, "").trim().take(500)))
    }

    private fun text(raw: String) = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        .replace(invisible, "").map { ch ->
            if (Character.isDigit(ch)) Character.digit(ch, 10).takeIf { it in 0..9 }?.digitToChar() ?: ch else ch
        }.joinToString("")
}
