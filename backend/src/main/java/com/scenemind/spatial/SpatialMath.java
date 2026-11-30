package com.scenemind.spatial;
/** Small pure helpers for the scene coordinate system: meters, right-handed Y-up, radians, Euler XYZ about the pivot. */
public final class SpatialMath {
  private SpatialMath() {}
  /** Degrees to radians (scene rotations are stored in radians). */
  public static double toRadians(double degrees) { return Math.toRadians(degrees); }
  /** True when a scale vector has no zero component (a zero scale collapses geometry). */
  public static boolean isValidScale(double x, double y, double z) { return x != 0 && y != 0 && z != 0; }
  /** Euclidean distance between two pivot positions, in meters. */
  public static double distance(double[] a, double[] b) {
    double dx = a[0] - b[0], dy = a[1] - b[1], dz = a[2] - b[2];
    return Math.sqrt(dx * dx + dy * dy + dz * dz);
  }
}
