package com.prayoglens.ncert

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

sealed interface NcertSolveOutcome {
    data class Solved(val solution: VerifiedSolution, val scene: AnimationSceneSpec) : NcertSolveOutcome
    /** The values cannot be solved as written. [message] is shame-free and says what to do next. */
    data class Unsolvable(val message: String) : NcertSolveOutcome
}

/**
 * Closed-form NCERT Class 9-12 solver. It is the only place that computes numbers for the
 * "Scan a question" flow: a VLM may *read* the question, never answer it.
 *
 * Symbols (SI unless the unit is stated):
 * - KINEMATICS_1D: u, v, a, t, s
 * - FREE_FALL: u (downward, default 0), v, t, h, g
 * - PROJECTILE: u, theta (deg above horizontal), h0 (launch height), g; outputs T, R, H
 * - SHM_PENDULUM: L, T, g, theta0 (deg); outputs T, f, omega, L, g, vmax
 * - WORK_ENERGY: m, v, h, F, d, theta (deg), t, KE, W, g; outputs KE, PE, W, P, v, h
 * - CIRCULAR_MOTION: r, v, T, f, omega, rpm, m; outputs v, omega, T, f, ac, Fc
 * - OPTICS_MIRROR / OPTICS_LENS (Cartesian signs, any length unit): u, v, f, R, ho; outputs v, u, f, m, hi
 * - VECTORS: A, B, angle (deg between them); outputs R, alpha
 */
class NcertSolver {

    fun solve(spec: ExtractedProblemSpec): NcertSolveOutcome {
        val bad = spec.givens.firstOrNull { !it.value.isFinite() }
        if (bad != null) return NcertSolveOutcome.Unsolvable("The value for ${bad.name} could not be read as a number. Please crop the numbers and retake the photo.")
        val known = LinkedHashMap<String, Double>()
        spec.givens.forEach { known[it.name] = it.value }
        return try {
            when (spec.topic) {
                NcertTopic.KINEMATICS_1D -> kinematics(spec, known, free = false)
                NcertTopic.FREE_FALL -> kinematics(spec, known, free = true)
                NcertTopic.PROJECTILE -> projectile(spec, known)
                NcertTopic.SHM_PENDULUM -> pendulum(spec, known)
                NcertTopic.WORK_ENERGY -> workEnergy(spec, known)
                NcertTopic.CIRCULAR_MOTION -> circular(spec, known)
                NcertTopic.OPTICS_MIRROR -> optics(spec, known, lens = false)
                NcertTopic.OPTICS_LENS -> optics(spec, known, lens = true)
                NcertTopic.VECTORS -> vectors(spec, known)
            }
        } catch (e: NeedsMore) {
            NcertSolveOutcome.Unsolvable(e.message ?: "I need a little more information to solve this.")
        }
    }

    private class NeedsMore(message: String) : Exception(message)

    // ---------------------------------------------------------------- worked-solution helpers

    private class Worked(topic: NcertTopic, private val spec: ExtractedProblemSpec) {
        val givens = mutableListOf<AnswerValue>()
        val results = LinkedHashMap<String, AnswerValue>()
        val steps = mutableListOf<SolutionStepSpec>()
        val assumptions = mutableListOf<String>()
        val topic = topic

        fun given(key: String, label: String, v: Double, unit: String) { givens += AnswerValue(key, label, v, unit) }
        fun result(key: String, label: String, v: Double, unit: String) { results[key] = AnswerValue(key, label, v, unit) }
        fun step(title: String, formula: String, working: String) { steps += SolutionStepSpec(title, formula, working) }

        fun finish(check: Boolean, scene: (List<SolutionStepSpec>, String) -> AnimationSceneSpec, wanted: List<String> = spec.unknowns): NcertSolveOutcome {
            val chosen = if (wanted.isEmpty()) results.values.toList() else wanted.map { w ->
                results[w] ?: throw NeedsMore("I could not work out $w from the numbers I read. Please check them or crop the equation and retake the photo.")
            }
            if (chosen.isEmpty()) throw NeedsMore("I could not tell what the question asks for. Please crop the question line and retake the photo.")
            val finalAnswer = chosen.joinToString("; ") { "${it.key} = ${it.display}" }
            val sol = VerifiedSolution(topic, givens, chosen, steps.toList(), finalAnswer, chosen.first().unit, check, assumptions.toList())
            return NcertSolveOutcome.Solved(sol, scene(steps, finalAnswer))
        }
    }

    private fun n(v: Double) = Fmt2.num(v)
    private fun rel(a: Double, b: Double) = if (a == b) 0.0 else abs(a - b) / max(abs(b), 1e-12)

    private fun need(known: Map<String, Double>, vararg keys: String) {
        val missing = keys.filter { it !in known }
        if (missing.isNotEmpty()) throw NeedsMore("I need ${missing.joinToString(" and ")} to solve this. Please check the numbers or crop the equation and retake the photo.")
    }

    // ---------------------------------------------------------------- kinematics & free fall

    private class Rule(val target: String, val needs: List<String>, val formula: String, val compute: (Map<String, Double>) -> Double?)

    private val suvatRules: List<Rule> = listOf(
        Rule("v", listOf("u", "a", "t"), "v = u + at") { it["u"]!! + it["a"]!! * it["t"]!! },
        Rule("u", listOf("v", "a", "t"), "u = v − at") { it["v"]!! - it["a"]!! * it["t"]!! },
        Rule("a", listOf("u", "v", "t"), "a = (v − u) / t") { if (it["t"] != 0.0) (it["v"]!! - it["u"]!!) / it["t"]!! else null },
        Rule("t", listOf("u", "v", "a"), "t = (v − u) / a") { if (it["a"] != 0.0) (it["v"]!! - it["u"]!!) / it["a"]!! else null },
        Rule("s", listOf("u", "v", "t"), "s = (u + v) t / 2") { (it["u"]!! + it["v"]!!) * it["t"]!! / 2 },
        Rule("t", listOf("u", "v", "s"), "t = 2s / (u + v)") { if (it["u"]!! + it["v"]!! != 0.0) 2 * it["s"]!! / (it["u"]!! + it["v"]!!) else null },
        Rule("u", listOf("v", "s", "t"), "u = 2s/t − v") { if (it["t"] != 0.0) 2 * it["s"]!! / it["t"]!! - it["v"]!! else null },
        Rule("v", listOf("u", "s", "t"), "v = 2s/t − u") { if (it["t"] != 0.0) 2 * it["s"]!! / it["t"]!! - it["u"]!! else null },
        Rule("s", listOf("u", "a", "t"), "s = ut + ½at²") { it["u"]!! * it["t"]!! + 0.5 * it["a"]!! * it["t"]!!.let { t -> t * t } },
        Rule("a", listOf("u", "s", "t"), "a = 2(s − ut) / t²") { if (it["t"] != 0.0) 2 * (it["s"]!! - it["u"]!! * it["t"]!!) / (it["t"]!! * it["t"]!!) else null },
        Rule("u", listOf("a", "s", "t"), "u = s/t − ½at") { if (it["t"] != 0.0) it["s"]!! / it["t"]!! - 0.5 * it["a"]!! * it["t"]!! else null },
        Rule("s", listOf("u", "v", "a"), "s = (v² − u²) / 2a") { if (it["a"] != 0.0) (it["v"]!!.let { v -> v * v } - it["u"]!!.let { u -> u * u }) / (2 * it["a"]!!) else null },
        Rule("a", listOf("u", "v", "s"), "a = (v² − u²) / 2s") { if (it["s"] != 0.0) (it["v"]!!.let { v -> v * v } - it["u"]!!.let { u -> u * u }) / (2 * it["s"]!!) else null },
        Rule("t", listOf("u", "a", "s"), "s = ut + ½at²  (smallest positive t)") { k ->
            val u = k["u"]!!; val a = k["a"]!!; val s = k["s"]!!
            if (a == 0.0) (if (u != 0.0 && s / u > 0) s / u else null)
            else {
                val disc = u * u + 2 * a * s
                if (disc < 0) null else listOf((-u - sqrt(disc)) / a, (-u + sqrt(disc)) / a).filter { it > 1e-12 }.minOrNull()
            }
        },
        Rule("v", listOf("u", "a", "s"), "v² = u² + 2as") { k ->
            val u = k["u"]!!; val a = k["a"]!!; val s = k["s"]!!
            val sq = u * u + 2 * a * s
            if (sq < 0) null else {
                val turned = a * u < 0 && abs(s) > abs(u * u / (2 * a))
                val dir = if (u != 0.0) sign(u) else sign(a)
                (if (turned) -dir else dir) * sqrt(sq)
            }
        },
        Rule("u", listOf("v", "a", "s"), "u² = v² − 2as") { k ->
            val sq = k["v"]!! * k["v"]!! - 2 * k["a"]!! * k["s"]!!
            if (sq < 0) null else (if (k["v"]!! != 0.0) sign(k["v"]!!) else 1.0) * sqrt(sq)
        },
    )

    private fun kinematics(spec: ExtractedProblemSpec, input: Map<String, Double>, free: Boolean): NcertSolveOutcome {
        val g = input["g"] ?: 9.8
        val sym = if (free) mapOf("s" to "h", "a" to "g") else mapOf("s" to "s", "a" to "a")
        val k = LinkedHashMap<String, Double>()
        listOf("u", "v", "a", "t", "s").forEach { key ->
            val src = if (free) when (key) { "s" -> "h"; "a" -> "g"; else -> key } else key
            input[src]?.let { k[key] = it }
        }
        val w = Worked(spec.topic, spec)
        if (free) {
            if ("u" !in k) { k["u"] = 0.0; w.assumptions += "Dropped from rest: u = 0." }
            k["a"] = g
            if (input["g"] == null) w.assumptions += "g = 9.8 m/s² (NCERT value)."
            w.assumptions += "Downward is positive; air resistance ignored."
        }
        if (k.size < 3) throw NeedsMore("I need three of u, v, a, t and s to solve this. Please check the numbers or crop the equation and retake the photo.")
        val unitOf = mapOf("u" to "m/s", "v" to "m/s", "a" to "m/s²", "t" to "s", "s" to "m")
        val label = mapOf("u" to "Initial speed u", "v" to "Final speed v", "a" to if (free) "Acceleration g" else "Acceleration a", "t" to "Time t", "s" to if (free) "Height h" else "Displacement s")
        k.forEach { (key, v) -> w.given(sym[key] ?: key, label.getValue(key), v, unitOf.getValue(key)) }
        val solved = LinkedHashMap(k)
        var progress = true
        var guard = 0
        while (progress && solved.size < 5 && guard++ < 10) {
            progress = false
            for (target in listOf("t", "v", "u", "a", "s")) {
                if (target in solved) continue
                val rule = suvatRules.firstOrNull { it.target == target && it.needs.all { n -> n in solved } } ?: continue
                val value = rule.compute(solved) ?: continue
                solved[target] = value
                val shown = sym[target] ?: target
                val args = rule.needs.joinToString(", ") { nm -> "${sym[nm] ?: nm} = ${n(solved.getValue(nm))}" }
                val formula = if (free) rule.formula.replace(Regex("""\ba\b"""), "g").replace(Regex("""\bs\b"""), "h") else rule.formula
                w.step("Find $shown", formula,
                    "$args → $shown = ${n(value)} ${unitOf.getValue(target)}")
                w.result(shown, label.getValue(target), value, unitOf.getValue(target))
                progress = true
            }
        }
        if (solved.size < 5) throw NeedsMore("These numbers do not give a real solution (for example the object never reaches that point). Please check them and retake the photo.")
        // Independent check: integrate the motion numerically and compare the displacement and speed.
        val u = solved.getValue("u"); val a = solved.getValue("a"); val t = solved.getValue("t")
        if (t <= 0.0) throw NeedsMore("The time came out zero or negative, so these numbers do not describe a forward motion. Please check them and retake the photo.")
        val ok = integrate(u, a, t).let { (pos, vel) -> rel(pos, solved.getValue("s")) < 0.005 + 1e-9 && (abs(vel - solved.getValue("v")) <= 0.005 * max(abs(vel), 1.0)) }
        val wanted = spec.unknowns.ifEmpty { listOf("u", "v", "a", "t", "s").filter { it !in k }.map { sym.getValue(it) } }
        return w.finish(ok, { steps, answer ->
            val dur = (abs(t) * 1000).coerceIn(3000.0, 7000.0)
            if (free) fallScene(spec, solved, g, dur.toLong(), steps, answer) else lineScene(spec, solved, dur.toLong(), steps, answer)
        }, wanted = wanted)
    }

    private fun integrate(u: Double, a: Double, t: Double): Pair<Double, Double> {
        val steps = 20000
        val dt = t / steps
        var x = 0.0; var v = u
        repeat(steps) { x += v * dt + 0.5 * a * dt * dt; v += a * dt }
        return x to v
    }

    // ---------------------------------------------------------------- projectile

    private fun projectile(spec: ExtractedProblemSpec, k: Map<String, Double>): NcertSolveOutcome {
        need(k, "u")
        val w = Worked(spec.topic, spec)
        val u = k.getValue("u"); val th = k["theta"] ?: 0.0; val h0 = k["h0"] ?: 0.0; val g = k["g"] ?: 9.8
        if (u <= 0 || g <= 0 || h0 < 0 || th !in -90.0..90.0) throw NeedsMore("Those values do not describe a projectile (speed must be positive, angle between −90° and 90°). Please check them.")
        if ("theta" !in k) w.assumptions += "Launched horizontally (θ = 0°)."
        if ("g" !in k) w.assumptions += "g = 9.8 m/s² (NCERT value)."
        w.assumptions += "Air resistance ignored; flat ground."
        w.given("u", "Launch speed u", u, "m/s"); w.given("theta", "Angle θ", th, "°")
        if (h0 > 0) w.given("h0", "Launch height h₀", h0, "m")
        val rad = Math.toRadians(th)
        val ux = u * cos(rad); val uy = u * sin(rad)
        w.step("Split the velocity", "uₓ = u cosθ,  u_y = u sinθ", "uₓ = ${n(u)} × cos ${n(th)}° = ${n(ux)} m/s;  u_y = ${n(uy)} m/s")
        val tf = (uy + sqrt(uy * uy + 2 * g * h0)) / g
        w.step("Time of flight", if (h0 > 0) "T = (u_y + √(u_y² + 2gh₀)) / g" else "T = 2u sinθ / g", "T = ${n(tf)} s")
        val range = ux * tf
        w.step("Range", "R = uₓ T", "R = ${n(ux)} × ${n(tf)} = ${n(range)} m")
        val hmax = h0 + (if (uy > 0) uy * uy / (2 * g) else 0.0)
        w.step("Greatest height", "H = h₀ + u_y² / 2g", "H = ${n(hmax)} m")
        w.result("T", "Time of flight T", tf, "s"); w.result("R", "Range R", range, "m"); w.result("H", "Maximum height H", hmax, "m")
        // Check: step the equations of motion (semi-implicit Euler, dt = 1 µs·scale) until it lands.
        val dt = tf / 200000
        var x = 0.0; var y = h0; var vy = uy; var tt = 0.0; var yMax = h0
        while (y >= 0 && tt < tf * 1.5) { vy -= g * dt; y += vy * dt; x += ux * dt; tt += dt; yMax = max(yMax, y) }
        val ok = rel(tt, tf) < 0.005 && rel(x, range) < 0.005 && (abs(yMax - hmax) <= 0.005 * max(hmax, 1e-3))
        return w.finish(ok, { steps, answer -> projectileScene(u, th, h0, g, tf, steps, answer, spec) })
    }

    // ---------------------------------------------------------------- pendulum / SHM

    private fun pendulum(spec: ExtractedProblemSpec, k: Map<String, Double>): NcertSolveOutcome {
        val w = Worked(spec.topic, spec)
        val g = k["g"] ?: 9.8
        if ("g" !in k) w.assumptions += "g = 9.8 m/s² (NCERT value)."
        w.assumptions += "Small-angle swings: T = 2π√(L/g)."
        var len = k["L"]; var per = k["T"]
        if (len != null) w.given("L", "Length L", len, "m")
        if (per != null) w.given("T", "Period T", per, "s")
        if (len == null && per == null) throw NeedsMore("I need the length L or the period T of the pendulum. Please crop the numbers and retake the photo.")
        var gOut = g
        if (len != null && per != null && "g" !in k) {
            gOut = 4 * PI * PI * len / (per * per)
            w.step("Find g", "g = 4π²L / T²", "g = 4π² × ${n(len)} / ${n(per)}² = ${n(gOut)} m/s²")
            w.result("g", "Gravity g", gOut, "m/s²")
        } else if (per == null) {
            per = 2 * PI * sqrt(len!! / g)
            w.step("Find T", "T = 2π√(L/g)", "T = 2π × √(${n(len)} / ${n(g)}) = ${n(per)} s")
        } else if (len == null) {
            len = g * per * per / (4 * PI * PI)
            w.step("Find L", "L = gT² / 4π²", "L = ${n(g)} × ${n(per)}² / 4π² = ${n(len)} m")
            w.result("L", "Length L", len, "m")
        }
        val period = per ?: 2 * PI * sqrt(len!! / gOut)
        val length = len ?: gOut * period * period / (4 * PI * PI)
        w.result("T", "Period T", period, "s")
        val omega = 2 * PI / period
        w.step("Frequency", "f = 1 / T,  ω = 2π / T", "f = 1 / ${n(period)} = ${n(1 / period)} Hz;  ω = ${n(omega)} rad/s")
        w.result("f", "Frequency f", 1 / period, "Hz"); w.result("omega", "Angular frequency ω", omega, "rad/s")
        val th0 = k["theta0"]
        if (th0 != null && th0 > 0 && th0 < 90) {
            w.given("theta0", "Amplitude θ₀", th0, "°")
            val vmax = sqrt(2 * gOut * length * (1 - cos(Math.toRadians(th0))))
            w.step("Speed at the lowest point", "v = √(2gL(1 − cosθ₀))", "v = √(2 × ${n(gOut)} × ${n(length)} × (1 − cos ${n(th0)}°)) = ${n(vmax)} m/s")
            w.result("vmax", "Speed at the lowest point", vmax, "m/s")
        }
        // Check: integrate x'' = −(g/L) x and time the first pass through zero (T/4).
        val dt = period / 200000
        var x = 1.0; var v = 0.0; var tt = 0.0; var crossings = 0 // first zero crossing is a quarter period
        var prev = x
        while (crossings < 1 && tt < period * 3) {
            v -= (gOut / length) * x * dt; x += v * dt; tt += dt
            if (prev > 0 && x <= 0 || prev < 0 && x >= 0) crossings++
            prev = x
        }
        val ok = rel(tt * 4, period) < 0.005
        val th = th0?.takeIf { it > 0 && it < 90 } ?: 10.0
        if (th0 == null || th0 <= 0 || th0 >= 90) w.assumptions += "Animation uses a 10° swing; the period does not depend on it for small angles."
        return w.finish(ok, { steps, answer -> pendulumScene(length, th, period, steps, answer, spec) })
    }

    // ---------------------------------------------------------------- work, energy, power

    private fun workEnergy(spec: ExtractedProblemSpec, k: Map<String, Double>): NcertSolveOutcome {
        val w = Worked(spec.topic, spec)
        val g = k["g"] ?: 9.8
        val m = k["m"]
        if ("g" !in k) w.assumptions += "g = 9.8 m/s² (NCERT value)."
        k["m"]?.let { w.given("m", "Mass m", it, "kg") }
        k["v"]?.let { w.given("v", "Speed v", it, "m/s") }
        k["h"]?.let { w.given("h", "Height h", it, "m") }
        k["F"]?.let { w.given("F", "Force F", it, "N") }
        k["d"]?.let { w.given("d", "Distance d", it, "m") }
        k["t"]?.let { w.given("t", "Time t", it, "s") }
        k["W"]?.let { w.given("W", "Work W", it, "J") }
        k["KE"]?.let { w.given("KE", "Kinetic energy", it, "J") }
        var work: Double? = k["W"]
        if (work == null && k["F"] != null && k["d"] != null) {
            val th = k["theta"] ?: 0.0
            work = k["F"]!! * k["d"]!! * cos(Math.toRadians(th))
            w.step("Work done", "W = F d cosθ", "W = ${n(k["F"]!!)} × ${n(k["d"]!!)} × cos ${n(th)}° = ${n(work)} J")
            w.result("W", "Work done W", work, "J")
        }
        var ke: Double? = k["KE"]
        if (ke == null && m != null && k["v"] != null) {
            ke = 0.5 * m * k["v"]!! * k["v"]!!
            w.step("Kinetic energy", "KE = ½ m v²", "KE = ½ × ${n(m)} × ${n(k["v"]!!)}² = ${n(ke)} J")
            w.result("KE", "Kinetic energy", ke, "J")
        }
        if (m != null && k["h"] != null) {
            val pe = m * g * k["h"]!!
            w.step("Potential energy", "PE = m g h", "PE = ${n(m)} × ${n(g)} × ${n(k["h"]!!)} = ${n(pe)} J")
            w.result("PE", "Potential energy", pe, "J")
        }
        var speed: Double? = k["v"]
        if (speed == null) {
            when {
                ke != null && m != null -> { speed = sqrt(2 * ke / m); w.step("Speed from energy", "v = √(2 KE / m)", "v = √(2 × ${n(ke)} / ${n(m)}) = ${n(speed)} m/s") }
                k["h"] != null -> { speed = sqrt(2 * g * k["h"]!!); w.step("Speed after falling h", "v = √(2 g h)", "v = √(2 × ${n(g)} × ${n(k["h"]!!)}) = ${n(speed)} m/s") }
                work != null && m != null && work >= 0 -> { speed = sqrt(2 * work / m); w.step("Work–energy theorem (from rest)", "v = √(2W / m)", "v = √(2 × ${n(work)} / ${n(m)}) = ${n(speed)} m/s") }
            }
            speed?.let { w.result("v", "Speed v", it, "m/s") }
        }
        if (k["h"] == null && k["v"] != null && k["KE"] == null && m == null) {
            val hh = k["v"]!!.let { it * it / (2 * g) }
            w.step("Height reached", "h = v² / 2g", "h = ${n(k["v"]!!)}² / (2 × ${n(g)}) = ${n(hh)} m")
            w.result("h", "Height h", hh, "m")
        }
        if (work != null && k["t"] != null && k["t"]!! > 0) {
            val p = work / k["t"]!!
            w.step("Power", "P = W / t", "P = ${n(work)} / ${n(k["t"]!!)} = ${n(p)} W")
            w.result("P", "Power P", p, "W")
        } else if (k["F"] != null && speed != null) {
            val p = k["F"]!! * speed
            w.step("Power", "P = F v", "P = ${n(k["F"]!!)} × ${n(speed)} = ${n(p)} W")
            w.result("P", "Power P", p, "W")
        }
        if (w.results.isEmpty()) throw NeedsMore("I could not find enough values for work, energy or power. Please check the numbers or crop the equation and retake the photo.")
        // Check: energy bookkeeping must close — rebuild every result a second way.
        val ok = w.results.values.all { r ->
            when (r.key) {
                "KE" -> speed == null || m == null || rel(r.value, 0.5 * m * speed * speed) < 0.005
                "PE" -> m == null || k["h"] == null || rel(r.value, m * g * k["h"]!!) < 0.005
                "v" -> k["h"] == null || rel(r.value * r.value / (2 * g), k["h"]!!) < 0.005 || ke != null
                "W" -> k["F"] == null || k["d"] == null || rel(r.value, k["F"]!! * k["d"]!! * cos(Math.toRadians(k["theta"] ?: 0.0))) < 0.005
                else -> true
            }
        }
        val mode = when { k["h"] != null -> 0; k["F"] != null && k["d"] != null -> 1; else -> 2 }
        return w.finish(ok, { steps, answer -> energyScene(mode, k, g, speed, work, steps, answer, spec) })
    }

    // ---------------------------------------------------------------- circular motion

    private fun circular(spec: ExtractedProblemSpec, k: Map<String, Double>): NcertSolveOutcome {
        val w = Worked(spec.topic, spec)
        var r = k["r"]; var v = k["v"]; var per = k["T"]; var f = k["f"]; var om = k["omega"]; val m = k["m"]
        k["rpm"]?.let { rpm -> f = f ?: (rpm / 60.0); w.step("Convert rpm", "f = rpm / 60", "f = ${n(rpm)} / 60 = ${n(rpm / 60)} Hz") }
        r?.let { w.given("r", "Radius r", it, "m") }; v?.let { w.given("v", "Speed v", it, "m/s") }
        per?.let { w.given("T", "Period T", it, "s") }; f?.let { w.given("f", "Frequency f", it, "Hz") }
        om?.let { w.given("omega", "Angular speed ω", it, "rad/s") }; m?.let { w.given("m", "Mass m", it, "kg") }
        if (per == null) per = f?.let { 1 / it } ?: om?.let { 2 * PI / it }
        if (om == null) om = per?.let { 2 * PI / it } ?: if (v != null && r != null) v / r else null
        if (per == null) per = om?.let { 2 * PI / it }
        if (f == null) f = per?.let { 1 / it }
        if (v == null && om != null && r != null) { v = om * r; w.step("Speed", "v = ω r", "v = ${n(om)} × ${n(r)} = ${n(v)} m/s"); w.result("v", "Speed v", v, "m/s") }
        if (r == null && v != null && om != null) { r = v / om; w.step("Radius", "r = v / ω", "r = ${n(v)} / ${n(om)} = ${n(r)} m"); w.result("r", "Radius r", r, "m") }
        if (r == null || v == null || om == null) throw NeedsMore("I need the radius and one of speed, period, frequency or angular speed. Please crop the numbers and retake the photo.")
        w.step("Angular speed", "ω = 2π / T = 2π f = v / r", "ω = ${n(om)} rad/s")
        w.result("omega", "Angular speed ω", om, "rad/s"); per?.let { w.result("T", "Period T", it, "s") }; f?.let { w.result("f", "Frequency f", it, "Hz") }
        val ac = v * v / r
        w.step("Centripetal acceleration", "aₙ = v² / r = ω² r", "aₙ = ${n(v)}² / ${n(r)} = ${n(ac)} m/s²")
        w.result("ac", "Centripetal acceleration", ac, "m/s²")
        if (m != null) {
            val fc = m * ac
            w.step("Centripetal force", "F = m v² / r", "F = ${n(m)} × ${n(ac)} = ${n(fc)} N")
            w.result("Fc", "Centripetal force", fc, "N")
        }
        val ok = rel(om * om * r, ac) < 0.005 && (per == null || rel(2 * PI * r / per, v) < 0.005 || k["v"] != null && rel(2 * PI * r / per, v) < 0.02)
        val period = per ?: 2 * PI / om
        return w.finish(ok, { steps, answer -> circleScene(r, v, om, period, steps, answer, spec) })
    }

    // ---------------------------------------------------------------- optics (Cartesian sign convention)

    private fun optics(spec: ExtractedProblemSpec, k: Map<String, Double>, lens: Boolean): NcertSolveOutcome {
        val w = Worked(spec.topic, spec)
        val unit = spec.givens.firstOrNull { it.name == "u" }?.unit?.takeIf { it.isNotBlank() } ?: "cm"
        var u = k["u"]; var v = k["v"]; var f = k["f"]
        if (f == null && k["R"] != null && !lens) { f = k["R"]!! / 2; w.step("Focal length", "f = R / 2", "f = ${n(k["R"]!!)} / 2 = ${n(f)} $unit") }
        u?.let { w.given("u", "Object distance u", it, unit) }; v?.let { w.given("v", "Image distance v", it, unit) }; f?.let { w.given("f", "Focal length f", it, unit) }
        k["ho"]?.let { w.given("ho", "Object height", it, unit) }
        w.assumptions += "Cartesian sign convention: distances measured from the ${if (lens) "lens" else "mirror"} pole, light travelling left to right."
        val formula = if (lens) "1/v − 1/u = 1/f" else "1/v + 1/u = 1/f"
        if (v == null && u != null && f != null) {
            if (u == 0.0 || f == 0.0) throw NeedsMore("The object distance or focal length is zero, which has no image. Please check the numbers.")
            val vv = if (lens) 1 / (1 / f + 1 / u) else 1 / (1 / f - 1 / u)
            if (!vv.isFinite()) throw NeedsMore("The object is at the focus, so the image forms at infinity. Please check the numbers.")
            v = vv
            w.step("Image distance", formula, if (lens) "1/v = 1/${n(f)} + 1/${n(u)} → v = ${n(v)} $unit" else "1/v = 1/${n(f)} − 1/${n(u)} → v = ${n(v)} $unit")
            w.result("v", "Image distance v", v, unit)
        } else if (u == null && v != null && f != null) {
            u = if (lens) 1 / (1 / v - 1 / f) else 1 / (1 / f - 1 / v)
            w.step("Object distance", formula, "u = ${n(u)} $unit"); w.result("u", "Object distance u", u, unit)
        } else if (f == null && u != null && v != null) {
            f = if (lens) 1 / (1 / v - 1 / u) else 1 / (1 / v + 1 / u)
            w.step("Focal length", formula, "f = ${n(f)} $unit"); w.result("f", "Focal length f", f, unit)
        }
        if (u == null || v == null || f == null) throw NeedsMore("I need two of the object distance, image distance and focal length. Please crop the numbers and retake the photo.")
        val m = if (lens) v / u else -v / u
        w.step("Magnification", if (lens) "m = v / u" else "m = −v / u", "m = ${n(m)}  (${if (m < 0) "inverted" else "erect"}, ${if (abs(m) > 1) "enlarged" else if (abs(m) < 1) "diminished" else "same size"})")
        w.result("m", "Magnification m", m, "")
        val ho = k["ho"]
        if (ho != null) { val hi = m * ho; w.step("Image height", "hᵢ = m hₒ", "hᵢ = ${n(m)} × ${n(ho)} = ${n(hi)} $unit"); w.result("hi", "Image height hᵢ", hi, unit) }
        val residual = if (lens) 1 / v - 1 / u - 1 / f else 1 / v + 1 / u - 1 / f
        val ok = abs(residual) <= 0.005 * max(abs(1 / f), 1e-9)
        return w.finish(ok, { steps, answer -> raysScene(lens, u, v, f, ho ?: abs(u) * 0.15, unit, steps, answer, spec) })
    }

    // ---------------------------------------------------------------- vectors

    private fun vectors(spec: ExtractedProblemSpec, k: Map<String, Double>): NcertSolveOutcome {
        need(k, "A", "B")
        val w = Worked(spec.topic, spec)
        val a = k.getValue("A"); val b = k.getValue("B"); val ang = k["angle"] ?: 90.0
        if ("angle" !in k) w.assumptions += "The two vectors are at right angles (90°)."
        if (a < 0 || b < 0) throw NeedsMore("Vector magnitudes cannot be negative. Please check the numbers.")
        w.given("A", "Vector A", a, ""); w.given("B", "Vector B", b, ""); w.given("angle", "Angle between them", ang, "°")
        val c = cos(Math.toRadians(ang)); val s = sin(Math.toRadians(ang))
        val rr = sqrt(a * a + b * b + 2 * a * b * c)
        w.step("Magnitude of the resultant", "R = √(A² + B² + 2AB cosθ)", "R = √(${n(a)}² + ${n(b)}² + 2 × ${n(a)} × ${n(b)} × cos ${n(ang)}°) = ${n(rr)}")
        val alpha = Math.toDegrees(atan2(b * s, a + b * c))
        w.step("Direction from A", "tan α = B sinθ / (A + B cosθ)", "α = ${n(alpha)}°")
        w.result("R", "Resultant R", rr, ""); w.result("alpha", "Angle from A", alpha, "°")
        val rx = a + b * c; val ry = b * s
        val ok = rel(hypot(rx, ry), rr) < 0.005
        return w.finish(ok, { steps, answer -> vectorScene(a, b, ang, steps, answer, spec) })
    }

    companion object {
        fun symbolsFor(topic: NcertTopic): List<String> = when (topic) {
            NcertTopic.KINEMATICS_1D -> listOf("u", "v", "a", "t", "s")
            NcertTopic.FREE_FALL -> listOf("u", "v", "t", "h", "g")
            NcertTopic.PROJECTILE -> listOf("u", "theta", "h0", "g")
            NcertTopic.SHM_PENDULUM -> listOf("L", "T", "g", "theta0")
            NcertTopic.WORK_ENERGY -> listOf("m", "v", "h", "F", "d", "theta", "t", "KE", "W", "g")
            NcertTopic.CIRCULAR_MOTION -> listOf("r", "v", "T", "f", "omega", "rpm", "m")
            NcertTopic.OPTICS_MIRROR, NcertTopic.OPTICS_LENS -> listOf("u", "v", "f", "R", "ho")
            NcertTopic.VECTORS -> listOf("A", "B", "angle")
        }

        fun outputsFor(topic: NcertTopic): List<String> = when (topic) {
            NcertTopic.KINEMATICS_1D -> listOf("u", "v", "a", "t", "s")
            NcertTopic.FREE_FALL -> listOf("v", "t", "h", "u")
            NcertTopic.PROJECTILE -> listOf("T", "R", "H")
            NcertTopic.SHM_PENDULUM -> listOf("T", "f", "omega", "L", "g", "vmax")
            NcertTopic.WORK_ENERGY -> listOf("KE", "PE", "W", "P", "v", "h")
            NcertTopic.CIRCULAR_MOTION -> listOf("v", "omega", "T", "f", "ac", "Fc", "r")
            NcertTopic.OPTICS_MIRROR, NcertTopic.OPTICS_LENS -> listOf("v", "u", "f", "m", "hi")
            NcertTopic.VECTORS -> listOf("R", "alpha")
        }

        fun defaultDiagram(topic: NcertTopic): DiagramType = when (topic) {
            NcertTopic.KINEMATICS_1D -> DiagramType.MOTION_LINE
            NcertTopic.FREE_FALL -> DiagramType.FREE_FALL
            NcertTopic.PROJECTILE -> DiagramType.PROJECTILE_ARC
            NcertTopic.SHM_PENDULUM -> DiagramType.PENDULUM
            NcertTopic.WORK_ENERGY -> DiagramType.ENERGY_SLIDE
            NcertTopic.CIRCULAR_MOTION -> DiagramType.CIRCLE
            NcertTopic.OPTICS_MIRROR, NcertTopic.OPTICS_LENS -> DiagramType.RAY_DIAGRAM
            NcertTopic.VECTORS -> DiagramType.VECTOR_TRIANGLE
        }
    }
}
