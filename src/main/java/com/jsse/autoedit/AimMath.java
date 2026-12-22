package com.jsse.autoedit;

/**
 * Pure rotation and distance math, free of any Minecraft types so it can be
 * unit-tested.
 *
 * Conventions (Minecraft 1.8.9): Y is up, angles are in degrees, yaw 0 faces +Z
 * (south), yaw 90 faces -X (west), positive pitch looks down.
 */
final class AimMath {

    private AimMath() {}

    /** Wraps an angle difference into [-180, 180). */
    static float wrapDegrees(float degrees) {
        float d = degrees % 360.0f;
        if (d >= 180.0f) d -= 360.0f;
        if (d < -180.0f) d += 360.0f;
        return d;
    }

    static float clampPitch(float pitch) {
        if (pitch > 90.0f) return 90.0f;
        if (pitch < -90.0f) return -90.0f;
        return pitch;
    }

    /**
     * Combined yaw/pitch angular distance between two rotations, taking the short
     * way round for yaw.
     */
    static float angularDistance(float yaw, float pitch, float targetYaw, float targetPitch) {
        float dYaw = wrapDegrees(targetYaw - yaw);
        float dPitch = targetPitch - pitch;
        return (float) Math.sqrt(dYaw * dYaw + dPitch * dPitch);
    }

    /**
     * One step from (yaw, pitch) toward the target, moving at most maxStep degrees
     * in combined angular distance. Returns exactly the target once it is within
     * one step. maxStep must be positive.
     */
    static float[] stepToward(float yaw, float pitch, float targetYaw, float targetPitch, float maxStep) {
        float dYaw = wrapDegrees(targetYaw - yaw);
        float dPitch = targetPitch - pitch;
        float distance = (float) Math.sqrt(dYaw * dYaw + dPitch * dPitch);
        if (distance <= maxStep) return new float[] {targetYaw, targetPitch};
        float scale = maxStep / distance;
        return new float[] {yaw + dYaw * scale, pitch + dPitch * scale};
    }

    /**
     * Vanilla 1.8.9 sensitivity grid: the angular size of one mouse count.
     * Rotation deltas must land on this grid to match a real mouse.
     */
    static float sensitivityGrid(float sensitivity) {
        float f = sensitivity * 0.6f + 0.2f;
        float f1 = f * f * f * 8.0f;
        return f1 * 0.15f;
    }

    /** Snaps a delta onto the sensitivity grid. */
    static float quantize(float value, float grid) {
        if (grid <= 0.0f) return value;
        return Math.round(value / grid) * grid;
    }

    /**
     * Same as {@link #stepToward}, but every yaw/pitch delta is quantized onto
     * the sensitivity grid. A non-zero step is always at least one grid unit.
     */
    static float[] stepTowardGridded(
            float yaw, float pitch,
            float targetYaw, float targetPitch,
            float maxStep, float grid) {

        float dYaw = wrapDegrees(targetYaw - yaw);
        float dPitch = targetPitch - pitch;
        float distance = (float) Math.sqrt(dYaw * dYaw + dPitch * dPitch);
        if (distance <= 1.0e-6f) return new float[] {yaw, pitch};

        float step = Math.min(maxStep, distance);
        float scale = step / distance;

        float qYaw = quantize(dYaw * scale, grid);
        float qPitch = quantize(dPitch * scale, grid);

        if (Math.abs(qYaw) > Math.abs(dYaw)) qYaw = dYaw;
        if (Math.abs(qPitch) > Math.abs(dPitch)) qPitch = dPitch;

        if (Math.abs(qYaw) < 1.0e-6f && Math.abs(qPitch) < 1.0e-6f) {
            if (Math.abs(dYaw) >= Math.abs(dPitch)) {
                qYaw = Math.signum(dYaw) * grid;
                if (Math.abs(qYaw) > Math.abs(dYaw)) qYaw = dYaw;
            } else {
                qPitch = Math.signum(dPitch) * grid;
                if (Math.abs(qPitch) > Math.abs(dPitch)) qPitch = dPitch;
            }
        }

        return new float[] {yaw + qYaw, pitch + qPitch};
    }

    /** Unit look vector {x, y, z} for the given rotation. */
    static double[] lookVector(float yaw, float pitch) {
        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(pitch);
        double cosPitch = Math.cos(pitchRad);
        return new double[] {
                -Math.sin(yawRad) * cosPitch,
                -Math.sin(pitchRad),
                Math.cos(yawRad) * cosPitch
        };
    }

    /** Yaw that faces the horizontal offset (dx, dz). Returns fallbackYaw when degenerate. */
    static float yawTo(double dx, double dz, float fallbackYaw) {
        if (Math.abs(dx) + Math.abs(dz) < 1.0e-6) return fallbackYaw;
        return (float) Math.toDegrees(Math.atan2(-dx, dz));
    }

    /** Pitch that faces the offset (dx, dy, dz). */
    static float pitchTo(double dx, double dy, double dz) {
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        return (float) -Math.toDegrees(Math.atan2(dy, horizontal));
    }

    /** Distance from the point (px, py, pz) to the closest point of an axis-aligned box; 0 when inside. */
    static double distanceToBox(
            double px, double py, double pz,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ) {
        double dx = Math.max(Math.max(minX - px, 0.0), px - maxX);
        double dy = Math.max(Math.max(minY - py, 0.0), py - maxY);
        double dz = Math.max(Math.max(minZ - pz, 0.0), pz - maxZ);
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
