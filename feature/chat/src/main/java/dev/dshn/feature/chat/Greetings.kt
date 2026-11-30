package dev.dshn.feature.chat

import java.time.ZonedDateTime

/** Start-screen greeting: a short headline plus one inviting line under it. */
internal data class Greeting(val headline: String, val line: String)

internal enum class DayPart { EARLY_MORNING, MORNING, NOON, AFTERNOON, EVENING, LATE_NIGHT }

/** Maps an hour of day (0..23) to a part of the day; null (clock unknown) or out-of-range stays null. */
internal fun dayPartOf(hour: Int?): DayPart? = when (hour) {
    null -> null
    in 5..8 -> DayPart.EARLY_MORNING
    in 9..10 -> DayPart.MORNING
    in 11..12 -> DayPart.NOON
    in 13..17 -> DayPart.AFTERNOON
    in 18..22 -> DayPart.EVENING
    23, in 0..4 -> DayPart.LATE_NIGHT
    else -> null
}

/**
 * The device's current hour, or null when the clock can't be read or is obviously unset
 * (devices that lost their RTC often boot into 1970 or the build date), so the start screen
 * falls back to greetings that don't mention the time of day.
 */
internal fun currentHourOrNull(now: () -> ZonedDateTime = { ZonedDateTime.now() }): Int? =
    runCatching { now() }.getOrNull()?.takeIf { it.year >= MIN_TRUSTED_YEAR }?.hour

internal const val MIN_TRUSTED_YEAR = 2024

private val ZH = mapOf(
    DayPart.EARLY_MORNING to ("早上好" to listOf("新的一天，从哪件事开始？", "今天想先搞定什么？", "早起的事，交给我先跑起来？")),
    DayPart.MORNING to ("上午好" to listOf("上午想先做点什么？", "有什么要我帮你跑一下的？", "趁精神好，把难的先交给我？")),
    DayPart.NOON to ("中午好" to listOf("先吃饭，还是先把这件事做完？", "趁午休，要我帮你理点什么？", "中午想让我做点什么？")),
    DayPart.AFTERNOON to ("下午好" to listOf("下午想让我帮你做点什么？", "下午的活交给我，命令我来跑。", "还有什么要赶在下班前做完？")),
    DayPart.EVENING to ("晚上好" to listOf("今晚想处理点什么？", "忙完一天了，还有什么要收尾的？", "晚上想让我做点什么？")),
    DayPart.LATE_NIGHT to ("夜深了" to listOf("还在忙？我陪你把它做完。", "这么晚了，剩下的交给我来跑？", "夜里安静，正好把它做完。"))
)
private val ZH_NEUTRAL = "你好" to listOf("今天想让我做点什么？", "有什么可以帮你的？", "想从哪里开始？")

private val EN = mapOf(
    DayPart.EARLY_MORNING to ("Good morning" to listOf("A new day. Where shall we start?", "What should we tackle first today?", "Want me to get things running early?")),
    DayPart.MORNING to ("Good morning" to listOf("What would you like to get done this morning?", "Anything you'd like me to run for you?", "Hand me the hard part while you're fresh?")),
    DayPart.NOON to ("Hi there" to listOf("Lunch first, or finish this first?", "Want me to sort something out over lunch?", "What can I do for you at midday?")),
    DayPart.AFTERNOON to ("Good afternoon" to listOf("What can I help with this afternoon?", "Hand me the afternoon tasks. I'll run the commands.", "Anything to finish before the day ends?")),
    DayPart.EVENING to ("Good evening" to listOf("What would you like to work on tonight?", "Anything left to wrap up today?", "What can I do for you this evening?")),
    DayPart.LATE_NIGHT to ("Working late" to listOf("Still at it? I'll help you finish.", "It's late. Want me to run the rest?", "Quiet hours. A good time to get it done."))
)
private val EN_NEUTRAL = "Hello" to listOf("What can I do for you today?", "How can I help?", "Where would you like to start?")

/**
 * Picks the greeting for [hour] (null = unknown time, which uses the time-independent set).
 * [seed] chooses among the lines of that part of the day, so the caller can keep one choice
 * stable for as long as the screen is shown.
 */
internal fun pickGreeting(hour: Int?, seed: Int, isZh: Boolean): Greeting {
    val part = dayPartOf(hour)
    val (headline, lines) = if (isZh) {
        part?.let { ZH.getValue(it) } ?: ZH_NEUTRAL
    } else {
        part?.let { EN.getValue(it) } ?: EN_NEUTRAL
    }
    return Greeting(headline, lines[Math.floorMod(seed, lines.size)])
}
