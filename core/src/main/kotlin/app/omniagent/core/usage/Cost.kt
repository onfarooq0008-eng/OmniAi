package app.omniagent.core.usage

import app.omniagent.core.provider.TokenUsage

/** Prices in USD per million tokens, as published by the provider or entered by the user. */
data class Pricing(val inputPerMillion: Double, val outputPerMillion: Double)

object Cost {
    /** Returns null unless the provider reported token counts AND a price is known: nothing is estimated or invented. */
    fun estimate(usage: TokenUsage?, pricing: Pricing?): Double? {
        if (usage == null) return null
        usage.costUsd?.let { return it } // provider-reported cost always wins
        if (pricing == null) return null
        val i = usage.promptTokens ?: return null
        val o = usage.completionTokens ?: return null
        return i * pricing.inputPerMillion / 1_000_000.0 + o * pricing.outputPerMillion / 1_000_000.0
    }

    fun format(usd: Double?): String = when {
        usd == null -> "Unknown"
        usd < 0.01 -> String.format(java.util.Locale.US, "$%.4f", usd)
        else -> String.format(java.util.Locale.US, "$%.2f", usd)
    }
}
