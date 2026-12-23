package com.medassist.util;

/**
 * Central repository of application-wide string constants for the MedAssist system.
 *
 * <p>All magic strings, file paths, and configurable time constants used across
 * services and UI panels are declared here. Using constants prevents typos and
 * makes global changes easy to manage from a single file.</p>
 *
 * @author MedAssist Team
 * @version 1.0
 */
public final class AppConstants {

    // -------------------------------------------------------------------------
    // Application Metadata
    // -------------------------------------------------------------------------

    /** Human-readable application name displayed in the title bar. */
    public static final String APP_NAME = "MedAssist — AI Medication Adherence System";

    /** Application version string. */
    public static final String APP_VERSION = "1.0.0";

    // -------------------------------------------------------------------------
    // File Paths
    // -------------------------------------------------------------------------

    /** Directory under the user's home folder where all MedAssist data files are stored. */
    public static final String DATA_DIR = System.getProperty("user.home") + "/MedAssist/data/";

    /** Full path to the patient data JSON file. */
    public static final String PATIENT_FILE_PATH = DATA_DIR + "patient_data.json";

    /** Full path to the dose log text file. */
    public static final String DOSE_LOG_FILE_PATH = DATA_DIR + "dose_log.txt";

    /** Full path to the escalation log text file. */
    public static final String ESCALATION_LOG_FILE_PATH = DATA_DIR + "escalation_log.txt";

    // -------------------------------------------------------------------------
    // Timing Constants
    // -------------------------------------------------------------------------

    /**
     * Grace period in minutes before a missed dose is escalated.
     * The reminder may be re-fired after this interval if the user is inactive.
     */
    public static final int GRACE_PERIOD_MINUTES = 15;

    /**
     * Interval in minutes at which the EscalationService polls for CRITICAL_MISSED doses.
     */
    public static final int ESCALATION_INTERVAL_MINUTES = 5;

    /**
     * Delay in minutes to re-fire a reminder when the user is detected as inactive.
     */
    public static final int INACTIVE_DELAY_MINUTES = 2;

    // -------------------------------------------------------------------------
    // Email Configuration (from environment variables)
    // -------------------------------------------------------------------------

    /**
     * SMTP host for outgoing escalation emails.
     * Reads from {@code MEDASSIST_SMTP_HOST} env var, defaults to {@code smtp.gmail.com}.
     * See {@code .env.example} for expected values.
     */
    public static final String SMTP_HOST = getEnvOrDefault("MEDASSIST_SMTP_HOST", "smtp.gmail.com");

    /**
     * SMTP port for TLS-based mail submission.
     * Reads from {@code MEDASSIST_SMTP_PORT} env var, defaults to {@code 587}.
     */
    public static final int SMTP_PORT = parsePortOrDefault("MEDASSIST_SMTP_PORT", 587);

    /**
     * Sender email address.
     * Reads from {@code MEDASSIST_SENDER_EMAIL} env var. Never hardcoded.
     */
    public static final String SENDER_EMAIL = getEnvOrDefault("MEDASSIST_SENDER_EMAIL", "");

    /**
     * Sender email password / app-specific password.
     * Reads from {@code MEDASSIST_SENDER_PASSWORD} env var. Never hardcoded.
     */
    public static final String SENDER_PASSWORD = getEnvOrDefault("MEDASSIST_SENDER_PASSWORD", "");

    /**
     * Optional Tesseract OCR tessdata directory path.
     * Reads from {@code MEDASSIST_TESSDATA_PATH} env var, defaults to {@code ./tessdata}.
     */
    public static final String TESSDATA_PATH = getEnvOrDefault("MEDASSIST_TESSDATA_PATH", "./tessdata");

    /** Persistent non-clinical educational prototype disclaimer. */
    public static final String NON_CLINICAL_DISCLAIMER =
            "⚠  EDUCATIONAL/RESEARCH PROTOTYPE ONLY — NOT FOR CLINICAL USE. "
                    + "Always verify medications with a licensed healthcare professional.";

    private static String getEnvOrDefault(String name, String defaultValue) {
        String value = System.getenv(name);
        return (value != null && !value.isBlank()) ? value.trim() : defaultValue;
    }

    private static int parsePortOrDefault(String name, int defaultPort) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            return defaultPort;
        }
        try {
            int port = Integer.parseInt(value.trim());
            return (port >= 1 && port <= 65535) ? port : defaultPort;
        } catch (NumberFormatException e) {
            return defaultPort;
        }
    }

    // -------------------------------------------------------------------------
    // UI Constants
    // -------------------------------------------------------------------------

    /** Default width of the main application window in pixels. */
    public static final int WINDOW_WIDTH = 1000;

    /** Default height of the main application window in pixels. */
    public static final int WINDOW_HEIGHT = 680;

    /** Minimum confidence threshold below which OCR results are flagged for review. */
    public static final double OCR_CONFIDENCE_THRESHOLD = 0.75;

    // -------------------------------------------------------------------------
    // Command Keywords
    // -------------------------------------------------------------------------

    /** Command type returned when 'taken' is detected in voice input. */
    public static final String CMD_TAKEN = "CMD_TAKEN";

    /** Command type returned when 'missed' is detected in voice input. */
    public static final String CMD_MISSED = "CMD_MISSED";

    /** Command type returned when 'add' is detected in voice input. */
    public static final String CMD_ADD = "CMD_ADD";

    /** Command type returned when 'schedule' is detected in voice input. */
    public static final String CMD_SCHEDULE = "CMD_SCHEDULE";

    /** Command type returned when 'scan' is detected in voice input. */
    public static final String CMD_SCAN = "CMD_SCAN";

    /** Command type returned when no keyword is matched. */
    public static final String CMD_UNKNOWN = "CMD_UNKNOWN";

    /** Private constructor prevents instantiation of this utility class. */
    private AppConstants() {
        throw new UnsupportedOperationException("AppConstants is a utility class.");
    }
}
