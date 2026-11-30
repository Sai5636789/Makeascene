import { describe, expect, it } from 'vitest';
import { degToRad, radToDeg, degVecToRad, radVecToDeg, normalizeDegrees, normalizeRadians, clamp, round3 } from './transform-math';

describe('transform-math', () => {
  it('converts degrees to radians and back', () => {
    expect(degToRad(180)).toBeCloseTo(Math.PI, 10);
    expect(degToRad(90)).toBeCloseTo(Math.PI / 2, 10);
    expect(radToDeg(Math.PI)).toBeCloseTo(180, 10);
    expect(radToDeg(-Math.PI / 2)).toBeCloseTo(-90, 10);
  });

  it('converts whole vectors', () => {
    expect(degVecToRad([90, 180, 0])).toEqual([Math.PI / 2, Math.PI, 0]);
    expect(radVecToDeg([Math.PI, 0, -Math.PI / 2])).toEqual([180, 0, -90]);
  });

  it('round-trips degrees -> radians -> degrees', () => {
    for (const d of [-170, -45, 0, 30, 90, 179]) {
      expect(radToDeg(degToRad(d))).toBeCloseTo(d, 9);
    }
  });

  it('normalizes degrees to (-180, 180]', () => {
    expect(normalizeDegrees(270)).toBe(-90);
    expect(normalizeDegrees(-270)).toBe(90);
    expect(normalizeDegrees(180)).toBe(180);
    expect(normalizeDegrees(360)).toBe(0);
    expect(normalizeDegrees(45)).toBe(45);
  });

  it('normalizes radians to (-PI, PI]', () => {
    expect(normalizeRadians(Math.PI * 1.5)).toBeCloseTo(-Math.PI / 2, 10);
    expect(normalizeRadians(Math.PI)).toBeCloseTo(Math.PI, 10);
  });

  it('clamps and rounds', () => {
    expect(clamp(5, 0, 1)).toBe(1);
    expect(clamp(-2, 0, 1)).toBe(0);
    expect(clamp(0.5, 0, 1)).toBe(0.5);
    expect(round3(1.23456)).toBe(1.235);
    expect(round3(0.1 + 0.2)).toBe(0.3);
  });
});
