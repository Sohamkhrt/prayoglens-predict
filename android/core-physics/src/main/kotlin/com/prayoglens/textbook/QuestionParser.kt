package com.prayoglens.textbook

import com.prayoglens.contracts.ExperimentType
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Deterministic reader for textbook bounce and pendulum questions (typed, or read by on-device OCR).
 *
 * It never guesses a number: every [Known] comes from a number in the text with a unit or a clear
 * label next to it, and the words it came from are kept in [Known.source] so the student can check
 * them. Anything it cannot place is listed in [ParsedQuestion.unassignedNumbers] and lowers the
 * confidence, which makes the app ask the student to confirm or edit the values.
 */
object QuestionParser {

    /** Standard gravity assumed when the question gives none (Indian textbooks use 9.8 m/s²). */
    const val DEFAULT_G = 9.8

    fun parse(rawText: String, ocrConfidence: Double = 1.0): ParsedQuestion {
        val text = normalize(rawText)
        val lower = text.lowercase()
        val ocr = ocrConfidence.coerceIn(0.0, 1.0)
        val words = Regex("""\p{L}{2,}""").findAll(lower).count()
        if (words < 4) {
            return ParsedQuestion(
                text = text, experiment = null, knowns = emptyList(), goals = emptyList(),
                status = ParseStatus.UNREADABLE, confidence = 0.0, ocrConfidence = ocr,
                notes = listOf("I could not read enough words to understand the question. Try a sharper photo, or type it in."),
                unassignedNumbers = emptyList(),
            )
        }

        val bounceScore = score(lower, BOUNCE_WORDS)
        val pendulumScore = score(lower, PENDULUM_WORDS)
        val topic = UNSUPPORTED_TOPICS.firstOrNull { (_, re) -> re.containsMatchIn(lower) }?.first
        val experiment = when {
            bounceScore == 0 && pendulumScore == 0 -> null
            bounceScore >= pendulumScore -> ExperimentType.BALL_BOUNCE
            else -> ExperimentType.DAMPED_PENDULUM
        }
        val strongest = maxOf(bounceScore, pendulumScore)
        if (experiment == null || (topic != null && strongest < 3)) {
            val what = topic ?: "a topic PrayogLens does not cover yet"
            return ParsedQuestion(
                text = text, experiment = null, knowns = emptyList(), goals = emptyList(),
                status = ParseStatus.UNSUPPORTED, confidence = 0.0, ocrConfidence = ocr,
                notes = listOf(
                    "This looks like $what. PrayogLens solves ball-bounce and pendulum questions only, " +
                        "so it will not invent an answer here. You can edit the text if the photo was misread.",
                ),
                unassignedNumbers = emptyList(),
                unsupportedTopic = what,
            )
        }

        val notes = mutableListOf<String>()
        if (topic != null) notes += "Parts of this question look like $topic; only the ${experimentName(experiment)} part is solved."
        val extraction = extract(text, lower, experiment, notes)
        val goals = detectGoals(lower, experiment, extraction.knowns)
        val margin = if (bounceScore > 0 && pendulumScore > 0) {
            kotlin.math.abs(bounceScore - pendulumScore).toDouble() / strongest
        } else {
            1.0
        }
        return evaluate(
            text = text,
            experiment = experiment,
            knowns = extraction.knowns,
            goals = goals,
            ocrConfidence = ocr,
            notes = notes,
            unassigned = extraction.unassigned,
            experimentMargin = margin,
            studentConfirmed = false,
        )
    }

    /**
     * Re-evaluates a question after the student edited values, goals or the experiment. Values the
     * student typed count as confirmed, so a low OCR confidence no longer blocks the solution.
     */
    fun edit(
        parsed: ParsedQuestion,
        experiment: ExperimentType,
        values: Map<Quantity, Double>,
        goals: List<Goal>,
    ): ParsedQuestion {
        val knowns = values.filter { (q, v) -> (q.experiment == null || q.experiment == experiment) && q.isValid(v) }
            .map { (q, v) ->
                val old = parsed.knowns.lastOrNull { it.quantity == q }
                if (old != null && old.value == v) old else Known(q, v, "entered by you")
            }
        return evaluate(
            text = parsed.text,
            experiment = experiment,
            knowns = knowns,
            goals = goals.filter { it.experiment == experiment }.distinct(),
            ocrConfidence = parsed.ocrConfidence,
            notes = emptyList(),
            unassigned = emptyList(),
            experimentMargin = 1.0,
            studentConfirmed = true,
        )
    }

    private fun evaluate(
        text: String,
        experiment: ExperimentType,
        knowns: List<Known>,
        goals: List<Goal>,
        ocrConfidence: Double,
        notes: List<String>,
        unassigned: List<String>,
        experimentMargin: Double,
        studentConfirmed: Boolean,
    ): ParsedQuestion {
        val out = notes.toMutableList()
        val available = Derivation.closure(knowns).keys
        val missing = goals.flatMap { g -> missingFor(g, knowns, available) }.distinct()
        val status = if (goals.isNotEmpty() && missing.isEmpty()) ParseStatus.READY else ParseStatus.NEEDS_VALUES
        if (goals.isEmpty()) {
            out += "I could not tell exactly what the question asks for, so I'll explain everything these values show. " +
                "Pick what to find if you want a step-by-step answer."
        }
        if (missing.isNotEmpty()) {
            out += "To finish, I still need: ${missing.joinToString(", ") { it.label }}. Add it below."
        }
        if (unassigned.isNotEmpty()) {
            out += "I was not sure what ${unassigned.joinToString(", ")} refers to. Check the values below."
        }
        var parseScore = 1.0
        parseScore -= (0.15 * unassigned.size).coerceAtMost(0.45)
        if (experimentMargin < 0.34) parseScore -= 0.2
        if (goals.isEmpty()) parseScore -= 0.25
        if (missing.isNotEmpty()) parseScore -= 0.2
        val confidence = if (studentConfirmed) parseScore.coerceIn(0.0, 1.0) else (ocrConfidence * parseScore).coerceIn(0.0, 1.0)
        if (!studentConfirmed && ocrConfidence < ParsedQuestion.LOW_CONFIDENCE) {
            out += "The photo was hard to read, so please check the text and values before trusting the answer."
        }
        return ParsedQuestion(
            text = text,
            experiment = experiment,
            knowns = knowns,
            goals = goals,
            status = status,
            confidence = confidence,
            ocrConfidence = ocrConfidence,
            notes = out,
            unassignedNumbers = unassigned,
        )
    }

    /** Values a goal still needs. GRAVITY needs L and T from the question itself, never an assumed g. */
    internal fun missingFor(goal: Goal, knowns: List<Known>, available: Set<Quantity>): List<Quantity> {
        if (goal == Goal.GRAVITY) {
            val given = knowns.map { it.quantity }.toSet()
            return listOf(Quantity.LENGTH, Quantity.PERIOD).filter { it !in given }
        }
        return goal.requires.filter { it !in available }
    }

    // ------------------------------------------------------------------ normalisation

    /** Fixes common OCR slips and unifies symbols so the patterns below stay simple. */
    fun normalize(raw: String): String {
        var t = raw
            .replace('\u2212', '-').replace('\u2013', '-').replace('\u2014', '-')
            .replace('º', '°').replace('˚', '°').replace('ᵒ', '°')
            .replace("²", "^2").replace("⁻¹", "^-1").replace("⁻²", "^-2")
            .replace('’', '\'').replace('‘', '\'').replace('“', '"').replace('”', '"')
        t = t.replace(Regex("""(?<=\d)[Oo](?=\d)"""), "0")
            .replace(Regex("""(?<=\d)[lI|](?=\d)"""), "1")
            .replace(Regex("""(?<=\d)O(?![A-Za-z])"""), "0")
            .replace(Regex("""(?<![\w.])[Oo](?=\.\d)"""), "0")
            .replace(Regex("""(?<=\d\.)[Oo]"""), "0")
            .replace(Regex("""(?<=\d),(?=\d{1,2}(?!\d))"""), ".")
            .replace(Regex("""(?<=\d)\s?[o](?=[\s,.;:)]|$)"""), "°")
        // Hyphenated line breaks ("rebo-\nunds") and every run of whitespace become one space.
        t = t.replace(Regex("""(\p{L})-\s*\n\s*(\p{L})"""), "$1$2")
        return t.replace(Regex("""\s+"""), " ").trim()
    }

    // ------------------------------------------------------------------ extraction

    private class Extraction(val knowns: List<Known>, val unassigned: List<String>)

    private data class NumberToken(val start: Int, val end: Int, val value: Double, val raw: String)

    private fun extract(text: String, lower: String, experiment: ExperimentType, notes: MutableList<String>): Extraction {
        val knowns = mutableListOf<Known>()
        val consumed = mutableListOf<IntRange>()
        val unassigned = mutableListOf<String>()
        fun has(q: Quantity) = knowns.any { it.quantity == q }
        fun add(q: Quantity, v: Double, source: String) {
            if (!q.isValid(v)) {
                notes += "\"${source.trim()}\" does not look like a usable ${q.label.lowercase()}, so I left it out."
                return
            }
            if (!has(q)) knowns += Known(q, v, source.trim())
        }
        fun take(r: IntRange) { consumed += r }
        fun free(r: IntRange) = consumed.none { it.first <= r.last && r.first <= it.last }

        // "makes 20 oscillations in 30 s"  → T = 30 / 20
        Regex("""(\d+(?:\.\d+)?)\s*(?:complete\s+|full\s+)?(?:oscillations?|swings?|vibrations?|cycles?)\s+in\s+(\d+(?:\.\d+)?)\s*(s|sec|secs|seconds?|min|mins|minutes?)\b""")
            .findAll(lower).forEach { m ->
                val n = m.groupValues[1].toDouble()
                val secs = m.groupValues[2].toDouble() * if (m.groupValues[3].startsWith("m")) 60.0 else 1.0
                if (n > 0) add(Quantity.PERIOD, secs / n, text.substring(m.range))
                take(m.range)
            }

        // Ordinal or counted bounces: "after the third bounce", "after 3 bounces", "on the 2nd rebound".
        Regex("""\b(first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|one|two|three|four|five|six|seven|eight|nine|ten|\d+)(?:st|nd|rd|th)?\s+(?:bounces?|rebounds?|collisions?|impacts?|hits?)\b""")
            .findAll(lower).forEach { m ->
                if (!free(m.range)) return@forEach
                val n = COUNT_WORDS[m.groupValues[1]] ?: m.groupValues[1].toIntOrNull()
                if (n != null) {
                    add(Quantity.BOUNCE_COUNT, n.toDouble(), text.substring(m.range))
                    take(m.range)
                }
            }

        // Fractions of height, energy or speed: "rebounds to three-fourths of its height", "3/4 of the height".
        Regex("""\b(half|one[- ]half|one[- ]third|two[- ]thirds|one[- ]fourth|one[- ]quarter|a quarter|three[- ]fourths|three[- ]quarters|(\d+)\s*/\s*(\d+))\s+(?:of\s+)?(?:its|the)?\s*(?:original\s+|initial\s+|previous\s+|initial\s+)?(height|energy|kinetic energy|speed|velocity)""")
            .findAll(lower).forEach { m ->
                val f = FRACTION_WORDS[m.groupValues[1].replace(' ', '-')]
                    ?: m.groupValues[2].toDoubleOrNull()?.let { num -> m.groupValues[3].toDoubleOrNull()?.let { den -> if (den > 0) num / den else null } }
                    ?: return@forEach
                val window = lower.substring(maxOf(0, m.range.first - 40), m.range.first)
                val lost = Regex("""los(e|es|t|ing)|dissipat""").containsMatchIn(window)
                val kept = if (lost) 1.0 - f else f
                val e = when (m.groupValues[4]) {
                    "height", "energy", "kinetic energy" -> sqrt(kept.coerceIn(0.0, 1.0))
                    else -> kept
                }
                if (experiment == ExperimentType.BALL_BOUNCE) {
                    add(Quantity.RESTITUTION, e, "${text.substring(m.range)} → e = ${Fmt.num(e)}")
                    take(m.range)
                }
            }

        // Labelled values without units: "g = 10", "e = 0.8", "coefficient of restitution is 0.7", "n = 3".
        Regex("""\b(?:acceleration due to gravity|g)\s*(?:=|:|is|as|equal to|equals)\s*(\d+(?:\.\d+)?)""")
            .findAll(lower).forEach { m ->
                val r = m.groups[1]!!.range
                if (!free(r)) return@forEach
                add(Quantity.GRAVITY, m.groupValues[1].toDouble(), text.substring(m.range))
                take(r)
                skipUnit(lower, r.last + 1)?.let { take(it) }
            }
        Regex("""\b(?:coefficient of restitution|restitution|e)\s*(?:\(\s*e\s*\))?\s*(?:=|:|is|of|as|equal to|equals)?\s*(0?\.\d+|1(?:\.0+)?|0)(?!\d)(?!\.\d)""")
            .findAll(lower).forEach { m ->
                val r = m.groups[1]!!.range
                if (!free(r)) return@forEach
                add(Quantity.RESTITUTION, m.groupValues[1].toDouble(), text.substring(m.range))
                take(r)
            }
        Regex("""\bn\s*=\s*(\d+)""").findAll(lower).forEach { m ->
            val r = m.groups[1]!!.range
            if (free(r) && experiment == ExperimentType.BALL_BOUNCE) {
                add(Quantity.BOUNCE_COUNT, m.groupValues[1].toDouble(), text.substring(m.range))
                take(r)
            }
        }

        // Every remaining number, classified by its unit and the nearest keyword before it.
        val numbers = Regex("""(?<![\w.^/])(\d+(?:\.\d+)?|\.\d+)(?![\d])""").findAll(lower)
            .map { NumberToken(it.range.first, it.range.last + 1, it.value.toDouble(), it.value) }
            .filter { free(it.start until it.end) }
            .toList()
        for (tok in numbers) {
            val tail = lower.substring(tok.end, minOf(lower.length, tok.end + 28))
            val before = lower.substring(maxOf(0, tok.start - 70), tok.start)
            val unit = UNITS.firstOrNull { it.pattern.containsMatchIn(tail) }
            val unitEnd = unit?.pattern?.find(tail)?.let { tok.end + it.range.last + 1 } ?: tok.end
            val src = text.substring(maxOf(0, wordStart(lower, tok.start, before)), minOf(text.length, unitEnd)).trim()
            val v = tok.value * (unit?.factor ?: 1.0)
            val placed: Boolean = when (unit?.kind) {
                UnitKind.LENGTH -> placeLength(v, before, experiment, ::has, ::add, src, notes)
                UnitKind.ANGLE -> if (experiment == ExperimentType.DAMPED_PENDULUM) {
                    add(if (has(Quantity.ANGLE_DEG)) Quantity.FINAL_ANGLE_DEG else Quantity.ANGLE_DEG, v, src); true
                } else {
                    false
                }
                UnitKind.TIME -> placeTime(v, before, experiment, ::has, ::add, src)
                UnitKind.ACCEL -> { add(Quantity.GRAVITY, v, src); true }
                UnitKind.MASS -> { add(Quantity.MASS, v, src); true }
                UnitKind.FREQUENCY -> if (v > 0) { add(Quantity.PERIOD, 1.0 / v, "$src → T = ${Fmt.num(1.0 / v)} s"); true } else false
                UnitKind.RATE -> if (experiment == ExperimentType.DAMPED_PENDULUM) { add(Quantity.DAMPING_GAMMA, v, src); true } else false
                UnitKind.PERCENT -> placePercent(v, before, tail, experiment, ::add, src)
                UnitKind.SPEED -> {
                    notes += "The question gives a speed (${src.trim()}); speeds are worked out here, not used as inputs."
                    true
                }
                null -> isIgnorableBareNumber(tok, lower)
            }
            if (!placed) unassigned += src.ifBlank { tok.raw }
        }

        return Extraction(knowns, unassigned.distinct())
    }

    /** Question numbering such as "1." or "(2)" and small counting words are not physics values. */
    private fun isIgnorableBareNumber(tok: NumberToken, lower: String): Boolean {
        val prev = lower.substring(maxOf(0, tok.start - 2), tok.start)
        val next = lower.substring(tok.end, minOf(lower.length, tok.end + 2))
        if (tok.start <= 2 && (next.startsWith(".") || next.startsWith(")"))) return true
        if (prev.endsWith("(") && next.startsWith(")")) return true
        if (prev.endsWith("q") || prev.endsWith("q.")) return true
        return false
    }

    private fun wordStart(lower: String, start: Int, before: String): Int {
        // Include up to five words before the number so the student can see what it was read from.
        val words = Regex("""\S+""").findAll(before).toList()
        val first = words.takeLast(5).firstOrNull() ?: return start
        return start - before.length + first.range.first
    }

    private fun skipUnit(lower: String, from: Int): IntRange? {
        val tail = lower.substring(from, minOf(lower.length, from + 20))
        val m = Regex("""^\s*m\s*/?\s*s\s*(?:\^?\s*-?\s*2)?""").find(tail) ?: return null
        return from until from + m.range.last + 1
    }

    private fun nearest(before: String, groups: List<Pair<String, Regex>>): String? =
        groups.mapNotNull { (name, re) -> re.findAll(before).lastOrNull()?.let { name to it.range.last } }
            .maxByOrNull { it.second }?.first

    private fun placeLength(
        v: Double, before: String, experiment: ExperimentType,
        has: (Quantity) -> Boolean, add: (Quantity, Double, String) -> Unit, src: String, notes: MutableList<String>,
    ): Boolean {
        if (experiment == ExperimentType.DAMPED_PENDULUM) {
            return when (nearest(before, PENDULUM_LENGTH_CUES)) {
                "amplitude" -> { notes += "An amplitude given as a distance ($src) is not used. Enter the release angle instead."; true }
                "height" -> false
                else -> if (!has(Quantity.LENGTH)) { add(Quantity.LENGTH, v, src); true } else false
            }
        }
        val cue = nearest(before, BOUNCE_LENGTH_CUES)
        val q = when (cue) {
            "rebound" -> Quantity.REBOUND_HEIGHT
            "target" -> Quantity.TARGET_HEIGHT
            "drop" -> if (has(Quantity.DROP_HEIGHT)) Quantity.REBOUND_HEIGHT else Quantity.DROP_HEIGHT
            else -> when {
                !has(Quantity.DROP_HEIGHT) -> Quantity.DROP_HEIGHT
                !has(Quantity.REBOUND_HEIGHT) -> Quantity.REBOUND_HEIGHT
                else -> return false
            }
        }
        if (has(q)) return false
        add(q, v, src)
        return true
    }

    private fun placeTime(
        v: Double, before: String, experiment: ExperimentType,
        has: (Quantity) -> Boolean, add: (Quantity, Double, String) -> Unit, src: String,
    ): Boolean {
        if (experiment != ExperimentType.DAMPED_PENDULUM) return false
        val window = before.takeLast(60)
        if (Regex("""\bhal(f|ves|ved)\b""").containsMatchIn(window) && !has(Quantity.DAMPING_GAMMA)) {
            add(Quantity.DAMPING_GAMMA, ln(2.0) / v, "$src (amplitude halves) → γ = ln 2 / t = ${Fmt.num(ln(2.0) / v)} /s")
            return true
        }
        if (Regex("""1\s*/\s*e\b""").containsMatchIn(window) && !has(Quantity.DAMPING_GAMMA)) {
            add(Quantity.DAMPING_GAMMA, 1.0 / v, "$src (amplitude falls to 1/e) → γ = 1 / t")
            return true
        }
        return when (nearest(before, TIME_CUES)) {
            "period" -> if (!has(Quantity.PERIOD)) { add(Quantity.PERIOD, v, src); true } else false
            else -> if (!has(Quantity.ELAPSED_TIME)) { add(Quantity.ELAPSED_TIME, v, src); true } else false
        }
    }

    private fun placePercent(
        p: Double, before: String, after: String, experiment: ExperimentType,
        add: (Quantity, Double, String) -> Unit, src: String,
    ): Boolean {
        if (experiment != ExperimentType.BALL_BOUNCE || p < 0 || p > 100) return false
        val f = p / 100.0
        val w = before.takeLast(60)
        val lost = Regex("""los(e|es|t|ing)|dissipat|reduc|decreas""").containsMatchIn(w)
        val subjectRe = Regex("""energy|height|speed|velocity""")
        val subject = subjectRe.find(after)?.value ?: subjectRe.findAll(w).lastOrNull()?.value
        val kept = if (lost) 1.0 - f else f
        val e = when (subject) {
            "speed", "velocity" -> kept
            "energy", "height" -> sqrt(kept)
            else -> return false
        }
        add(Quantity.RESTITUTION, e, "$src → e = ${Fmt.num(e)}")
        return true
    }

    // ------------------------------------------------------------------ goals

    private fun questionPart(lower: String): String {
        val cue = Regex("""\b(find|calculate|determine|compute|what|how|estimate|obtain|deduce|work out)\b""").find(lower)
        return if (cue != null) lower.substring(cue.range.first) else lower
    }

    private fun detectGoals(lower: String, experiment: ExperimentType, knowns: List<Known>): List<Goal> {
        val q = questionPart(lower)
        val given = knowns.map { it.quantity }.toSet()
        val goals = linkedSetOf<Goal>()
        fun on(re: String) = Regex(re).containsMatchIn(q)
        if (experiment == ExperimentType.BALL_BOUNCE) {
            if (on("""how many (bounces|times|rebounds)|number of (bounces|rebounds)|after how many""")) goals += Goal.BOUNCES_TO_HEIGHT
            if (on("""total distance|distance (travel+ed|covered|moved)""")) goals += Goal.TOTAL_DISTANCE
            if (on("""total time|time (taken )?(before|until|till|to come to rest|to stop)|comes? to rest""") && on("""time""")) goals += Goal.TOTAL_TIME
            if (on("""\b(speed|velocity)\b""")) goals += Goal.IMPACT_SPEED
            if (on("""coefficient of restitution|value of e\b|\brestitution\b""") && Quantity.RESTITUTION !in given) goals += Goal.RESTITUTION
            if (on("""energy""")) goals += Goal.ENERGY_LOSS
            if (on("""height|how high|\brise|rebound""") && Goal.BOUNCES_TO_HEIGHT !in goals && Goal.TOTAL_DISTANCE !in goals) {
                if (Quantity.REBOUND_HEIGHT in given && Quantity.BOUNCE_COUNT !in given) {
                    if (Quantity.RESTITUTION !in given) goals += Goal.RESTITUTION
                } else {
                    goals += Goal.HEIGHT_AFTER_BOUNCES
                }
            }
        } else {
            if (on("""frequency""")) goals += Goal.FREQUENCY
            if (on("""period|time for one|time of one|time taken for one|oscillation time""") && Quantity.PERIOD !in given) goals += Goal.PERIOD
            if (on("""length""") && Quantity.PERIOD in given && Quantity.LENGTH !in given) goals += Goal.LENGTH
            if (on("""acceleration due to gravity|value of g\b|\bg\b""") && Quantity.GRAVITY !in given) goals += Goal.GRAVITY
            if (on("""\b(speed|velocity)\b""")) goals += Goal.MAX_SPEED
            if (on("""height|how high|\brise""")) goals += Goal.MAX_HEIGHT
            if (on("""energy""")) goals += Goal.ENERGY
            if (on("""amplitude""") && Quantity.FINAL_ANGLE_DEG !in given && Quantity.ELAPSED_TIME in given) goals += Goal.AMPLITUDE_AFTER_TIME
            if (on("""damping|decay (constant|rate)""") || (Quantity.FINAL_ANGLE_DEG in given && on("""\bhow fast|rate"""))) goals += Goal.DAMPING_RATE
            if (Regex("""mass[^.?]{0,60}\b(doubled|tripled|halved|increased|decreased|changed|replaced)|\bheavier\b|\blighter\b|twice as heavy|does (the )?mass""").containsMatchIn(lower)) {
                goals += Goal.MASS_EFFECT
                goals -= Goal.PERIOD
            }
        }
        return goals.toList()
    }

    // ------------------------------------------------------------------ vocab

    private fun score(lower: String, words: List<Pair<Regex, Int>>): Int = words.sumOf { (re, w) -> if (re.containsMatchIn(lower)) w else 0 }

    internal fun experimentName(type: ExperimentType) = if (type == ExperimentType.BALL_BOUNCE) "ball-bounce" else "pendulum"

    private val BOUNCE_WORDS = listOf(
        Regex("""\bball""") to 1, Regex("""\bbounc|\brebound""") to 3, Regex("""restitution""") to 3,
        Regex("""\bdropped|\bdrops|\bfalls?\b|released from""") to 1, Regex("""\bfloor|\bground""") to 1,
        Regex("""collision|impact""") to 1,
    )
    private val PENDULUM_WORDS = listOf(
        Regex("""pendulum""") to 4, Regex("""\bbob\b""") to 2, Regex("""\bstring|\bthread|\bcord\b|lanyard""") to 1,
        Regex("""oscillat""") to 2, Regex("""\bswing""") to 2, Regex("""\bperiod""") to 1,
        Regex("""\bshm\b|simple harmonic""") to 2, Regex("""amplitude""") to 1,
    )
    private val UNSUPPORTED_TOPICS = listOf(
        "a projectile question" to Regex("""projectile|angle of projection|thrown (horizontally|at an angle)|horizontal range|maximum range"""),
        "a spring–mass oscillator question" to Regex("""spring constant|attached to a spring|on a spring|\bk\s*=\s*\d"""),
        "an inclined-plane question" to Regex("""inclined|\bincline\b|\bslope\b"""),
        "a circular-motion question" to Regex("""circular motion|centripetal|revolutions per"""),
        "an electricity question" to Regex("""resist(or|ance)|\bcurrent\b|voltage|circuit|\bohm|capacitor"""),
        "an optics question" to Regex("""\blens|\bmirror|refract|focal length"""),
        "a heat question" to Regex("""temperature|specific heat|calorimet"""),
    )
    private val BOUNCE_LENGTH_CUES = listOf(
        "rebound" to Regex("""rebound\w*|bounces? (back )?(up )?(to|by)|rises? (back )?(up )?to|reaches|comes back|goes back|returns|bounce height|first bounce"""),
        "target" to Regex("""\bbelow\b|less than|lower than|\bunder\b"""),
        "drop" to Regex("""height|dropped|\bfalls?\b|released|\bfrom\b"""),
    )
    private val PENDULUM_LENGTH_CUES = listOf(
        "length" to Regex("""length|long\b|string|thread|cord|wire|lanyard|pendulum"""),
        "amplitude" to Regex("""amplitude|displaced|pulled (aside|sideways)"""),
        "height" to Regex("""height|rises|raised"""),
    )
    private val TIME_CUES = listOf(
        "period" to Regex("""period|one oscillation|one complete|one swing|to and fro|one full|ticks?"""),
        "elapsed" to Regex("""\bafter\b|\bin\b|\bfor\b|within"""),
    )
    private val COUNT_WORDS = mapOf(
        "first" to 1, "second" to 2, "third" to 3, "fourth" to 4, "fifth" to 5, "sixth" to 6, "seventh" to 7,
        "eighth" to 8, "ninth" to 9, "tenth" to 10, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
        "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
    )
    private val FRACTION_WORDS = mapOf(
        "half" to 0.5, "one-half" to 0.5, "one-third" to 1.0 / 3.0, "two-thirds" to 2.0 / 3.0,
        "one-fourth" to 0.25, "one-quarter" to 0.25, "a-quarter" to 0.25, "three-fourths" to 0.75, "three-quarters" to 0.75,
    )

    private enum class UnitKind { LENGTH, ANGLE, TIME, ACCEL, SPEED, MASS, FREQUENCY, RATE, PERCENT }

    private class UnitRule(val kind: UnitKind, val factor: Double, regex: String) {
        val pattern = Regex("^\\s*(?:$regex)", RegexOption.IGNORE_CASE)
    }

    // Order matters: longer and more specific units first.
    private val UNITS = listOf(
        UnitRule(UnitKind.ANGLE, 1.0, """°|degrees?\b|deg\b"""),
        UnitRule(UnitKind.ACCEL, 1.0, """m\s*/\s*s\s*\^?\s*2|m\s*/\s*s\s*/\s*s|m\s*/\s*sec\s*\^?\s*2|m\s*s\s*\^\s*-\s*2|ms\s*\^?\s*-\s*2|m\s*/\s*s2\b"""),
        UnitRule(UnitKind.SPEED, 1.0, """m\s*/\s*s\b|m\s*s\s*\^\s*-\s*1|ms\s*\^?\s*-\s*1|met(?:er|re)s? per second|km\s*/\s*h"""),
        UnitRule(UnitKind.LENGTH, 0.01, """cm\b|centimet(?:er|re)s?\b"""),
        UnitRule(UnitKind.LENGTH, 0.001, """mm\b|millimet(?:er|re)s?\b"""),
        UnitRule(UnitKind.LENGTH, 1000.0, """km\b|kilomet(?:er|re)s?\b"""),
        UnitRule(UnitKind.LENGTH, 1.0, """m\b|met(?:er|re)s?\b"""),
        UnitRule(UnitKind.MASS, 1.0, """kg\b|kilograms?\b"""),
        UnitRule(UnitKind.MASS, 0.001, """(?:g|gm|gms|grams?)\b(?!\s*=)"""),
        UnitRule(UnitKind.FREQUENCY, 1.0, """hz\b|hertz\b"""),
        UnitRule(UnitKind.RATE, 1.0, """s\s*\^\s*-\s*1|/\s*s\b|per second\b"""),
        UnitRule(UnitKind.TIME, 1.0, """s\b|sec\b|secs\b|seconds?\b"""),
        UnitRule(UnitKind.TIME, 60.0, """min\b|mins\b|minutes?\b"""),
        UnitRule(UnitKind.PERCENT, 1.0, """%|percent\b|per\s*cent\b"""),
    )
}
