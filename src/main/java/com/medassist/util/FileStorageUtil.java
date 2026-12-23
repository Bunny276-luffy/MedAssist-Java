package com.medassist.util;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.medassist.model.DoseLog;
import com.medassist.model.Patient;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Provides static utility methods for power-loss-safe persistence of MedAssist data.
 *
 * <p>Patient records are serialized to JSON ({@code patient_data.json}) using Jackson
 * with synchronized atomic write-fsync-rename semantics. Zero Java binary deserialization
 * ({@code ObjectInputStream}) is used anywhere in this class.</p>
 *
 * <p>All methods create the target directory automatically if it does not exist.
 * This class is stateless (modulo synchronization lock) and cannot be instantiated.</p>
 *
 * @author MedAssist Team
 * @version 3.0
 * @see AppConstants#PATIENT_FILE_PATH
 * @see AppConstants#DOSE_LOG_FILE_PATH
 */
public final class FileStorageUtil {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(SerializationFeature.INDENT_OUTPUT);

    /** Synchronization lock protecting concurrent reads/writes across EDT and background threads. */
    private static final Object IO_LOCK = new Object();

    /** Test property to override data directory. */
    private static final String TEST_DATA_DIR_PROP = "medassist.test.data.dir";

    private static final DateTimeFormatter BACKUP_TS =
            DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    /** Private constructor prevents instantiation. */
    private FileStorageUtil() {
        throw new UnsupportedOperationException("FileStorageUtil is a utility class.");
    }

    /**
     * Returns the effective data directory, honoring {@code medassist.test.data.dir}
     * when set (used by isolated unit tests).
     *
     * @return the resolved data directory path
     */
    public static Path getDataDirectory() {
        String testDir = System.getProperty(TEST_DATA_DIR_PROP);
        if (testDir != null && !testDir.isBlank()) {
            return Path.of(testDir);
        }
        return Paths.get(AppConstants.DATA_DIR);
    }

    /**
     * Gets the patient JSON file path, honoring {@code medassist.test.data.dir}.
     */
    public static Path getPatientFilePath() {
        return getDataDirectory().resolve("patient_data.json");
    }

    /**
     * Gets the dose log file path, honoring {@code medassist.test.data.dir}.
     */
    public static Path getDoseLogFilePath() {
        return getDataDirectory().resolve("dose_log.txt");
    }

    /**
     * Gets the escalation log file path, honoring {@code medassist.test.data.dir}.
     */
    public static Path getEscalationLogFilePath() {
        return getDataDirectory().resolve("escalation_log.txt");
    }

    /**
     * Gets the escalation state JSON path, honoring {@code medassist.test.data.dir}.
     */
    public static Path getEscalationStateFilePath() {
        return getDataDirectory().resolve("escalation_state.json");
    }

    /**
     * Writes bytes to a temporary sibling file, forces bytes to disk ({@code fsync}),
     * and atomically replaces the target file. Falls back to non-atomic replace only
     * if the underlying filesystem throws {@link AtomicMoveNotSupportedException}.
     *
     * @param targetPath destination file path
     * @param content    serialized bytes to write
     * @throws IOException if writing or moving fails
     */
    public static void atomicWriteBytes(Path targetPath, byte[] content) throws IOException {
        synchronized (IO_LOCK) {
            Path parent = targetPath.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }

            Path tempPath = targetPath.resolveSibling(targetPath.getFileName() + ".tmp");
            try (FileChannel channel = FileChannel.open(tempPath,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE)) {
                java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(content);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }

            try {
                Files.move(tempPath, targetPath,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tempPath, targetPath, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /**
     * Serializes the given {@link Patient} object to {@code patient_data.json}
     * using power-loss-safe atomic JSON write (temp file + fsync + atomic rename).
     *
     * @param patient the patient to persist; must not be {@code null}
     * @throws IOException if the file cannot be written
     */
    public static void savePatient(Patient patient) throws IOException {
        if (patient == null) {
            throw new IllegalArgumentException("Cannot save null patient");
        }
        synchronized (IO_LOCK) {
            ensureDataDirectory();
            Path targetPath = getPatientFilePath();
            byte[] jsonBytes = MAPPER.writeValueAsBytes(patient);
            atomicWriteBytes(targetPath, jsonBytes);
            System.out.println("[FileStorageUtil] Patient saved (atomic JSON): " + patient.getName());
        }
    }

    /**
     * Deserializes and returns the {@link Patient} object from {@code patient_data.json}.
     *
     * <p>Returns {@code null} ONLY if the file does not exist (first-run scenario).
     * Legacy {@code .ser} files are NEVER deserialized with {@code ObjectInputStream}
     * for security (CWE-502). If a JSON file is corrupt, it is backed up to
     * {@code patient_data.json.corrupt.<timestamp>} and an {@link IOException} is thrown
     * so callers do NOT silently overwrite real patient data with demo records.</p>
     *
     * <p>Preserves all actual medication dose statuses ({@code TAKEN}, {@code MISSED},
     * {@code CRITICAL_MISSED}, {@code PENDING}, {@code SKIPPED}) across restarts.</p>
     *
     * @return the deserialized {@link Patient}, or {@code null} if no file exists yet
     * @throws IOException if the JSON file exists but cannot be read or parsed
     */
    public static Patient loadPatient() throws IOException {
        synchronized (IO_LOCK) {
            Path targetPath = getPatientFilePath();

            if (Files.exists(targetPath)) {
                try {
                    Patient patient = MAPPER.readValue(targetPath.toFile(), Patient.class);
                    if (patient == null) {
                        throw new IOException("Parsed patient JSON was null");
                    }
                    if (patient.getMedications() == null) {
                        patient.setMedications(new java.util.ArrayList<>());
                    }
                    System.out.println("[FileStorageUtil] Patient loaded (JSON): " + patient.getName());
                    System.out.println("[FileStorageUtil] Preserved medication statuses: "
                            + patient.getMedications().stream()
                            .map(m -> m.getDrugName() + "=" + m.getStatus())
                            .toList());
                    return patient;
                } catch (IOException e) {
                    Path backupPath = targetPath.resolveSibling(
                            targetPath.getFileName() + ".corrupt." + LocalDateTime.now().format(BACKUP_TS));
                    try {
                        Files.copy(targetPath, backupPath, StandardCopyOption.REPLACE_EXISTING);
                        System.err.println("[FileStorageUtil] Corrupt patient JSON backed up to: " + backupPath);
                    } catch (IOException backupErr) {
                        System.err.println("[FileStorageUtil] Failed to back up corrupt JSON: " + backupErr.getMessage());
                    }
                    throw new IOException("Corrupt patient_data.json (backed up to preserve records): "
                            + e.getMessage(), e);
                }
            }

            // Warn if legacy .ser file exists, but NEVER deserialize via ObjectInputStream.
            Path legacySerPath = targetPath.resolveSibling("patient_data.ser");
            Path oldSerPath = getDataDirectory().resolve("patient.ser");
            if (Files.exists(legacySerPath) || Files.exists(oldSerPath)) {
                System.err.println("[FileStorageUtil] Legacy .ser file detected. "
                        + "Binary Java deserialization is disabled for safety; "
                        + "please re-enter medications manually into JSON storage.");
            }

            System.out.println("[FileStorageUtil] No patient file found — first run.");
            return null;
        }
    }

    /**
     * Appends a {@link DoseLog} entry to the dose log text file.
     *
     * @param log the dose log entry to append; must not be {@code null}
     * @throws IOException if the file cannot be written
     */
    public static void saveDoseLog(DoseLog log) throws IOException {
        synchronized (IO_LOCK) {
            ensureDataDirectory();
            String entry = LocalDateTime.now()
                    + " | " + log.getMedicationName()
                    + " | Scheduled: " + log.getScheduledTime()
                    + " | Taken: " + (log.getActualTakenTime() != null ? log.getActualTakenTime() : "N/A")
                    + " | Status: " + log.getStatus()
                    + System.lineSeparator();

            Path path = getDoseLogFilePath();
            Files.writeString(path, entry,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
            System.out.println("[FileStorageUtil] DoseLog saved: " + log.getMedicationName());
        }
    }

    /**
     * Appends an escalation alert message to the escalation log text file.
     *
     * @param message the escalation message to log; must not be {@code null}
     * @throws IOException if the file cannot be written
     */
    public static void saveEscalationLog(String message) throws IOException {
        synchronized (IO_LOCK) {
            ensureDataDirectory();
            String entry = LocalDateTime.now() + " | " + message + System.lineSeparator();
            Path path = getEscalationLogFilePath();
            Files.writeString(path, entry,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        }
    }

    /**
     * Reads all lines from the escalation log file and returns them as a single string.
     *
     * @return the full contents of the escalation log, or an empty string if not found
     */
    public static String readEscalationLog() {
        synchronized (IO_LOCK) {
            try {
                Path path = getEscalationLogFilePath();
                if (!Files.exists(path)) {
                    return "";
                }
                return Files.readString(path);
            } catch (IOException e) {
                return "Could not read escalation log: " + e.getMessage();
            }
        }
    }

    /**
     * Ensures that the effective data directory exists.
     *
     * @throws IOException if the directory cannot be created
     */
    private static void ensureDataDirectory() throws IOException {
        Path dir = getDataDirectory();
        if (!Files.exists(dir)) {
            Files.createDirectories(dir);
        }
    }
}
