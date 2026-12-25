package dev.lumora.core.perf;

/**
 * The view of the current world frame, for cheap "is this on the screen at all" checks without allocations (render
 * thread only). The version adapter sets it at the start of the world part of a frame ({@link #set}) and clears it at the
 * end ({@link #clear}); while it is not set, everything counts as visible, as in the {@link ShadowPass} of a shader mod.
 * <p>
 * Only the four side planes are used: together they also exclude everything behind the camera, and the result does not
 * depend on the depth range of the graphics API or on the render distance.
 */
public final class ViewFrustum {
    /** Four planes (left, right, bottom, top): normal x, y, z and distance, relative to the camera. */
    private static final double[] P = new double[16];
    private static double camX;
    private static double camY;
    private static double camZ;
    private static boolean valid;

    private ViewFrustum() {
    }

    /**
     * @param m    projection * view rotation, column-major (JOML {@code Matrix4f.get(float[])}, OpenGL), for positions
     *             relative to the camera
     * @param camX camera position
     */
    public static void set(float[] m, double camX, double camY, double camZ) {
        boolean ok = true;
        for (int i = 0; i < 4; i++) {
            int row = i >> 1;
            float sign = (i & 1) == 0 ? 1 : -1;
            double a = m[3] + sign * m[row];
            double b = m[7] + sign * m[4 + row];
            double c = m[11] + sign * m[8 + row];
            double d = m[15] + sign * m[12 + row];
            double len = Math.sqrt(a * a + b * b + c * c);
            if (!(len > 1.0e-9) || Double.isInfinite(len) || Double.isNaN(d)) {
                ok = false;
                break;
            }
            P[i * 4] = a / len;
            P[i * 4 + 1] = b / len;
            P[i * 4 + 2] = c / len;
            P[i * 4 + 3] = d / len;
        }
        ViewFrustum.camX = camX;
        ViewFrustum.camY = camY;
        ViewFrustum.camZ = camZ;
        valid = ok;
    }

    /** End of the world part of a frame: everything counts as visible until the next {@link #set}. */
    public static void clear() {
        valid = false;
    }

    public static boolean isSet() {
        return valid;
    }

    /** Whether a part of the sphere can be on the screen (never a wrong "no"). */
    public static boolean sphere(double x, double y, double z, double radius) {
        if (!valid || ShadowPass.active()) {
            return true;
        }
        double[] p = P;
        double dx = x - camX;
        double dy = y - camY;
        double dz = z - camZ;
        for (int i = 0; i < 16; i += 4) {
            if (p[i] * dx + p[i + 1] * dy + p[i + 2] * dz + p[i + 3] < -radius) {
                return false;
            }
        }
        return true;
    }

    /** Whether a part of the box can be on the screen (never a wrong "no"). */
    public static boolean box(double x0, double y0, double z0, double x1, double y1, double z1) {
        if (!valid || ShadowPass.active()) {
            return true;
        }
        double[] p = P;
        double ax = x0 - camX;
        double ay = y0 - camY;
        double az = z0 - camZ;
        double bx = x1 - camX;
        double by = y1 - camY;
        double bz = z1 - camZ;
        for (int i = 0; i < 16; i += 4) {
            double a = p[i];
            double b = p[i + 1];
            double c = p[i + 2];
            // the corner farthest along the plane's normal
            if (a * (a > 0 ? bx : ax) + b * (b > 0 ? by : ay) + c * (c > 0 ? bz : az) + p[i + 3] < 0) {
                return false;
            }
        }
        return true;
    }
}
