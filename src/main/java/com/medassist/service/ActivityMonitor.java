package com.medassist.service;

import java.awt.MouseInfo;
import java.awt.Point;
import java.time.LocalTime;

/**
 * Detects whether the patient is currently active by monitoring real system input.
 *
 * <p>Uses {@link MouseInfo} from the AWT toolkit to sample the mouse cursor position
 * at two points in time (separated by {@value #POLL_INTERVAL_MS} ms). If the position
 * has not changed, the system is considered idle and the patient likely inactive.</p>
 *
 * <p>A time-of-day guard is also applied: between 22:00 and 06:00 the patient is
 * always treated as inactive (sleep hours), regardless of mouse movement.</p>
 *
 * <p><b>Deterministic Fallback:</b> In headless environments or when mouse detection
 * fails, returns {@code true} during waking hours (06:00-22:00) and {@code false}
 * during sleep hours (22:00-06:00) — no randomness, ensuring test reproducibility.</p>
 *
 * <p>This class is stateless and cannot be instantiated.</p>
 *
 * @author MedAssist Team
 * @version 2.0
 * @see ReminderService
 */
public final class ActivityMonitor {

    /**
     * How long (ms) to wait between the two mouse-position samples.
     * 30 seconds gives a realistic "idle" detection window without blocking the caller
     * too long — callers should invoke this from a background thread.
     */
    private static final long POLL_INTERVAL_MS = 30_000L;

    /** Private constructor prevents instantiation. */
    private ActivityMonitor() {
        throw new UnsupportedOperationException("ActivityMonitor is a utility class.");
    }

    /**
     * Determines whether the patient is currently active by comparing two mouse
     * cursor positions sampled {@value #POLL_INTERVAL_MS} milliseconds apart.
     *
     * <p>Decision logic:
     * <ol>
     *   <li><b>Sleep-hour guard</b>: returns {@code false} immediately if the current
     *       hour is between 22:00 and 06:00.</li>
     *   <li><b>Mouse-idle check</b>: takes an initial cursor reading, sleeps for
     *       {@value #POLL_INTERVAL_MS} ms, then takes a second reading.
     *       If the cursor coordinates are identical, the patient is considered inactive.</li>
     *   <li><b>Deterministic fallback</b>: if {@link MouseInfo#getPointerInfo()} returns {@code null}
     *       (headless environment), returns {@code true} during waking hours (06:00-22:00)
     *       and {@code false} during sleep hours (22:00-06:00) — no randomness.</li>
     * </ol>
     * </p>
     *
     * @return {@code true} if mouse movement was detected (patient active),
     *         {@code false} if the cursor was stationary or it is a sleep hour
     */
    public static boolean isUserActive() {
        int hour = LocalTime.now().getHour();

        // ── 1. Sleep-hour guard ──────────────────────────────────────────────
        if (hour >= 22 || hour < 6) {
            System.out.println("[ActivityMonitor] Sleep hours — patient inactive (hour=" + hour + ").");
            return false;
        }

        // ── 2. Mouse idle detection ──────────────────────────────────────────
        try {
            java.awt.PointerInfo pi1 = MouseInfo.getPointerInfo();
            if (pi1 == null) {
                // Headless environment — deterministic fallback: active during waking hours
                return deterministicFallback(hour);
            }

            Point pos1 = pi1.getLocation();
            System.out.println("[ActivityMonitor] Mouse at (" + pos1.x + "," + pos1.y
                    + ") — waiting " + (POLL_INTERVAL_MS / 1000) + "s to detect movement…");

            Thread.sleep(POLL_INTERVAL_MS);

            java.awt.PointerInfo pi2 = MouseInfo.getPointerInfo();
            if (pi2 == null) {
                return deterministicFallback(hour);
            }

            Point pos2 = pi2.getLocation();
            boolean moved = !pos1.equals(pos2);

            System.out.println("[ActivityMonitor] Mouse was " + (moved ? "MOVED" : "STATIONARY")
                    + " (" + pos2.x + "," + pos2.y + ") — patient " + (moved ? "ACTIVE" : "INACTIVE") + ".");
            return moved;

        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            System.out.println("[ActivityMonitor] Interrupted during idle check — assuming active.");
            return true;
        } catch (Exception e) {
            System.err.println("[ActivityMonitor] Mouse detection error: " + e.getMessage()
                    + " — using deterministic fallback.");
            return deterministicFallback(hour);
        }
    }

    /**
     * Returns {@code true} if the given hour falls within sleep hours (22:00–05:59).
     */
    public static boolean isSleepHour(int hour) {
        return hour >= 22 || hour < 6;
    }

    /**
     * Deterministic fallback used when mouse detection is unavailable.
     * Returns {@code true} during waking hours (06:00-22:00), {@code false} during sleep hours.
     * No randomness - ensures test reproducibility and predictable behavior in CI/headless.
     *
     * @param hour current hour of day (0-23)
     * @return {@code true} if within waking hours
     */
    public static boolean deterministicFallback(int hour) {
        boolean active = !isSleepHour(hour);
        System.out.println("[ActivityMonitor] Deterministic fallback — patient active=" + active
                + " (waking hours: 06-22, current hour=" + hour + ").");
        return active;
    }
}
