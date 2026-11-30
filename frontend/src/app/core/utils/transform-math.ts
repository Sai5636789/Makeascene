/**
 * Pure transform math. No Three.js dependency, so it is unit-testable in
 * Node. Rotations are stored in radians (Euler XYZ, per the scene schema)
 * and displayed in degrees in the properties panel.
 */

export function degToRad(degrees: number): number {
  return (degrees * Math.PI) / 180;
}

export function radToDeg(radians: number): number {
  return (radians * 180) / Math.PI;
}

export function degVecToRad(degrees: [number, number, number]): [number, number, number] {
  return [degToRad(degrees[0]), degToRad(degrees[1]), degToRad(degrees[2])];
}

export function radVecToDeg(radians: [number, number, number]): [number, number, number] {
  return [radToDeg(radians[0]), radToDeg(radians[1]), radToDeg(radians[2])];
}

/** Normalize an angle in degrees to (-180, 180]. */
export function normalizeDegrees(degrees: number): number {
  let d = degrees % 360;
  if (d <= -180) d += 360;
  if (d > 180) d -= 360;
  return d;
}

/** Normalize an angle in radians to (-PI, PI]. */
export function normalizeRadians(radians: number): number {
  return degToRad(normalizeDegrees(radToDeg(radians)));
}

export function clamp(value: number, min: number, max: number): number {
  return Math.min(max, Math.max(min, value));
}

/** Round to 3 decimal places for display / serialization stability. */
export function round3(value: number): number {
  return Math.round(value * 1000) / 1000;
}
