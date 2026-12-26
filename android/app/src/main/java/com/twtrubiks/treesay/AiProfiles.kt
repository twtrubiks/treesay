package com.twtrubiks.treesay

/** 會呼叫 Claude 的用途，各自挑模型與 effort。[key] 跟網頁版 `ai.DEFAULT_PROFILES` 的 key 一樣。 */
enum class Purpose(val key: String, val label: String) {
    PLANT("plant", "種樹"),
    WEEKLY("weekly", "週報"),
}

data class AiModel(val id: String, val label: String)

data class AiProfile(val model: String, val effort: String)

/** 模型與 effort 的規則，跟網頁版 `ai.resolve_profile` 同一套。 */
object AiProfiles {
    /** 依強度排序。不開 max：日記是短文不是推理題，開到頂只是多花錢。 */
    val EFFORTS = listOf("low", "medium", "high", "xhigh")

    /** 只給選 [PRICES] 上有價目的模型，「AI 費用」頁才不會有算不到錢的呼叫。 */
    val MODELS = listOf(
        AiModel("claude-fable-5-1", "Fable 5.1"),
        AiModel("claude-opus-5-6", "Opus 5.6"),
        AiModel("claude-sonnet-5-6", "Sonnet 5.6"),
        AiModel("claude-haiku-5-5", "Haiku 5.5"),
    )

    /**
     * 換代時從 [MODELS] 拿掉的型號 → 接手的型號。使用者選過的型號要跟著換代，不能掉回那個用途的預設：
     * 種樹選了 Sonnet 的人會變成 Opus，單價是兩倍。只改過 effort 的人也存著當時的型號（[AiSettingsStore] 兩個一起存）。
     */
    private val SUCCESSORS = mapOf(
        "claude-opus-5-5" to "claude-opus-5-6",
        "claude-sonnet-5-5" to "claude-sonnet-5-6",
    )

    /**
     * 每百萬 token 的美元價格（輸入, 輸出），官方定價頁（2026-12）。Opus、Sonnet 比網頁版 `ai.PRICES` 新一代，單價相同。
     * 只用來估算「AI 費用」頁的數字，實際帳單以 Claude Console 為準。
     */
    val PRICES: Map<String, Pair<Double, Double>> = mapOf(
        "claude-fable-5-1" to (10.0 to 50.0),
        "claude-opus-5-6" to (4.0 to 20.0),
        "claude-sonnet-5-6" to (2.0 to 10.0),
        "claude-haiku-5-5" to (0.10 to 0.50),
    )

    /** 依價目表估算一次呼叫的美元費用；模型不在表上回 null（記成未計價，不偷偷當成 0 元）。 */
    fun estimateCost(model: String, inputTokens: Long, outputTokens: Long): Double? {
        val (input, output) = PRICES[model] ?: return null
        return (inputTokens * input + outputTokens * output) / 1_000_000
    }

    /**
     * 每一次呼叫都按 token 計費，不同用途各自挑檔次。
     * 種樹：日記是使用者每天真的會讀的東西，值得好模型；但它是一百多字的溫暖短文，effort 開到頂不會讓文字更暖。
     * 週報：把寫好的日記濃縮成幾個欄位，模型小一階就夠。
     */
    fun default(purpose: Purpose): AiProfile = when (purpose) {
        Purpose.PLANT -> AiProfile("claude-opus-5-6", "medium")
        Purpose.WEEKLY -> AiProfile("claude-sonnet-5-6", "medium")
    }

    /** 存下來的舊型號換成接手的那個；不認得的值回到預設，不讓它變成看不懂的「樹睡著了」。 */
    fun resolve(purpose: Purpose, storedModel: String?, storedEffort: String?): AiProfile {
        val default = default(purpose)
        val model = SUCCESSORS[storedModel] ?: storedModel
        return AiProfile(
            model = model?.takeIf { id -> MODELS.any { it.id == id } } ?: default.model,
            effort = storedEffort?.takeIf { it in EFFORTS } ?: default.effort,
        )
    }
}
