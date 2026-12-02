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

  /**
   * Rotates a vector by Euler angles in XYZ order, matching three.js
   * {@code Euler('XYZ')}: the matrix is R = Rx * Ry * Rz.
   */
  public static double[] applyEulerXyz(double[] v, double[] rot) {
    double cx = Math.cos(rot[0]), sx = Math.sin(rot[0]);
    double cy = Math.cos(rot[1]), sy = Math.sin(rot[1]);
    double cz = Math.cos(rot[2]), sz = Math.sin(rot[2]);
    // R = Rx * Ry * Rz
    double m00 = cy * cz, m01 = -cy * sz, m02 = sy;
    double m10 = cx * sz + sx * sy * cz, m11 = cx * cz - sx * sy * sz, m12 = -sx * cy;
    double m20 = sx * sz - cx * sy * cz, m21 = sx * cz + cx * sy * sz, m22 = cx * cy;
    return new double[]{
        m00 * v[0] + m01 * v[1] + m02 * v[2],
        m10 * v[0] + m11 * v[1] + m12 * v[2],
        m20 * v[0] + m21 * v[1] + m22 * v[2]};
  }

  /**
   * World-space axis-aligned bounding box of an object whose pivot is its
   * geometric center: corners of the local box ({@code halfExtents} about the
   * origin) are scaled, rotated about the pivot, then translated to
   * {@code position}. Returns [minX, minY, minZ, maxX, maxY, maxZ].
   */
  public static double[] worldAabb(double[] position, double[] rotation, double[] scale, double[] halfExtents) {
    double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
    double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
    for (int i = 0; i < 8; i++) {
      double[] corner = new double[]{
          (i & 1) == 0 ? -halfExtents[0] : halfExtents[0],
          (i & 2) == 0 ? -halfExtents[1] : halfExtents[1],
          (i & 4) == 0 ? -halfExtents[2] : halfExtents[2]};
      double[] scaled = new double[]{corner[0] * scale[0], corner[1] * scale[1], corner[2] * scale[2]};
      double[] rotated = applyEulerXyz(scaled, rotation);
      double x = rotated[0] + position[0], y = rotated[1] + position[1], z = rotated[2] + position[2];
      minX = Math.min(minX, x); minY = Math.min(minY, y); minZ = Math.min(minZ, z);
      maxX = Math.max(maxX, x); maxY = Math.max(maxY, y); maxZ = Math.max(maxZ, z);
    }
    return new double[]{minX, minY, minZ, maxX, maxY, maxZ};
  }

  /** Overlap depth of two AABBs on one axis; <= 0 means they do not overlap there. */
  public static double overlapDepth(double minA, double maxA, double minB, double maxB) {
    return Math.min(maxA, maxB) - Math.max(minA, minB);
  }
}
