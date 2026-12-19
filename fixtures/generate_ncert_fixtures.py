"""Regenerates fixtures/ncert_questions.json: NCERT Class 9-12 style questions with hand-checked closed-form answers.

The answers here are computed with plain math (no copy of the Kotlin/TypeScript solver), so the Kotlin tests
(:core-physics NcertSolverTest) and the web tests (src/ncert/ncert.test.ts) compare two independent implementations.
Deterministic: no randomness.   Run:  python fixtures/generate_ncert_fixtures.py
"""
import json
import math
import pathlib

G = 9.8
Q = []


def add(id, cls, topic, text, givens, unknowns, answers, extractable=True):
    Q.append({"id": id, "classLevel": cls, "topic": topic, "text": text, "givens": givens, "unknowns": unknowns,
              "answers": {k: round(v, 9) for k, v in answers.items()}, "extractable": extractable})


# ---- Kinematics (Class 9, 11)
add("kin_car_accel", 9, "KINEMATICS_1D",
    "A car starts from rest and accelerates uniformly at 2 m/s² for 10 s. Find the distance covered and its final velocity.",
    {"u": 0, "a": 2, "t": 10}, ["s", "v"], {"s": 0.5 * 2 * 100, "v": 20})
add("kin_train_brake", 9, "KINEMATICS_1D",
    "A train moving at 20 m/s is brought to rest by applying brakes in 5 s. Find the retardation.",
    {"u": 20, "v": 0, "t": 5}, ["a"], {"a": -4.0})
add("kin_third_eq", 11, "KINEMATICS_1D",
    "A bus with an initial velocity of 10 m/s accelerates at 2 m/s² over a distance of 96 m. Find the final velocity and the time taken.",
    {"u": 10, "a": 2, "s": 96}, ["v", "t"], {"v": math.sqrt(100 + 2 * 2 * 96), "t": (math.sqrt(100 + 2 * 2 * 96) - 10) / 2})
add("kin_kmph", 9, "KINEMATICS_1D",
    "A cyclist moving at 36 km/h slows down uniformly with a retardation of 2 m/s². How far does it travel before it comes to rest?",
    {"u": 10, "v": 0, "a": -2}, ["s"], {"s": 25.0})
add("kin_avg", 9, "KINEMATICS_1D",
    "A scooter changes its speed from 5 m/s to 15 m/s in 4 s. Find its acceleration and the distance covered in this time.",
    {"u": 5, "v": 15, "t": 4}, ["a", "s"], {"a": 2.5, "s": 40})
add("kin_stop_time", 11, "KINEMATICS_1D",
    "A ball is thrown along a smooth floor with an initial speed of 12 m/s and a retardation of 3 m/s². How long does it take to stop?",
    {"u": 12, "v": 0, "a": -3}, ["t"], {"t": 4.0})
# ---- Free fall
add("fall_time", 9, "FREE_FALL", "A stone is dropped from a height of 19.6 m. How long does it take to reach the ground?",
    {"h": 19.6}, ["t"], {"t": math.sqrt(2 * 19.6 / G)})
add("fall_speed", 9, "FREE_FALL", "A ball falls freely from a tower 80 m high. Find the speed with which it reaches the ground.",
    {"h": 80}, ["v"], {"v": math.sqrt(2 * G * 80)})
add("fall_from_time", 11, "FREE_FALL", "A stone dropped from the top of a cliff takes 3 s to reach the ground. Find the height of the cliff.",
    {"t": 3}, ["h"], {"h": 0.5 * G * 9})
add("fall_down_throw", 11, "FREE_FALL", "A ball is thrown downward with 5 m/s from a bridge 30 m above the water. Find the time taken to reach the water.",
    {"u": 5, "h": 30}, ["t"], {"t": (-5 + math.sqrt(25 + 2 * G * 30)) / G}, extractable=False)
# ---- Projectile
for id_, cls, u, th, extra in [("proj_45", 11, 20, 45, 0), ("proj_30", 11, 40, 30, 0), ("proj_60", 11, 30, 60, 0)]:
    r = math.radians(th)
    T = 2 * u * math.sin(r) / G
    add(id_, cls, "PROJECTILE",
        f"A ball is thrown with a speed of {u} m/s at an angle of {th}° above the horizontal. Find the time of flight, the range and the maximum height.",
        {"u": u, "theta": th}, ["T", "R", "H"],
        {"T": T, "R": u * math.cos(r) * T, "H": (u * math.sin(r)) ** 2 / (2 * G)})
add("proj_cliff", 11, "PROJECTILE",
    "A stone is thrown horizontally at 15 m/s from the top of a tower 45 m high. Find the time it takes to hit the ground and the horizontal distance it travels.",
    {"u": 15, "theta": 0, "h0": 45}, ["T", "R"], {"T": math.sqrt(2 * 45 / G), "R": 15 * math.sqrt(2 * 45 / G)})
add("proj_range_only", 11, "PROJECTILE",
    "A football is kicked with a velocity of 25 m/s at an angle of 40° to the ground. Find the range of the football.",
    {"u": 25, "theta": 40}, ["R"], {"R": 25 ** 2 * math.sin(math.radians(80)) / G})
# ---- SHM / pendulum
add("shm_period", 11, "SHM_PENDULUM", "Find the time period of a simple pendulum of length 1 m. Take g = 9.8 m/s².",
    {"L": 1, "g": 9.8}, ["T"], {"T": 2 * math.pi * math.sqrt(1 / G)})
add("shm_length", 11, "SHM_PENDULUM", "The time period of a simple pendulum is 2 s. Find its length. Take g = 9.8 m/s².",
    {"T": 2, "g": 9.8}, ["L"], {"L": G * 4 / (4 * math.pi ** 2)})
add("shm_g", 11, "SHM_PENDULUM", "A simple pendulum of length 0.5 m has a time period of 1.42 s. Find the acceleration due to gravity.",
    {"L": 0.5, "T": 1.42}, ["g"], {"g": 4 * math.pi ** 2 * 0.5 / 1.42 ** 2})
add("shm_freq", 11, "SHM_PENDULUM", "A pendulum of length 25 cm swings back and forth. Find its frequency.",
    {"L": 0.25, "g": 9.8}, ["f"], {"f": 1 / (2 * math.pi * math.sqrt(0.25 / G))}, extractable=False)
# ---- Work, energy, power
add("we_ke", 9, "WORK_ENERGY", "Find the kinetic energy of a 2 kg ball moving at 10 m/s.",
    {"m": 2, "v": 10}, ["KE"], {"KE": 100.0})
add("we_pe", 9, "WORK_ENERGY", "Calculate the potential energy of a 5 kg object at a height of 10 m. Take g = 9.8 m/s².",
    {"m": 5, "h": 10, "g": 9.8}, ["PE"], {"PE": 5 * G * 10})
add("we_work", 9, "WORK_ENERGY", "A force of 20 N moves a box through 5 m in the direction of the force. Find the work done.",
    {"F": 20, "d": 5}, ["W"], {"W": 100.0})
add("we_work_angle", 11, "WORK_ENERGY", "A boy pulls a cart with a force of 50 N at an angle of 60° to the horizontal for a distance of 10 m. Find the work done.",
    {"F": 50, "d": 10, "theta": 60}, ["W"], {"W": 50 * 10 * math.cos(math.radians(60))})
add("we_power", 9, "WORK_ENERGY", "A force of 150 N moves an object through 20 m in 20 s. Find the work done and the power.",
    {"F": 150, "d": 20, "t": 20}, ["W", "P"], {"W": 3000.0, "P": 150.0})
add("we_fall_speed", 9, "WORK_ENERGY", "A ball falls from a height of 20 m. Using the conservation of energy, find the speed just before it hits the ground. Take g = 9.8 m/s².",
    {"h": 20, "g": 9.8}, ["v"], {"v": math.sqrt(2 * G * 20)})
# ---- Circular motion
add("circ_accel", 11, "CIRCULAR_MOTION", "A car moves in a circle of radius 50 m with a speed of 10 m/s. Find its centripetal acceleration.",
    {"r": 50, "v": 10}, ["ac"], {"ac": 2.0})
add("circ_period", 11, "CIRCULAR_MOTION", "A stone tied to a string is whirled in a circle of radius 0.5 m with a time period of 2 s. Find its linear speed and angular speed.",
    {"r": 0.5, "T": 2}, ["v", "omega"], {"v": 2 * math.pi * 0.5 / 2, "omega": math.pi})
add("circ_rpm", 11, "CIRCULAR_MOTION", "A wheel of radius 0.2 m rotates at 300 rpm. Find the linear speed of a point on its rim.",
    {"r": 0.2, "rpm": 300}, ["v"], {"v": 2 * math.pi * 5 * 0.2})
add("circ_force", 11, "CIRCULAR_MOTION", "A 0.5 kg ball is whirled in a circle of radius 1 m at a speed of 4 m/s. Find the centripetal force.",
    {"m": 0.5, "r": 1, "v": 4}, ["Fc"], {"Fc": 0.5 * 16})
# ---- Optics (cm, Cartesian sign convention)
add("opt_concave_v", 10, "OPTICS_MIRROR", "An object is placed 30 cm in front of a concave mirror of focal length 20 cm. Find the image distance.",
    {"u": -30, "f": -20}, ["v"], {"v": 1 / (1 / -20 - 1 / -30)})
add("opt_concave_m", 10, "OPTICS_MIRROR", "An object 4 cm tall is placed 25 cm in front of a concave mirror of focal length 10 cm. Find the image distance and the magnification.",
    {"u": -25, "f": -10, "ho": 4}, ["v", "m"], {"v": 1 / (1 / -10 - 1 / -25), "m": -(1 / (1 / -10 - 1 / -25)) / -25})
add("opt_convex_mirror", 10, "OPTICS_MIRROR", "An object is placed 20 cm in front of a convex mirror of focal length 15 cm. Find the image distance.",
    {"u": -20, "f": 15}, ["v"], {"v": 1 / (1 / 15 - 1 / -20)})
add("opt_convex_lens", 10, "OPTICS_LENS", "An object is placed 30 cm in front of a convex lens of focal length 10 cm. Find the image distance and the magnification.",
    {"u": -30, "f": 10}, ["v", "m"], {"v": 1 / (1 / 10 + 1 / -30), "m": (1 / (1 / 10 + 1 / -30)) / -30})
add("opt_concave_lens", 10, "OPTICS_LENS", "An object is placed 40 cm in front of a concave lens of focal length 20 cm. Find the image distance.",
    {"u": -40, "f": -20}, ["v"], {"v": 1 / (1 / -20 + 1 / -40)})
add("opt_radius", 10, "OPTICS_MIRROR", "A concave mirror has a radius of curvature of 40 cm. An object is placed 60 cm in front of it. Find the image distance.",
    {"u": -60, "R": -40}, ["v"], {"v": 1 / (1 / -20 - 1 / -60)})
# ---- Vectors
add("vec_right", 11, "VECTORS", "Two forces of 3 N and 4 N act at right angles to each other. Find the magnitude of the resultant force.",
    {"A": 3, "B": 4, "angle": 90}, ["R"], {"R": 5.0})
add("vec_60", 11, "VECTORS", "Two forces of 10 N and 10 N act at an angle of 60° to each other. Find the resultant force and its direction.",
    {"A": 10, "B": 10, "angle": 60}, ["R", "alpha"], {"R": math.sqrt(300), "alpha": 30.0})
add("vec_120", 11, "VECTORS", "Two forces of 5 N and 8 N act at an angle of 120° to each other. Find the resultant.",
    {"A": 5, "B": 8, "angle": 120}, ["R"], {"R": math.sqrt(25 + 64 + 2 * 5 * 8 * math.cos(math.radians(120)))})

out = {
    "schemaVersion": 1,
    "description": "NCERT Class 9-12 style questions for the multimodal Scan-a-question flow. Shared by the Kotlin tests (:core-physics NcertSolverTest) and the web sandbox tests. Givens are SI (optics in cm, angles in degrees); answers are closed-form results from fixtures/generate_ncert_fixtures.py (relative tolerance 0.5%). extractable=false means the rule-based text extractor is not expected to read the sentence (a VLM or the student's edit supplies the spec).",
    "questions": Q,
}
path = pathlib.Path(__file__).parent / "ncert_questions.json"
path.write_text(json.dumps(out, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
print(f"wrote {len(Q)} questions to {path}")
