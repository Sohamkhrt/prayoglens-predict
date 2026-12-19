package com.prayoglens.ncert

/**
 * Rule-based reader for typed or OCR'd NCERT-style questions. It is the last tier of the reading
 * ladder (VLM → OCR + compact LLM → OCR + rules) and also what keeps the feature working on phones
 * with no model installed. It never solves anything: it only finds the topic, the numbers (converted
 * to SI) and what the question asks for.
 */
object NcertTextExtractor {
    private enum class Kind { SPEED, ACCEL, LENGTH, TIME, MASS, FORCE, ENERGY, POWER, ANGLE, RPM, FREQ, ANGVEL }

    private class Tok(val value: Double, val kind: Kind, val raw: String, val start: Int, val end: Int, val unit: String)

    private val NUM = Regex("""(?<![\w.])(-?\d+(?:\.\d+)?)\s*(km/h|km/hr|kmph|m/s²|m/s\^2|m/s2|m/s|rad/s|rpm|r\.p\.m|hz|km|cm|mm|kg|°|degrees?|deg|kw|w|n|j|min(?:utes?)?|s(?:ec(?:onds?)?)?|g|m)(?![A-Za-z²/])""", RegexOption.IGNORE_CASE)

    private fun tokens(text: String): List<Tok> = NUM.findAll(text).mapNotNull { m ->
        val v = m.groupValues[1].toDoubleOrNull() ?: return@mapNotNull null
        val u = m.groupValues[2].lowercase()
        val (si, kind) = when (u) {
            "km/h", "km/hr", "kmph" -> v / 3.6 to Kind.SPEED
            "m/s" -> v to Kind.SPEED
            "m/s²", "m/s^2", "m/s2" -> v to Kind.ACCEL
            "rad/s" -> v to Kind.ANGVEL
            "rpm", "r.p.m" -> v to Kind.RPM
            "hz" -> v to Kind.FREQ
            "km" -> v * 1000 to Kind.LENGTH
            "cm" -> v / 100 to Kind.LENGTH
            "mm" -> v / 1000 to Kind.LENGTH
            "m" -> v to Kind.LENGTH
            "kg" -> v to Kind.MASS
            "g" -> v / 1000 to Kind.MASS
            "°", "degree", "degrees", "deg" -> v to Kind.ANGLE
            "n" -> v to Kind.FORCE
            "j" -> v to Kind.ENERGY
            "w" -> v to Kind.POWER
            "kw" -> v * 1000 to Kind.POWER
            "min", "minute", "minutes" -> v * 60 to Kind.TIME
            else -> v to Kind.TIME
        }
        Tok(si, kind, m.value, m.range.first, m.range.last + 1, u)
    }.toList()

    private fun has(t: String, vararg words: String) = words.any { t.contains(it) }

    fun extract(text: String, ocrConfidence: Double = 1.0): ExtractedProblemSpec? {
        val t = text.replace('\n', ' ').replace(Regex("""\s+"""), " ").trim()
        val lower = t.lowercase()
        if (lower.length < 12) return null
        val toks = tokens(t)
        val topic = detectTopic(lower) ?: return null
        val used = mutableSetOf<Tok>()
        val givens = mutableListOf<Given>()
        fun ctx(tok: Tok) = lower.substring(maxOf(0, tok.start - 45), tok.start)
        fun after(tok: Tok) = lower.substring(tok.end, minOf(lower.length, tok.end + 30))
        fun take(name: String, kind: Kind, unit: String, pick: (Tok) -> Boolean = { true }, sign: Double = 1.0, scale: Double = 1.0) {
            if (givens.any { it.name == name }) return
            val tok = toks.firstOrNull { it.kind == kind && it !in used && pick(it) } ?: return
            used += tok; givens += Given(name, tok.value * sign * scale, unit)
        }
        val unknowns = mutableListOf<String>()
        when (topic) {
            NcertTopic.KINEMATICS_1D -> {
                take("u", Kind.SPEED, "m/s", { has(ctx(it), "initial", "starts with", "with a velocity", "with a speed", "moving at", "travelling at", "traveling at") || !has(ctx(it), "final", "reaches", "attains", "to a speed", "to a velocity") })
                if (has(lower, "from rest", "starts at rest", "at rest", "starting from rest", "starts from rest") && givens.none { it.name == "u" }) givens += Given("u", 0.0, "m/s")
                take("v", Kind.SPEED, "m/s", { has(ctx(it), "final", "reaches", "attains", "to a speed", "to a velocity", "to ") })
                if (has(lower, "comes to rest", "brought to rest", "stop", "to rest") && givens.none { it.name == "v" }) givens += Given("v", 0.0, "m/s")
                val retard = has(lower, "retard", "decelerat", "brak", "slow")
                take("a", Kind.ACCEL, "m/s²", sign = if (retard) -1.0 else 1.0)
                take("t", Kind.TIME, "s"); take("s", Kind.LENGTH, "m")
                if (has(lower, "distance", "displacement", "how far") && givens.none { it.name == "s" }) unknowns += "s"
                if (has(lower, "how long", "time taken", "find the time", "what time", "how much time") && givens.none { it.name == "t" }) unknowns += "t"
                if (has(lower, "find the acceleration", "what is the acceleration", "calculate the acceleration", "acceleration of") && givens.none { it.name == "a" }) unknowns += "a"
                if (has(lower, "final velocity", "final speed", "how fast", "its speed", "its velocity") && givens.none { it.name == "v" }) unknowns += "v"
            }
            NcertTopic.FREE_FALL -> {
                take("h", Kind.LENGTH, "m"); take("t", Kind.TIME, "s"); take("v", Kind.SPEED, "m/s")
                if (has(lower, "thrown downward", "thrown downwards", "hurled down")) { val sp = givens.firstOrNull { it.name == "v" }; if (sp != null) { givens.remove(sp); givens += Given("u", sp.value, "m/s") } }
                if (has(lower, "how long", "time taken", "find the time", "time to")) unknowns += "t"
                if (has(lower, "speed", "velocity") && givens.none { it.name == "v" } && has(lower, "reach", "hits", "strike", "just before", "with what")) unknowns += "v"
                if (has(lower, "height", "how high", "how far") && givens.none { it.name == "h" }) unknowns += "h"
            }
            NcertTopic.PROJECTILE -> {
                take("u", Kind.SPEED, "m/s"); take("theta", Kind.ANGLE, "°")
                if (givens.none { it.name == "theta" } && has(lower, "horizontally")) givens += Given("theta", 0.0, "°")
                take("h0", Kind.LENGTH, "m", { has(ctx(it), "height", "cliff", "tower", "building", "roof", "table", "from a") })
                if (has(lower, "range", "horizontal distance", "how far", "lands")) unknowns += "R"
                if (has(lower, "time of flight", "how long", "time taken", "in the air")) unknowns += "T"
                if (has(lower, "maximum height", "greatest height", "highest point", "how high")) unknowns += "H"
            }
            NcertTopic.SHM_PENDULUM -> {
                take("L", Kind.LENGTH, "m"); take("T", Kind.TIME, "s"); take("theta0", Kind.ANGLE, "°")
                if (has(lower, "time period", "period of")) unknowns += "T"
                if (has(lower, "frequency")) unknowns += "f"
                if (has(lower, "length of") && givens.none { it.name == "L" } && (has(lower, "find the length", "what is the length", "calculate the length"))) unknowns += "L"
                if (has(lower, "acceleration due to gravity", "value of g", "find g")) unknowns += "g"
                if (unknowns.isEmpty()) unknowns += "T"
            }
            NcertTopic.WORK_ENERGY -> {
                take("m", Kind.MASS, "kg"); take("v", Kind.SPEED, "m/s"); take("F", Kind.FORCE, "N"); take("t", Kind.TIME, "s")
                take("theta", Kind.ANGLE, "°")
                take("h", Kind.LENGTH, "m", { has(ctx(it), "height", "from a", "at a height", "above", "drop", "fall") || has(after(it), "high", "above") })
                take("d", Kind.LENGTH, "m")
                if (has(lower, "kinetic energy")) unknowns += "KE"
                if (has(lower, "potential energy")) unknowns += "PE"
                if (has(lower, "work done", "work is done", "find the work", "calculate the work")) unknowns += "W"
                if (has(lower, "power")) unknowns += "P"
                if (has(lower, "speed with which", "speed just before", "velocity just before", "reaches the ground with")) unknowns += "v"
            }
            NcertTopic.CIRCULAR_MOTION -> {
                take("r", Kind.LENGTH, "m"); take("v", Kind.SPEED, "m/s"); take("m", Kind.MASS, "kg")
                take("rpm", Kind.RPM, "rpm"); take("T", Kind.TIME, "s"); take("f", Kind.FREQ, "Hz"); take("omega", Kind.ANGVEL, "rad/s")
                if (has(lower, "centripetal acceleration", "acceleration")) unknowns += "ac"
                if (has(lower, "centripetal force", "tension", "force")) unknowns += "Fc"
                if (has(lower, "angular speed", "angular velocity")) unknowns += "omega"
                if (has(lower, "linear speed", "find the speed", "what is the speed")) unknowns += "v"
                if (has(lower, "time period", "period of")) unknowns += "T"
            }
            NcertTopic.OPTICS_MIRROR, NcertTopic.OPTICS_LENS -> {
                val concave = has(lower, "concave")
                val fSign = if (concave && topic == NcertTopic.OPTICS_MIRROR || !concave && topic == NcertTopic.OPTICS_LENS) -1.0 else 1.0
                val lensSign = if (topic == NcertTopic.OPTICS_LENS) (if (concave) -1.0 else 1.0) else fSign
                val mirrorSign = if (topic == NcertTopic.OPTICS_MIRROR) (if (concave) -1.0 else 1.0) else lensSign
                take("f", Kind.LENGTH, "cm", { has(ctx(it), "focal") }, sign = mirrorSign, scale = 100.0)
                take("R", Kind.LENGTH, "cm", { has(ctx(it), "radius of curvature", "curvature") }, sign = mirrorSign, scale = 100.0)
                take("ho", Kind.LENGTH, "cm", { has(ctx(it), "height") || has(after(it), "tall", "high") }, scale = 100.0)
                take("u", Kind.LENGTH, "cm", { has(ctx(it), "object", "placed", "in front", "from the") || has(after(it), "in front", "from the") }, sign = -1.0, scale = 100.0)
                if (has(lower, "image distance", "position of the image", "where is the image", "where does the image", "location of the image", "image formed", "find the image", "nature and position")) unknowns += "v"
                if (has(lower, "magnification")) unknowns += "m"
                if (has(lower, "size of the image", "height of the image")) unknowns += "hi"
                if (has(lower, "find the focal", "what is the focal", "calculate the focal") && givens.none { it.name == "f" }) unknowns += "f"
                if (has(lower, "object distance") && has(lower, "find the object", "what is the object")) unknowns += "u"
                if (unknowns.isEmpty()) unknowns += "v"
            }
            NcertTopic.VECTORS -> {
                val forces = toks.filter { it.kind == Kind.FORCE || it.kind == Kind.SPEED || it.kind == Kind.LENGTH || it.kind == Kind.ACCEL }.take(2)
                forces.getOrNull(0)?.let { used += it; givens += Given("A", it.value) }
                forces.getOrNull(1)?.let { used += it; givens += Given("B", it.value) }
                take("angle", Kind.ANGLE, "°")
                if (has(lower, "perpendicular", "right angle", "at right angles") && givens.none { it.name == "angle" }) givens += Given("angle", 90.0, "°")
                unknowns += "R"
                if (has(lower, "direction")) unknowns += "alpha"
            }
        }
        if (givens.isEmpty()) return null
        // Confidence: how much of the question's numbers were understood, scaled by the OCR confidence.
        val numbersSeen = Regex("""(?<![\w.])\d+(?:\.\d+)?""").findAll(t).count()
        val understood = (givens.size.toDouble() / max(numbersSeen, givens.size).coerceAtLeast(1)).coerceIn(0.0, 1.0)
        val cue = if (unknowns.isNotEmpty()) 1.0 else 0.8
        val confidence = (0.45 + 0.5 * understood) * cue * ocrConfidence.coerceIn(0.0, 1.0)
        return ExtractedProblemSpec(topic, givens, unknowns.distinct(), NcertSolver.defaultDiagram(topic), confidence.coerceIn(0.0, 1.0), t, source = "rules")
    }

    private fun max(a: Int, b: Int) = if (a > b) a else b

    private fun detectTopic(l: String): NcertTopic? = when {
        // Bounce questions belong to the lab flow (restitution, energy loss per bounce): never read them as free fall.
        has(l, "bounce", "restitution", "rebound") -> null
        has(l, "concave mirror", "convex mirror", "spherical mirror", "concave lens") && has(l, "mirror") -> NcertTopic.OPTICS_MIRROR
        has(l, "convex lens", "concave lens", "thin lens", " lens") -> NcertTopic.OPTICS_LENS
        has(l, "mirror") -> NcertTopic.OPTICS_MIRROR
        has(l, "pendulum", "simple harmonic") -> NcertTopic.SHM_PENDULUM
        has(l, "resultant", "two vectors", "two forces", "vector sum", "vectors a and b") -> NcertTopic.VECTORS
        has(l, "kinetic energy", "potential energy", "work done", "power of", "horsepower", "work is done", "conservation of energy", "energy conservation", "find the power") -> NcertTopic.WORK_ENERGY
        has(l, "projectile", "angle of projection", "projected", "horizontally from", "thrown horizontally", "fired horizontally", "at an angle of", "above the horizontal") -> NcertTopic.PROJECTILE
        has(l, "circle", "circular", "revolution", "rpm", "orbit", "whirled", "radius of the path") -> NcertTopic.CIRCULAR_MOTION
        has(l, "freely", "free fall", "dropped", "falls from", "drops from", "released from a height", "falling from") -> NcertTopic.FREE_FALL
        has(l, "accelerat", "retard", "decelerat", "uniform velocity", "starts from rest", "brakes", "initial velocity", "initial speed") -> NcertTopic.KINEMATICS_1D
        else -> null
    }
}
