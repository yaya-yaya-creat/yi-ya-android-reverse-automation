package me.rerere.rikkahub.data.ai

import java.util.Locale

/** 模型单价，每百万 token 多少美元 */
data class ModelPrice(
    val input: Double,
    val output: Double,
)

/**
 * 内置单价表，只用于统计页估个大概。
 *
 * 按模型名里的关键字匹配（忽略大小写），匹配不到就返回 null，页面不显示费用——
 * 与其瞎猜一个数，不如老实说不知道。
 */
object ModelPricing {
    private val table = listOf(
        Triple("deepseek-r1", 0.55, 2.19),
        Triple("deepseek-v3", 0.27, 1.10),
        Triple("deepseek", 0.27, 1.10),
        Triple("gpt-4o-mini", 0.15, 0.60),
        Triple("gpt-4o", 2.50, 10.00),
        Triple("gpt-4.1", 2.00, 8.00),
        Triple("gpt-4", 10.00, 30.00),
        Triple("o4-mini", 1.10, 4.40),
        Triple("o3", 2.00, 8.00),
        Triple("claude-3-5-haiku", 0.80, 4.00),
        Triple("claude-haiku", 0.80, 4.00),
        Triple("claude-sonnet", 3.00, 15.00),
        Triple("claude-opus", 15.00, 75.00),
        Triple("gemini-2.5-flash", 0.30, 2.50),
        Triple("gemini-2.0-flash", 0.10, 0.40),
        Triple("gemini", 1.25, 5.00),
        Triple("glm-4", 0.10, 0.10),
        Triple("glm", 0.60, 2.20),
        Triple("qwen", 0.30, 0.90),
        Triple("kimi", 0.60, 2.50),
        Triple("grok", 2.00, 10.00),
    )

    fun priceOf(modelName: String?): ModelPrice? {
        val name = modelName?.lowercase(Locale.ROOT)?.trim()
        if (name.isNullOrBlank()) return null
        val hit = table.firstOrNull { name.contains(it.first) } ?: return null
        return ModelPrice(input = hit.second, output = hit.third)
    }

    fun estimate(modelName: String?, promptTokens: Long, completionTokens: Long): Double? {
        val price = priceOf(modelName) ?: return null
        return promptTokens / 1_000_000.0 * price.input + completionTokens / 1_000_000.0 * price.output
    }

    fun format(cost: Double): String = when {
        cost <= 0.0 -> "$0.00"
        cost < 0.01 -> "<$0.01"
        else -> "$" + String.format(Locale.US, "%.2f", cost)
    }
}
