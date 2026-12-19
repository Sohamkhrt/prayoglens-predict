/**
 * Number formatting that matches the Kotlin side exactly.
 *
 * Kotlin's `String.format(Locale.US, "%.Nf", v)` rounds HALF_UP on the shortest decimal that
 * round-trips the double (so 1.005 → "1.01"), whereas JavaScript's `toFixed` rounds the exact
 * binary value (1.005 → "1.00"). The coach text quotes these strings, so they must agree.
 */

/** Shortest round-trip decimal digits of |v| and the position of the decimal point. */
function decimalDigits(v: number): { digits: number[]; pointPos: number } {
  const s = Math.abs(v).toString(); // shortest round-trip, like Java 19+ Double.toString
  let mantissa = s;
  let exp = 0;
  const e = s.indexOf("e");
  if (e >= 0) {
    mantissa = s.slice(0, e);
    exp = Number(s.slice(e + 1));
  }
  const dot = mantissa.indexOf(".");
  const intPart = dot >= 0 ? mantissa.slice(0, dot) : mantissa;
  const fracPart = dot >= 0 ? mantissa.slice(dot + 1) : "";
  const digits = (intPart + fracPart).split("").map(Number);
  return { digits, pointPos: intPart.length + exp };
}

/** Equivalent of Kotlin `"%.{decimals}f".format(Locale.US, v)`. */
export function formatFixed(v: number, decimals: number): string {
  if (!Number.isFinite(v)) return String(v);
  const negative = v < 0 || Object.is(v, -0);
  const { digits, pointPos } = decimalDigits(v);
  // Digits aligned so that index i has weight 10^(pointPos - 1 - i). Pad to cover the integer part
  // and the requested decimals.
  let ds = digits.slice();
  let point = pointPos;
  if (point <= 0) {
    ds = new Array<number>(1 - point).fill(0).concat(ds);
    point = 1;
  }
  const keep = point + decimals; // number of digits kept
  while (ds.length < keep + 1) ds.push(0);
  const roundUp = ds[keep]! >= 5;
  const kept = ds.slice(0, keep);
  if (roundUp) {
    let i = kept.length - 1;
    while (i >= 0) {
      if (kept[i]! === 9) {
        kept[i] = 0;
        i--;
      } else {
        kept[i] = kept[i]! + 1;
        break;
      }
    }
    if (i < 0) {
      kept.unshift(1);
      point += 1;
    }
  }
  let intStr = kept.slice(0, point).join("").replace(/^0+(?=\d)/, "");
  if (intStr === "") intStr = "0";
  const fracStr = kept.slice(point, point + decimals).join("");
  const body = decimals > 0 ? `${intStr}.${fracStr}` : intStr;
  return negative ? `-${body}` : body;
}

/** Kotlin `Double.roundToInt()` (= Java Math.round: ties toward +∞). */
export function roundToInt(v: number): number {
  return Math.floor(v + 0.5);
}
