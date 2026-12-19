import { describe, expect, it } from "vitest";
import { formatFixed, roundToInt } from "../src/physics/format";

// Expected strings were produced by Kotlin/JVM `String.format(Locale.US, "%.Nf", v)` (JDK 21).
describe("formatFixed matches Kotlin String.format", () => {
  it.each([
    [1.005, 2, "1.01"],
    [0.125, 2, "0.13"],
    [2.675, 2, "2.68"],
    [0.045, 2, "0.05"],
    [-0.045, 2, "-0.05"],
    [1.5e-7, 2, "0.00"],
    [9.995, 2, "10.00"],
    [0.0285, 3, "0.029"],
    [0.0285, 1, "0.0"],
    [-0.04, 1, "-0.0"],
    [28.024136895672186, 0, "28"],
    [0.03984623598254069, 3, "0.040"],
    [9.831786515834793, 2, "9.83"],
  ] as const)("%s to %s decimals → %s", (v, d, expected) => {
    expect(formatFixed(v, d)).toBe(expected);
  });

  it("rounds like Math.round in Java (ties toward +∞)", () => {
    expect(roundToInt(2.5)).toBe(3);
    expect(roundToInt(-2.5)).toBe(-2);
    expect(roundToInt(60.83)).toBe(61);
  });
});
