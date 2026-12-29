package com.lifeops.briefing

/*
 * How long a new task probably takes, from its title. Plain rules on the device: no
 * model, no network. What the user typed or timed before outweighs the built-in
 * figures, so a corrected guess carries into later ones.
 */

/** Titles with any of [match]'s word groups take [minutes]. The first entry wins. */
data class CommonTask(val name: String, val minutes: Long, val match: List<String>)

private fun common(name: String, minutes: Long, vararg match: String) =
    CommonTask(name, minutes, if (match.isEmpty()) listOf(name) else match.toList())

/** Edit freely. Every word of one group must be in the title; plurals match. */
val COMMON_TASKS: List<CommonTask> = listOf(
    common("submit", 10, "submit", "upload", "turn in", "hand in", "print"),
    common("groceries", 60, "grocery", "groceries"),
    common("errand", 15, "buy", "order"),
    common("email", 10),
    common("reply", 10, "reply", "respond"),
    common("text", 5, "text back", "send text"),
    common("call", 15),
    common("bill", 10, "pay bill", "pay rent"),
    common("trash", 5, "trash", "garbage", "recycling"),
    common("dishwasher", 10),
    common("dishes", 15),
    common("laundry", 60),
    common("vacuum", 30),
    common("mop", 30),
    common("bathroom", 30, "clean bathroom"),
    common("kitchen", 30, "clean kitchen"),
    common("room", 45, "clean room", "tidy room"),
    common("bed", 5, "make bed", "change sheets"),
    common("plants", 10, "water plant"),
    common("meal prep", 120),
    common("cooking", 45, "cook"),
    common("dog walk", 30, "walk dog"),
    common("feeding", 5, "feed cat", "feed dog", "feed fish"),
    common("shower", 15),
    common("workout", 60, "workout", "gym"),
    common("lab report", 180),
    common("problem set", 120, "problem set", "pset", "homework"),
    common("exam study", 180, "study exam", "study midterm", "study final", "midterm prep", "exam prep"),
    common("presentation", 180),
    common("discussion post", 30),
    common("quiz", 60),
    common("essay", 180, "essay", "term paper", "research paper", "final paper", "write paper"),
    common("reading", 60, "read", "reading"),
)

/** A counted unit and its built-in minutes each. */
private class Counted(val key: String, val minutes: Double, val words: (Double) -> String)

private fun plural(n: Double, one: String) = if (n == 1.0) "1 $one" else "${n.toLong()} ${one}s"

private val WRITTEN_PAGE = Counted("write page", 60.0) { plural(it, "page") }
private val READ_PAGE = Counted("read page", 3.0) { plural(it, "page") }
private val PROBLEM = Counted("problem", 10.0) { plural(it, "problem") }
private val CHAPTER = Counted("chapter", 45.0) { plural(it, "chapter") }
private val SLIDE = Counted("slide", 10.0) { plural(it, "slide") }
private val WORD = Counted("word", 60.0 / 500) { plural(it, "word") }

private class Quantity(val unit: Counted, val count: Double)

private const val NUMBER = "(\\d{1,3}(?:,\\d{3})+|\\d{1,6})"
private const val RANGE = "(?:\\s*(?:-|–|to)\\s*$NUMBER)?"
private val PAGES = Regex("(?<![\\d.])$NUMBER[\\s-]*(?:pages?|pgs?|pp)\\b")
private val PAGE_NUMBERS = Regex("\\b(?:pages?|pgs?|pp)\\b\\.?\\s*$NUMBER$RANGE")
private val CHAPTERS = Regex("(?<![\\d.])$NUMBER[\\s-]*chapters?\\b")
private val CHAPTER_NUMBERS = Regex("\\b(?:chapters?|ch)\\b\\.?\\s*$NUMBER$RANGE")
private val PROBLEMS = Regex("(?<![\\d.])$NUMBER\\s*(?:(?:practice|math|review)\\s+)?(?:problems?|questions?|exercises?)\\b")
private val PROBLEM_NUMBERS = Regex("\\b(?:problems|questions|exercises)\\s*$NUMBER\\s*(?:-|–|to)\\s*$NUMBER")
private val SLIDES = Regex("(?<![\\d.])$NUMBER[\\s-]*slides?\\b")
private val WORDS = Regex("(?<![\\d.])$NUMBER[\\s-]*words?\\b")
private val STATED = Regex("(?<![\\d.])(\\d{1,3}(?:\\.\\d)?)[\\s-]?(hours?|hrs?|h|minutes?|mins?)\\b")

private val READING = setOf("read", "reading", "skim", "review", "proofread", "edit", "revise")
private val WRITING = setOf("write", "writing", "essay", "paper", "report", "draft", "thesis")
/** A first word that only moves finished work along, whatever its size. */
private val PASSING_ON = setOf("submit", "upload", "turn", "hand", "print", "send", "email", "buy", "order", "return")
private val SKIPPED = setOf("the", "and", "for", "with", "from", "about", "new", "due", "today", "tomorrow")

private const val MAX_TITLE = 500
private const val MAX_GUESS_MINUTES = 6_000L
private const val SIMILAR = 0.6

private fun number(text: String) = text.replace(",", "").toDouble()

/** What the rules read in one title. */
private class Reading(title: String) {
    private val text = title.take(MAX_TITLE).lowercase()
    private val tokens = Regex("\\p{L}+").findAll(text).map { it.value }.toList()
    private val forms = tokens.flatMap { listOf(it, it.removeSuffix("s"), it.removeSuffix("es")) }.toSet()

    val quantity: Quantity? = if (tokens.firstOrNull() in PASSING_ON) null else quantity()
    val stated: Long? = STATED.find(text)?.let {
        val value = it.groupValues[1].toDouble()
        Math.round(if (it.groupValues[2].startsWith("h")) value * 60 else value).takeIf { m -> m in 1..MAX_GUESS_MINUTES }
    }
    val common: CommonTask? = COMMON_TASKS.firstOrNull { entry ->
        entry.match.any { group -> group.split(' ').all { it in forms } }
    }
    val words: Set<String> = tokens.filter { it.length >= 3 && it !in SKIPPED }.toSet()

    private fun quantity(): Quantity? {
        val reads = tokens.any { it in READING }
        val writes = tokens.any { it in WRITING || it.removeSuffix("s") in WRITING }
        fun counted(regex: Regex): Double? = regex.find(text)?.let { number(it.groupValues[1]) }
        /** "chapters 3-5" is three of them, "chapter 3" one. */
        fun spanned(regex: Regex): Double? = regex.find(text)?.let {
            val from = number(it.groupValues[1])
            val to = it.groupValues.getOrNull(2)?.takeIf { end -> end.isNotEmpty() }?.let(::number) ?: from
            (to - from + 1).takeIf { n -> n >= 1 }
        }
        val page = if (reads) READ_PAGE else if (writes) WRITTEN_PAGE else null
        val found = page?.let { unit -> (counted(PAGES) ?: spanned(PAGE_NUMBERS))?.let { Quantity(unit, it) } }
            ?: counted(WORDS)?.takeIf { !reads }?.let { Quantity(WORD, it) }
            ?: (counted(PROBLEMS) ?: spanned(PROBLEM_NUMBERS))?.let { Quantity(PROBLEM, it) }
            ?: counted(SLIDES)?.let { Quantity(SLIDE, it) }
            ?: (counted(CHAPTERS) ?: spanned(CHAPTER_NUMBERS))?.takeIf { reads || !writes }?.let { Quantity(CHAPTER, it) }
        return found?.takeIf { it.count >= 1 }
    }
}

internal fun titleWords(title: String): Set<String> = Reading(title).words

internal fun alike(a: Set<String>, b: Set<String>): Boolean =
    a.isNotEmpty() && b.isNotEmpty() && (a intersect b).size >= SIMILAR * (a union b).size

/** How many pages, problems, chapters or slides the title names. */
internal fun namedCount(title: String): Double? = Reading(title).quantity?.takeIf { it.unit != WORD }?.count

/** [fromWords]: the title itself says how much work there is. */
data class TitleGuess(val millis: Long, val why: String, val fromWords: Boolean = false)

private fun median(samples: List<Double>): Double? {
    if (samples.isEmpty()) return null
    val sorted = samples.sorted()
    val n = sorted.size
    return if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2
}

/** Earlier tasks read once, to guess many titles against. */
class DurationHistory(past: List<PastTask>) {
    /** A task and what it says about its length: timed, else the user's own figure.
     * The app's guesses teach nothing. */
    private class Sample(val title: String, val read: Reading, val millis: Double, val timed: Boolean)

    private val samples by lazy {
        past.mapNotNull { task ->
            val timed = task.timed && task.spentMillis > 0
            val millis = if (timed) task.spentMillis else task.estimateMillis.takeIf { task.given && it > 0 }
            millis?.let { Sample(task.title, Reading(task.title), it.toDouble(), timed) }
        }
    }

    /** Measured times where there are any, else the figures the user gave. */
    private fun best(found: List<Sample>): List<Sample> = found.filter { it.timed }.ifEmpty { found }

    /** Null when neither the title nor anything like it says. */
    fun guess(title: String): TitleGuess? {
        val mine = Reading(title)
        mine.stated?.let { return TitleGuess(it * 60_000, "Guess: from the title", fromWords = true) }
        mine.quantity?.let { return counted(it) }
        return similar(mine) ?: common(mine)
    }

    /** The guess from the user's own similar titles. */
    fun similar(title: String): TitleGuess? {
        val mine = Reading(title)
        return if (mine.stated != null || mine.quantity != null) null else similar(mine)
    }

    private fun similar(mine: Reading): TitleGuess? {
        if (mine.words.isEmpty()) return null
        val found = best(samples.filter { it.read.quantity == null && alike(mine.words, it.read.words) })
        val millis = median(found.map { it.millis }) ?: return null
        return TitleGuess(minutes(millis / 60_000) * 60_000, "Guess: like \"${clipWords(found.last().title, 40)}\"")
    }

    private fun counted(quantity: Quantity): TitleGuess {
        val unit = quantity.unit
        val own = median(best(samples.filter { it.read.quantity?.unit == unit })
            .map { it.millis / it.read.quantity!!.count })?.let { it / 60_000 }
        val each = own ?: unit.minutes
        val rate = if (unit == WORD) "${durationWords(Math.round(each * 500) * 60_000)} per 500"
            else durationWords(maxOf(1, Math.round(each)) * 60_000)
        val why = "Guess: ${unit.words(quantity.count)} × $rate" + if (own == null) "" else ", your pace"
        return TitleGuess(minutes(each * quantity.count) * 60_000, why, fromWords = true)
    }

    private fun common(mine: Reading): TitleGuess? {
        val entry = mine.common ?: return null
        val own = median(best(samples.filter { it.read.quantity == null && it.read.common == entry }).map { it.millis })
        return if (own == null) TitleGuess(entry.minutes * 60_000, "Guess: ${entry.name}")
        else TitleGuess(minutes(own / 60_000) * 60_000, "Guess: your usual ${entry.name}")
    }

    private fun minutes(value: Double): Long = stepMinutes(Math.round(value).coerceAtMost(MAX_GUESS_MINUTES))
}

/**
 * The estimate to suggest where the user gave none: their times for similar titles,
 * then the amount the title names, their times for the kind, the common tasks, and
 * last the default. A non-null [Learned.why] marks it as a guess to be shown.
 */
fun suggestDuration(title: String, kind: String?, past: List<PastTask>): Learned {
    val history = DurationHistory(past)
    history.similar(title)?.let { return Learned(it.millis, it.why) }
    val guess = history.guess(title)
    if (guess != null && guess.fromWords) return Learned(guess.millis, guess.why)
    val ofKind = cleanKind(kind)?.let { kindTypical(it, past) }
    if (ofKind == null && guess != null) return Learned(guess.millis, guess.why)
    return learnedEstimate(kind, past)
}
