package com.prayoglens.ncert

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * Builds an [AnimationSceneSpec] from a closed-form motion. Positions are evaluated analytically at
 * [FRAMES] evenly spaced moments, so the player only ever interpolates tiny straight segments and
 * two runs always produce the same scene. Labels carry symbols or numbers that are already in the
 * [VerifiedSolution], never numbers invented for the animation.
 */
internal class SceneBuilder(private val diagram: DiagramType, private val durMs: Long) {
    class Body(val id: String, val label: String, val trail: Boolean = false, val appearAtMs: Long = 0)

    val bodies = mutableListOf<Body>()
    val shapes = mutableListOf<StaticShape>()
    val links = mutableListOf<Pair<String, String>>()
    val labels = mutableListOf<SceneLabel>()
    /** Vector kinds whose raw length is rescaled so the longest one is a fixed fraction of the scene. */
    var scaledKinds: Set<VectorKind> = setOf(VectorKind.VELOCITY, VectorKind.ACCELERATION, VectorKind.FORCE)

    /** [sample] maps progress 0..1 to body positions (in [bodies] order) and raw vectors. */
    fun build(steps: List<SolutionStepSpec>, answer: String, sample: (Double) -> Pair<List<BodyState>, List<VectorState>>): AnimationSceneSpec {
        val raw = (0..FRAMES).map { i -> sample(i.toDouble() / FRAMES) }
        val pts = mutableListOf<Vec2>()
        raw.forEach { (b, _) -> b.forEach { pts += Vec2(it.x, it.y) } }
        shapes.forEach { s ->
            pts += Vec2(s.x, s.y); pts += Vec2(s.x2, s.y2)
            if (s.kind == ShapeKind.CIRCLE) { pts += Vec2(s.x - s.r, s.y - s.r); pts += Vec2(s.x + s.r, s.y + s.r) }
        }
        val ext0 = extent(pts).let { max(it.width, it.height) }
        val scale = scaledKinds.associateWith { kind ->
            val maxMag = raw.maxOf { (_, v) -> v.filter { it.kind == kind }.maxOfOrNull { hypot(it.dx, it.dy) } ?: 0.0 }
            if (maxMag > 1e-12) 0.16 * ext0 / maxMag else 1.0
        }
        val frames = raw.mapIndexed { i, (b, v) ->
            Keyframe((i.toDouble() / FRAMES * durMs).roundToLong(), b, v.map { vs ->
                val k = scale[vs.kind] ?: 1.0
                vs.copy(dx = vs.dx * k, dy = vs.dy * k)
            })
        }
        frames.forEach { f -> f.vectors.forEach { pts += Vec2(it.ox, it.oy); pts += Vec2(it.ox + it.dx, it.oy + it.dy) } }
        val e = extent(pts)
        val padX = max(e.width * 0.12, e.height * 0.06); val padY = max(e.height * 0.18, e.width * 0.06)
        val bounds = SceneBounds(e.minX - padX, e.minY - padY, e.maxX + padX, e.maxY + padY)
        val radius = 0.022 * max(bounds.width, bounds.height)
        val caps = steps.map { "${it.title}: ${it.working}" } + "Answer: $answer"
        val per = durMs / caps.size
        val captions = caps.mapIndexed { i, text ->
            StepCaption(i * per, if (i == caps.lastIndex) durMs else (i + 1) * per, text, i)
        }
        return AnimationSceneSpec(
            diagram = diagram, timingMs = durMs, cameraBounds = bounds,
            bodies = bodies.map { BodySpec(it.id, it.label, radius, it.trail, it.appearAtMs) },
            shapes = shapes.toList(), links = links.toList(), keyframes = frames, labels = labels.toList(), captions = captions,
        )
    }

    private fun extent(p: List<Vec2>): SceneBounds {
        val minX = p.minOf { it.x }; val maxX = p.maxOf { it.x }; val minY = p.minOf { it.y }; val maxY = p.maxOf { it.y }
        val w = max(maxX - minX, 1e-6); val h = max(maxY - minY, 1e-6)
        // never let one axis collapse: a flat motion still gets a readable window
        val fix = max(w, h) * 0.25
        return SceneBounds(minX, minY, maxX + max(0.0, fix - w), maxY + max(0.0, fix - h))
    }

    companion object { const val FRAMES = 120 }
}

private fun bs(id: String, x: Double, y: Double) = BodyState(id, x, y)
private fun vs(id: String, kind: VectorKind, label: String, ox: Double, oy: Double, dx: Double, dy: Double) = VectorState(id, kind, label, ox, oy, dx, dy)

internal fun lineScene(spec: ExtractedProblemSpec, k: Map<String, Double>, durMs: Long, steps: List<SolutionStepSpec>, answer: String): AnimationSceneSpec {
    val u = k.getValue("u"); val a = k.getValue("a"); val t = k.getValue("t"); val s = k.getValue("s")
    val b = SceneBuilder(DiagramType.MOTION_LINE, durMs)
    b.bodies += SceneBuilder.Body("body", "object", trail = true)
    val lo = min(0.0, s); val hi = max(0.0, s)
    b.shapes += StaticShape(ShapeKind.LINE, lo - abs(s) * 0.1 - 1, 0.0, hi + abs(s) * 0.1 + 1, 0.0, label = "ground")
    b.shapes += StaticShape(ShapeKind.POINT, 0.0, 0.0, label = "start")
    b.labels += SceneLabel("start", 0.0, 0.0, 0, durMs)
    b.labels += SceneLabel("s = ${Fmt2.withUnit(s, "m")}", s, 0.0, (durMs * 0.9).toLong(), durMs)
    return b.build(steps, answer) { f ->
        val tau = f * t
        val x = u * tau + 0.5 * a * tau * tau
        val v = u + a * tau
        listOf(bs("body", x, 0.0)) to listOf(
            vs("v", VectorKind.VELOCITY, "v", x, 0.0, v, 0.0),
            vs("a", VectorKind.ACCELERATION, "a", x, 0.0, a, 0.0),
        )
    }
}

internal fun fallScene(spec: ExtractedProblemSpec, k: Map<String, Double>, g: Double, durMs: Long, steps: List<SolutionStepSpec>, answer: String): AnimationSceneSpec {
    val u = k.getValue("u"); val t = k.getValue("t"); val h = k.getValue("s")
    val b = SceneBuilder(DiagramType.FREE_FALL, durMs)
    b.bodies += SceneBuilder.Body("ball", "object", trail = true)
    b.shapes += StaticShape(ShapeKind.LINE, -h * 0.5 - 1, 0.0, h * 0.5 + 1, 0.0, label = "ground")
    b.labels += SceneLabel("h = ${Fmt2.withUnit(h, "m")}", 0.0, h, 0, durMs)
    return b.build(steps, answer) { f ->
        val tau = f * t
        val y = h - (u * tau + 0.5 * g * tau * tau)
        val v = u + g * tau
        listOf(bs("ball", 0.0, y)) to listOf(
            vs("v", VectorKind.VELOCITY, "v", 0.0, y, 0.0, -v),
            vs("g", VectorKind.ACCELERATION, "g", h * 0.08, y, 0.0, -g),
        )
    }
}

internal fun projectileScene(u: Double, thDeg: Double, h0: Double, g: Double, tf: Double, steps: List<SolutionStepSpec>, answer: String, spec: ExtractedProblemSpec): AnimationSceneSpec {
    val rad = Math.toRadians(thDeg); val ux = u * cos(rad); val uy = u * sin(rad)
    val range = ux * tf
    val tApex = if (uy > 0) uy / g else 0.0
    val hMax = h0 + if (uy > 0) uy * uy / (2 * g) else 0.0
    val dur = (tf * 1000).coerceIn(3500.0, 7000.0).toLong()
    val b = SceneBuilder(DiagramType.PROJECTILE_ARC, dur)
    b.bodies += SceneBuilder.Body("ball", "projectile", trail = true)
    b.shapes += StaticShape(ShapeKind.LINE, -range * 0.08, 0.0, range * 1.08, 0.0, label = "ground")
    b.labels += SceneLabel("H = ${Fmt2.withUnit(hMax, "m")}", ux * tApex, hMax, (dur * tApex / tf).toLong(), dur)
    b.labels += SceneLabel("R = ${Fmt2.withUnit(range, "m")}", range, 0.0, (dur * 0.92).toLong(), dur)
    return b.build(steps, answer) { f ->
        val tau = f * tf
        val x = ux * tau; val y = max(0.0, h0 + uy * tau - 0.5 * g * tau * tau)
        listOf(bs("ball", x, y)) to listOf(
            vs("v", VectorKind.VELOCITY, "v", x, y, ux, uy - g * tau),
            vs("g", VectorKind.ACCELERATION, "g", x, y, 0.0, -g),
        )
    }
}

internal fun pendulumScene(length: Double, th0Deg: Double, period: Double, steps: List<SolutionStepSpec>, answer: String, spec: ExtractedProblemSpec): AnimationSceneSpec {
    val th0 = Math.toRadians(th0Deg); val om = 2 * PI / period
    val b = SceneBuilder(DiagramType.PENDULUM, 6000)
    b.bodies += SceneBuilder.Body("pivot", "pivot"); b.bodies += SceneBuilder.Body("bob", "bob", trail = true)
    b.links += "pivot" to "bob"
    b.shapes += StaticShape(ShapeKind.LINE, -length * 0.5, 0.0, length * 0.5, 0.0, label = "support")
    b.shapes += StaticShape(ShapeKind.LINE, 0.0, 0.0, 0.0, -length, label = "rest")
    b.labels += SceneLabel("T = ${Fmt2.withUnit(period, "s")}", length * 0.15, -length * 0.5, 0, 6000)
    return b.build(steps, answer) { f ->
        val tau = f * 2 * period
        val th = th0 * cos(om * tau); val thDot = -th0 * om * sin(om * tau)
        val x = length * sin(th); val y = -length * cos(th)
        val sp = length * thDot
        listOf(bs("pivot", 0.0, 0.0), bs("bob", x, y)) to listOf(
            vs("v", VectorKind.VELOCITY, "v", x, y, sp * cos(th), sp * sin(th)),
            vs("w", VectorKind.FORCE, "mg", x, y, 0.0, -1.0),
        )
    }
}

internal fun energyScene(mode: Int, k: Map<String, Double>, g: Double, speed: Double?, work: Double?, steps: List<SolutionStepSpec>, answer: String, spec: ExtractedProblemSpec): AnimationSceneSpec {
    val b = SceneBuilder(DiagramType.ENERGY_SLIDE, 5000)
    when (mode) {
        0 -> {
            val h = k.getValue("h")
            b.bodies += SceneBuilder.Body("ball", "object", trail = true)
            b.shapes += StaticShape(ShapeKind.LINE, -h * 0.5 - 1, 0.0, h * 0.5 + 1, 0.0, label = "ground")
            b.labels += SceneLabel("PE", h * 0.1, h, 0, 1800); b.labels += SceneLabel("KE", h * 0.1, 0.0, 3200, 5000)
            b.labels += SceneLabel("h = ${Fmt2.withUnit(h, "m")}", -h * 0.1, h * 0.5, 0, 5000)
            return b.build(steps, answer) { f ->
                val y = h * (1 - f * f) // constant acceleration: distance fallen grows as f²
                listOf(bs("ball", 0.0, y)) to listOf(vs("v", VectorKind.VELOCITY, "v", 0.0, y, 0.0, -(speed ?: 1.0) * f))
            }
        }
        1 -> {
            val d = k.getValue("d"); val fo = k.getValue("F"); val th = Math.toRadians(k["theta"] ?: 0.0)
            b.bodies += SceneBuilder.Body("block", "block", trail = true)
            b.shapes += StaticShape(ShapeKind.LINE, -d * 0.1, 0.0, d * 1.1, 0.0, label = "floor")
            if (work != null) b.labels += SceneLabel("W = ${Fmt2.withUnit(work, "J")}", d, 0.0, 3800, 5000)
            return b.build(steps, answer) { f ->
                val x = d * f
                listOf(bs("block", x, 0.0)) to listOf(
                    vs("F", VectorKind.FORCE, "F", x, 0.0, fo * cos(th), fo * sin(th)),
                    vs("d", VectorKind.DISPLACEMENT, "d", 0.0, -d * 0.08, x, 0.0),
                )
            }
        }
        else -> {
            val v = speed ?: k["v"] ?: 1.0
            val dist = max(v * 3, 1.0)
            b.bodies += SceneBuilder.Body("block", "block", trail = true)
            b.shapes += StaticShape(ShapeKind.LINE, -dist * 0.1, 0.0, dist * 1.1, 0.0, label = "floor")
            k["KE"]?.let { b.labels += SceneLabel("KE = ${Fmt2.withUnit(it, "J")}", dist * 0.5, 0.0, 0, 5000) }
            return b.build(steps, answer) { f ->
                listOf(bs("block", dist * f, 0.0)) to listOf(vs("v", VectorKind.VELOCITY, "v", dist * f, 0.0, v, 0.0))
            }
        }
    }
}

internal fun circleScene(r: Double, v: Double, om: Double, period: Double, steps: List<SolutionStepSpec>, answer: String, spec: ExtractedProblemSpec): AnimationSceneSpec {
    val b = SceneBuilder(DiagramType.CIRCLE, 6000)
    b.bodies += SceneBuilder.Body("body", "object", trail = true)
    b.shapes += StaticShape(ShapeKind.CIRCLE, 0.0, 0.0, r = r, label = "path")
    b.shapes += StaticShape(ShapeKind.POINT, 0.0, 0.0, label = "centre")
    b.labels += SceneLabel("r = ${Fmt2.withUnit(r, "m")}", 0.0, 0.0, 0, 6000)
    val ac = v * v / r
    return b.build(steps, answer) { f ->
        val ang = om * f * 2 * period
        val x = r * cos(ang); val y = r * sin(ang)
        listOf(bs("body", x, y)) to listOf(
            vs("v", VectorKind.VELOCITY, "v", x, y, -v * sin(ang), v * cos(ang)),
            vs("ac", VectorKind.ACCELERATION, "aₙ", x, y, -ac * cos(ang), -ac * sin(ang)),
        )
    }
}

internal fun raysScene(lens: Boolean, u: Double, v: Double, f: Double, ho: Double, unit: String, steps: List<SolutionStepSpec>, answer: String, spec: ExtractedProblemSpec): AnimationSceneSpec {
    val m = if (lens) v / u else -v / u
    val hi = m * ho
    val dur = 6000L
    val b = SceneBuilder(DiagramType.RAY_DIAGRAM, dur)
    b.bodies += SceneBuilder.Body("ray1", "ray ∥ axis", trail = true)
    b.bodies += SceneBuilder.Body("ray2", "ray via pole", trail = true)
    b.bodies += SceneBuilder.Body("image", "image", appearAtMs = (dur * 0.78).toLong())
    val tipX = u; val tipY = ho
    val xs = listOf(u, v, f, 2 * f, 0.0)
    val lo = xs.min() - abs(u) * 0.1; val hiX = xs.max() + abs(u) * 0.1
    val hh = max(abs(ho), abs(hi)) * 1.4
    b.shapes += StaticShape(ShapeKind.LINE, lo, 0.0, hiX, 0.0, label = "axis")
    b.shapes += StaticShape(ShapeKind.LINE, 0.0, -hh, 0.0, hh, label = if (lens) "lens" else "mirror")
    b.shapes += StaticShape(ShapeKind.LINE, u, 0.0, u, ho, label = "object")
    b.shapes += StaticShape(ShapeKind.LINE, v, 0.0, v, hi, label = "image", appearAtMs = (dur * 0.78).toLong())
    b.shapes += StaticShape(ShapeKind.POINT, f, 0.0, label = "F")
    b.shapes += StaticShape(ShapeKind.POINT, 2 * f, 0.0, label = if (lens) "2F" else "C")
    if (lens) b.shapes += StaticShape(ShapeKind.POINT, -f, 0.0, label = "F'")
    b.labels += SceneLabel("m = ${Fmt2.num(m)}", v, hi, (dur * 0.8).toLong(), dur)
    fun along(path: List<Vec2>, p: Double): Vec2 {
        val lens2 = path.zipWithNext { a, c -> hypot(c.x - a.x, c.y - a.y) }
        val total = lens2.sum().takeIf { it > 0 } ?: return path.last()
        var target = p.coerceIn(0.0, 1.0) * total
        for (i in lens2.indices) {
            if (target <= lens2[i] || i == lens2.lastIndex) {
                val q = if (lens2[i] > 0) (target / lens2[i]).coerceIn(0.0, 1.0) else 1.0
                return Vec2(path[i].x + (path[i + 1].x - path[i].x) * q, path[i].y + (path[i + 1].y - path[i].y) * q)
            }
            target -= lens2[i]
        }
        return path.last()
    }
    val p1 = listOf(Vec2(tipX, tipY), Vec2(0.0, ho), Vec2(v, hi))
    val p2 = listOf(Vec2(tipX, tipY), Vec2(0.0, 0.0), Vec2(v, hi))
    return b.build(steps, answer) { fr ->
        val p = (fr / 0.75).coerceIn(0.0, 1.0)
        val a1 = along(p1, p); val a2 = along(p2, p)
        listOf(bs("ray1", a1.x, a1.y), bs("ray2", a2.x, a2.y), bs("image", v, hi)) to emptyList()
    }
}

internal fun vectorScene(a: Double, bMag: Double, angDeg: Double, steps: List<SolutionStepSpec>, answer: String, spec: ExtractedProblemSpec): AnimationSceneSpec {
    val ang = Math.toRadians(angDeg)
    val ax = a; val ay = 0.0
    val bx = bMag * cos(ang); val by = bMag * sin(ang)
    val b = SceneBuilder(DiagramType.VECTOR_TRIANGLE, 6000)
    b.scaledKinds = emptySet()
    b.bodies += SceneBuilder.Body("tip", "tip", trail = true)
    b.shapes += StaticShape(ShapeKind.POINT, 0.0, 0.0, label = "O")
    b.labels += SceneLabel("A", ax / 2, -bMag * 0.08, 0, 6000)
    b.labels += SceneLabel("B", ax + bx / 2, by / 2 + bMag * 0.05, 1800, 6000)
    b.labels += SceneLabel("R", (ax + bx) / 2, (ay + by) / 2 - bMag * 0.08, 3600, 6000)
    fun grow(f: Double, from: Double, to: Double) = ((f - from) / (to - from)).coerceIn(0.0, 1.0)
    return b.build(steps, answer) { f ->
        val ga = grow(f, 0.0, 0.3); val gb = grow(f, 0.3, 0.6); val gr = grow(f, 0.6, 0.9)
        val tipX = if (f < 0.3) ax * ga else ax + bx * gb
        val tipY = if (f < 0.3) 0.0 else by * gb
        listOf(bs("tip", tipX, tipY)) to listOf(
            vs("A", VectorKind.COMPONENT, "A", 0.0, 0.0, ax * ga, ay * ga),
            vs("B", VectorKind.COMPONENT, "B", ax, ay, bx * gb, by * gb),
            vs("R", VectorKind.DISPLACEMENT, "R", 0.0, 0.0, (ax + bx) * gr, (ay + by) * gr),
        )
    }
}
