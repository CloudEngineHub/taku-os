package org.agentos.assistant

import org.json.JSONObject

/**
 * The pill a Feed card becomes when the user pins it: a short name, a value where there is one, and a glyph of
 * Home's (`PixelGlyphs`). The Agent may say them; what it leaves out is told from what the card is for.
 */
internal object GenUiPin {
    /** Home's limits, see `FeedCard.parsePin`. */
    private const val MAX_LABEL = 24
    private const val MAX_VALUE = 12
    /** A pill is read at a glance: as wide as ten Chinese characters or twenty Latin ones. */
    private const val LABEL_WIDTH = 20
    private const val ANY_CARD = "spark"

    /** By the first that fits, so what a card does comes before what it is about: a budget for a trip is a budget. */
    private val SUBJECTS = listOf(
        "timer" to Regex("番茄钟|计时|倒计时|秒表|专注|\\b(?:pomodoro|timer|countdown|stopwatch|focus)\\b"),
        "wallet" to Regex("预算|记账|账单|花费|花销|开销|支出|费用|储蓄|汇率|股票|\\b(?:budget|expenses?|spending|bills?|savings?|finances?|stocks?)\\b"),
        "check" to Regex("习惯|打卡|\\b(?:habits?|streaks?|check-?ins?)\\b"),
        "plane" to Regex("航班|航线|机票|飞机|登机|\\b(?:flights?|airlines?|boarding)\\b"),
        "train" to Regex("高铁|火车|列车|动车|新干线|地铁|\\b(?:trains?|railway|metro|subway)\\b"),
        "car" to Regex("打车|网约车|停车|自驾|\\b(?:rides?|taxi|parking|driv(?:e|ing))\\b"),
        "moon" to Regex("睡眠|早睡|入睡|\\b(?:sleep|bedtime)\\b"),
        "dumbbell" to Regex("健身|跑步|运动|训练|步数|\\b(?:workouts?|fitness|gym|running|steps)\\b"),
        "heart" to Regex("健康|心率|血压|用药|吃药|\\b(?:health|heart|medications?|pills?)\\b"),
        "cloud" to Regex("天气|气温|降雨|\\b(?:weather|forecast|rain)\\b"),
        "cup" to Regex("咖啡|奶茶|\\b(?:coffee|tea|latte)\\b"),
        "bowl" to Regex("菜谱|食谱|餐|晚饭|午饭|早饭|美食|\\b(?:recipes?|meals?|dinner|lunch|breakfast|restaurants?|food)\\b"),
        "book" to Regex("阅读|读书|书单|学习|背单词|课程|\\b(?:reading|books?|study|courses?|lessons?)\\b"),
        "music" to Regex("音乐|歌单|播放|黑胶|\\b(?:music|playlist|songs?|vinyl)\\b"),
        "bag" to Regex("购物|快递|包裹|订单|\\b(?:shopping|delivery|parcels?|packages?|orders?)\\b"),
        "trophy" to Regex("比分|比赛|赛程|球队|\\b(?:scores?|scoreboard|match(?:es)?|league|playoffs?)\\b"),
        "calendar" to Regex("日程|会议|日历|排期|\\b(?:agenda|calendar|meetings?|schedule|events?)\\b"),
        "pin" to Regex("行程|旅行|旅游|游玩|路线|酒店|地图|\\b(?:trips?|travel|itinerary|hotels?|maps?|route)\\b"),
        "list" to Regex("待办|清单|任务|\\b(?:to-?dos?|tasks?|lists?)\\b"),
        "photo" to Regex("照片|相册|\\b(?:photos?|albums?)\\b"),
        "bolt" to Regex("电量|充电|用电|\\b(?:battery|charging|energy)\\b"),
        "home" to Regex("家居|家电|洗衣机|\\b(?:smart home|washer|thermostat)\\b"),
        "sun" to Regex("日出|晴|\\b(?:sunrise|sunny|uv)\\b"),
    )
    val GLYPHS: Set<String> = SUBJECTS.mapTo(sortedSetOf(ANY_CARD, "lock", "chat")) { it.first }

    /** What follows the name of a card in a sentence about it. */
    private val AFTER_NAME = Regex("[：:；;，,。|·•（(\\[【\\n]|\\.\\s|\\s[-–—]+\\s|——")

    /** What [input] says about the pill, without what Home would refuse; null when that is nothing. */
    fun asked(input: JSONObject): JSONObject? {
        val pin = input.optJSONObject("pin") ?: return null
        val said = JSONObject()
        pin.optString("label").trim().takeIf { it.isNotEmpty() && it.length <= MAX_LABEL }?.let { said.put("label", it) }
        pin.optString("value").trim().takeIf { it.isNotEmpty() && it.length <= MAX_VALUE }?.let { said.put("value", it) }
        pin.optString("glyph").takeIf { it in GLYPHS }?.let { said.put("glyph", it) }
        return said.takeIf { it.length() > 0 }
    }

    /** The pin Home is given for a card that is for [purpose], of which [summary] says more. */
    fun of(asked: JSONObject?, purpose: String, summary: String): JSONObject {
        val pin = JSONObject()
            .put("label", asked?.optString("label").orEmpty().ifEmpty { shortName(purpose).ifEmpty { "Taku" } })
            .put("icon", JSONObject().put("kind", "pixel").put("glyph", asked?.optString("glyph").orEmpty().ifEmpty { glyph(purpose) ?: glyph(summary) ?: ANY_CARD }))
        asked?.optString("value")?.takeIf { it.isNotEmpty() }?.let { pin.put("value", it) }
        return pin
    }

    private fun glyph(text: String): String? = text.lowercase().let { said -> SUBJECTS.firstOrNull { (_, words) -> words.containsMatchIn(said) }?.first }

    /** The name a sentence begins with, cut between words and never within a pair of characters. */
    private fun shortName(purpose: String): String {
        val name = purpose.trim().split(AFTER_NAME).firstOrNull { it.isNotBlank() }.orEmpty().trim()
        var (width, end) = 0 to 0
        while (end < name.length) {
            val character = name.codePointAt(end)
            width += if (character < 0x2E80) 1 else 2
            if (width > LABEL_WIDTH) break
            end += Character.charCount(character)
        }
        if (end == name.length) return name
        val cut = name.substring(0, end)
        val betweenWords = cut.lastIndexOf(' ').takeIf { it > 0 && name[end] != ' ' && name[end].code < 0x2E80 }
        return cut.substring(0, betweenWords ?: end).trim()
    }
}
