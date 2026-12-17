package app.quietrelay.android.core

data class FilterOptions(
    val ads: Boolean = false,
    val duplicates: Boolean = true,
    val ongoing: Boolean = true,
    val keywords: Set<String> = emptySet(),
    val blockedSenders: Set<String> = emptySet()
) {
    fun valid(): Boolean = listOf(keywords, blockedSenders).all { values ->
        values.size <= 100 && values.all { it.isNotBlank() && it.length <= 100 && '\n' !in it }
    }

    fun skip(input: MessageInput): String? {
        if (blockedSenders.isNotEmpty()) {
            val sender = (input.sender?.takeUnless { it.isBlank() } ?: input.title).trim()
            if (blockedSenders.any { it.trim().equals(sender, ignoreCase = true) }) return "已屏蔽发件人"
        }
        val content = input.title + "\n" + input.text
        if (keywords.any { content.contains(it.trim(), ignoreCase = true) }) return "命中自定义关键词"
        if (ads && marketing.any { content.contains(it, ignoreCase = true) }) return "已过滤广告"
        return null
    }
    companion object {
        private val marketing = listOf("限时优惠", "退订回", "回复TD", "回复 TD", "点击领取", "满减", "限时抢购", "立即抢购", "促销", "领券")
    }
}

internal fun mayUseAvatar(source: String, mode: Mode, message: DisplayMessage) =
    source == "com.tencent.mm" && mode == Mode.FULL && message != RelayRules.generic
