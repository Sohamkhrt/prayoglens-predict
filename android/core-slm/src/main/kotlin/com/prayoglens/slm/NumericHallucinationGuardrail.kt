package com.prayoglens.slm

import com.prayoglens.contracts.GroundedFact
import com.prayoglens.contracts.SocraticPromptPayload
import kotlin.math.abs

/** Kind of quantity a number describes; a claim and the fact it matches must agree. */
enum class NumberUnit { NONE, PERCENT, ANGLE, TIME, RATE, ACCEL, RATIO }

/** A number the model wrote, with the unit read from the words right after it. */
data class NumericClaim(val raw: String, val value: Double, val unit: NumberUnit)

data class GuardrailVerdict(
    val passed: Boolean,
    val claims: List<NumericClaim>,
    /** Numbers (or phrases) that did not match any measured fact. */
    val violations: List<String>,
    val reason: FallbackReason,
)

/**
 * CLAUDE.md rule 2: every numeric token the model writes must match a measured fact within
 * [tolerance] (default ±2%, the stricter of CLAUDE.md's 2% and the blueprint's 2.5%).
 *
 * Allowed numbers are the payload's [com.prayoglens.contracts.GroundedFact]s, restitution as a
 * percentage (e × 100), and any number already written in the grounded payload text. Digits in
 * English or Devanagari are always checked; spelled-out numbers are checked when a unit follows
 * ("thirty nine percent"). Phrases the shame-free tone rules forbid also fail the check.
 */
class NumericHallucinationGuardrail(private val tolerance: Double = 0.02) {

    fun check(text: String, payload: SocraticPromptPayload): GuardrailVerdict =
        check(text, payload.facts, listOf(payload.observation, payload.nextStep) + payload.socraticQuestions)

    /** Same check for callers without a [SocraticPromptPayload] (the NCERT explainer): facts plus grounded sentences. */
    fun check(text: String, facts: List<GroundedFact>, groundedText: List<String>): GuardrailVerdict {
        val claims = parseClaims(text)
        val allowed = allowedNumbers(facts, groundedText)
        val bad = claims.filterNot { c -> allowed.any { a -> matches(c, a) } }.map { it.raw }
        if (bad.isNotEmpty()) return GuardrailVerdict(false, claims, bad, FallbackReason.NUMBER_CHECK_FAILED)
        val tone = bannedPhrases(text)
        if (tone.isNotEmpty()) return GuardrailVerdict(false, claims, tone, FallbackReason.TONE_CHECK_FAILED)
        return GuardrailVerdict(true, claims, emptyList(), FallbackReason.NONE)
    }

    private fun matches(c: NumericClaim, a: NumericClaim): Boolean {
        if (c.unit != NumberUnit.NONE && a.unit != NumberUnit.NONE && c.unit != a.unit) return false
        if (c.value == a.value) return true
        if (a.value == 0.0) return false
        return abs(c.value - a.value) <= tolerance * abs(a.value)
    }

    internal fun allowedNumbers(payload: SocraticPromptPayload): List<NumericClaim> =
        allowedNumbers(payload.facts, listOf(payload.observation, payload.nextStep) + payload.socraticQuestions)

    internal fun allowedNumbers(facts: List<GroundedFact>, groundedText: List<String>): List<NumericClaim> {
        val out = mutableListOf<NumericClaim>()
        for (f in facts) {
            val unit = unitOf(f.unit)
            out += NumericClaim(f.display, f.value, unit)
            if (f.key == "restitutionE") out += NumericClaim("${f.display}×100", f.value * 100.0, NumberUnit.PERCENT)
        }
        groundedText.forEach { out += parseClaims(it) }
        return out
    }

    private fun unitOf(u: String): NumberUnit = when (u) {
        "%" -> NumberUnit.PERCENT
        "°" -> NumberUnit.ANGLE
        "s" -> NumberUnit.TIME
        "1/s" -> NumberUnit.RATE
        "m/s²" -> NumberUnit.ACCEL
        else -> NumberUnit.RATIO
    }

    companion object {
        /** Phrases the tone rules ban (rule 5). Matched case-insensitively. */
        val BANNED = listOf(
            "you failed", "you fail", "you're wrong", "you are wrong", "that's wrong", "that is wrong",
            "wrong.", "incorrect", "you got it wrong", "your mistake", "stupid", "तुम असफल", "आप असफल", "गलत।",
        )

        fun bannedPhrases(text: String): List<String> {
            val lower = text.lowercase()
            return BANNED.filter { lower.contains(it) }
        }

        private val UNIT_PATTERNS: List<Pair<Regex, NumberUnit>> = listOf(
            Regex("""^\s*(?:per\s+second|/\s*s\b|1/s|प्रति\s+सेकंड)""", RegexOption.IGNORE_CASE) to NumberUnit.RATE,
            Regex("""^\s*(?:m/s²|m/s\^?2|metres?\s+per\s+second|meters?\s+per\s+second|मीटर\s+प्रति\s+सेकंड)""", RegexOption.IGNORE_CASE) to NumberUnit.ACCEL,
            Regex("""^\s*(?:%|percent|per\s*cent|प्रतिशत|टक्कर\s*%)""", RegexOption.IGNORE_CASE) to NumberUnit.PERCENT,
            Regex("""^\s*(?:°|degrees?|डिग्री)""", RegexOption.IGNORE_CASE) to NumberUnit.ANGLE,
            Regex("""^\s*(?:seconds?|secs?\b|s\b|सेकंड|सेकेंड)""", RegexOption.IGNORE_CASE) to NumberUnit.TIME,
        )

        private val DIGITS = Regex("""(?<![\p{L}\p{Nd}.])\p{Nd}+(?:[.,]\p{Nd}+)*""")
        private val LIST_MARKER = Regex("""(?m)^\s*\p{Nd}+[.)]\s+""")

        private val ONES = listOf(
            "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven",
            "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
        )
        private val TENS = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
        private val WORD_NUMBER = Regex(
            """\b(?:(?:${(ONES + TENS.drop(2) + "hundred").joinToString("|")})(?:[-\s]+|\b))+""",
            RegexOption.IGNORE_CASE,
        )

        internal fun unitAfter(text: String, end: Int): NumberUnit {
            val tail = text.substring(end, minOf(text.length, end + 24))
            return UNIT_PATTERNS.firstOrNull { it.first.containsMatchIn(tail) }?.second ?: NumberUnit.NONE
        }

        private fun asciiDigits(s: String): String =
            buildString { s.forEach { ch -> append(if (ch.isDigit()) Character.digit(ch, 10).toString() else ch) } }

        /** "1,000" → 1000, "1,76" → 1.76, "0.78" → 0.78. */
        internal fun toDouble(token: String): Double? {
            var t = asciiDigits(token)
            t = if (Regex("""^\d{1,3}(,\d{3})+$""").matches(t)) t.replace(",", "") else t.replace(',', '.')
            return t.toDoubleOrNull()
        }

        fun parseClaims(raw: String): List<NumericClaim> {
            val text = LIST_MARKER.replace(raw) { " ".repeat(it.value.length) }
            val claims = mutableListOf<NumericClaim>()
            for (m in DIGITS.findAll(text)) {
                val v = toDouble(m.value) ?: continue
                claims += NumericClaim(m.value, v, unitAfter(text, m.range.last + 1))
            }
            for (m in WORD_NUMBER.findAll(text)) {
                val v = wordsToNumber(m.value) ?: continue
                val unit = unitAfter(text, m.range.last + 1)
                if (unit != NumberUnit.NONE) claims += NumericClaim(m.value.trim(), v, unit)
            }
            return claims
        }

        internal fun wordsToNumber(words: String): Double? {
            var total = 0
            var current = 0
            var any = false
            for (w in words.lowercase().split(Regex("""[-\s]+""")).filter { it.isNotEmpty() }) {
                val one = ONES.indexOf(w)
                val ten = TENS.indexOf(w)
                when {
                    w == "hundred" -> { current = (if (current == 0) 1 else current) * 100; any = true }
                    one >= 0 -> { current += one; any = true }
                    ten >= 2 -> { current += ten * 10; any = true }
                    else -> return null
                }
            }
            total += current
            return if (any) total.toDouble() else null
        }
    }
}
