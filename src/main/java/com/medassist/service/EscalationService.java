package com.medassist.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.medassist.exception.EscalationException;
import com.medassist.model.Medication;
import com.medassist.model.MedicationStatus;
import com.medassist.model.Patient;
import com.medassist.util.AppConstants;
import com.medassist.util.FileStorageUtil;

import javax.mail.*;
import javax.mail.internet.InternetAddress;
import javax.mail.internet.MimeMessage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Service that monitors the patient's dose history and escalates critical missed doses
 * to the associated caregiver via email.
 *
 * <p><b>Persistent Deduplication:</b> Uses an atomically persisted JSON file
 * ({@code escalation_state.json}) to track which medications have already been escalated
 * for which scheduled dose times, preventing duplicate alerts across application restarts.
 * The key is {@code "drugName|scheduledTime"} (e.g., {@code "Aspirin|09:00"}).</p>
 *
 * <p>Email credentials are read strictly from environment variables via {@link AppConstants}.
 * No SMTP passwords are ever hardcoded.</p>
 *
 * @author MedAssist Team
 * @version 3.0
 * @see Notifiable
 * @see AppConstants
 */
public class EscalationService implements Notifiable {

    /** The patient whose dose log is monitored for escalation triggers. */
    private final Patient patient;

    /** Background daemon scheduler that polls for CRITICAL_MISSED events. */
    private final ScheduledExecutorService scheduler;

    /**
     * Persisted set of escalated dose keys (drugName|scheduledTime) to prevent
     * duplicate alerts across restarts. Loaded from escalation_state.json on startup.
     */
    private final Set<String> escalatedDoses = ConcurrentHashMap.newKeySet();

    /** Path to the escalation state JSON file. */
    private final Path escalationStatePath;

    /** Jackson mapper for persisting escalation state. */
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule());

    /** Thread-safe list of escalation alert messages displayed in the CaregiverPanel. */
    private final List<String> escalationHistory = new CopyOnWriteArrayList<>();

    /**
     * Constructs a new {@code EscalationService} for the given patient.
     * Loads persisted escalation state from disk.
     *
     * @param patient the patient to monitor; must not be {@code null}
     */
    public EscalationService(Patient patient) {
        this.patient = patient;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "MedAssist-Escalation");
            t.setDaemon(true);
            return t;
        });
        this.escalationStatePath = FileStorageUtil.getEscalationStateFilePath();
        loadEscalationState();
    }

    /**
     * Loads the set of already-escalated dose keys from the JSON file.
     */
    private void loadEscalationState() {
        try {
            if (Files.exists(escalationStatePath)) {
                List<String> keys = MAPPER.readValue(
                        escalationStatePath.toFile(),
                        MAPPER.getTypeFactory().constructCollectionType(List.class, String.class));
                if (keys != null) {
                    escalatedDoses.addAll(keys);
                    System.out.println("[EscalationService] Loaded " + keys.size()
                            + " persisted escalation keys from " + escalationStatePath);
                }
            } else {
                System.out.println("[EscalationService] No persisted escalation state found — fresh start.");
            }
        } catch (Exception e) {
            System.err.println("[EscalationService] Failed to load escalation state: " + e.getMessage()
                    + " — starting fresh.");
        }
    }

    /**
     * Persists the current set of escalated dose keys to the JSON file atomically.
     */
    private void saveEscalationState() {
        try {
            byte[] jsonBytes = MAPPER.writeValueAsBytes(new ArrayList<>(escalatedDoses));
            FileStorageUtil.atomicWriteBytes(escalationStatePath, jsonBytes);
        } catch (IOException e) {
            System.err.println("[EscalationService] Failed to save escalation state: " + e.getMessage());
        }
    }

    /**
     * Generates a unique normalized key for a medication dose.
     * Format: {@code drugName|scheduledTime} (e.g., {@code "aspirin|09:00"}).
     */
    public String doseKey(Medication medication) {
        String name = medication.getDrugName() == null ? "unknown" : medication.getDrugName().trim().toLowerCase(Locale.ROOT);
        String time = medication.getScheduledTime() == null ? "unscheduled" : medication.getScheduledTime().toString();
        return name + "|" + time;
    }

    /**
     * Returns whether the given medication dose has already been escalated.
     *
     * @param medication the medication to check
     * @return {@code true} if already recorded in the persistent dedup set
     */
    public boolean isAlreadyEscalated(Medication medication) {
        return escalatedDoses.contains(doseKey(medication));
    }

    /**
     * Starts the background escalation monitoring loop.
     */
    public void startMonitoring() {
        scheduler.scheduleAtFixedRate(() -> {
            try {
                checkAndEscalate();
            } catch (EscalationException e) {
                System.err.println("[EscalationService] Escalation failed: " + e.getMessage());
            }
        }, AppConstants.ESCALATION_INTERVAL_MINUTES,
                AppConstants.ESCALATION_INTERVAL_MINUTES,
                TimeUnit.MINUTES);

        System.out.println("[EscalationService] Monitoring started — polling every "
                + AppConstants.ESCALATION_INTERVAL_MINUTES + " minutes.");
    }

    /**
     * Stops the background monitoring scheduler gracefully.
     */
    public void stopMonitoring() {
        scheduler.shutdown();
        try {
            if (!scheduler.awaitTermination(5, TimeUnit.SECONDS)) {
                scheduler.shutdownNow();
            }
        } catch (InterruptedException e) {
            scheduler.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Checks the patient's medication list for any CRITICAL_MISSED entries and
     * escalates each one.
     */
    private void checkAndEscalate() throws EscalationException {
        for (Medication med : new ArrayList<>(patient.getMedications())) {
            if (med.getStatus() == MedicationStatus.CRITICAL_MISSED) {
                escalate(patient, med);
            }
        }
    }

    /**
     * Triggers an immediate caregiver alert for a specific critical medication.
     *
     * <p>Deduplicates across restarts via {@code escalation_state.json}. If SMTP
     * credentials are not configured, logs an offline local escalation alert and
     * still persists the dedup key so repeated alerts do not spam the log.</p>
     *
     * @param patient    the patient who missed the critical dose
     * @param medication the medication that was missed
     */
    @Override
    public synchronized void escalate(Patient patient, Medication medication) {
        if (patient == null || medication == null) {
            return;
        }
        String key = doseKey(medication);

        if (escalatedDoses.contains(key)) {
            System.out.println("[EscalationService] Alert already sent for: " + key);
            return;
        }

        String caregiverEmail = (patient.getCaregiver() != null && patient.getCaregiver().getEmail() != null)
                ? patient.getCaregiver().getEmail()
                : "(no caregiver email)";
        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));

        try {
            String deliveryMode;
            if (!isSmtpConfigured()) {
                deliveryMode = "LOCAL_ONLY (SMTP credentials not configured in environment)";
                System.err.println("[EscalationService] " + deliveryMode
                        + " — see .env.example to configure email alerts.");
            } else {
                sendEscalationEmail(patient, medication);
                deliveryMode = "EMAIL sent to " + caregiverEmail;
            }

            String logMsg = "ESCALATION [" + deliveryMode + "] for " + medication.getDrugName()
                    + " at " + medication.getScheduledTime()
                    + " on " + timestamp;
            escalationHistory.add(logMsg);
            sendNotification(logMsg);
            FileStorageUtil.saveEscalationLog(logMsg);

            // Persist dedup key atomically across restarts
            escalatedDoses.add(key);
            saveEscalationState();

        } catch (EscalationException | IOException e) {
            System.err.println("[EscalationService] Failed to escalate: " + e.getMessage());
            escalationHistory.add("ESCALATION_FAILED for " + medication.getDrugName()
                    + " at " + medication.getScheduledTime() + " on " + timestamp
                    + " — " + e.getMessage());
        }
    }

    /**
     * Returns {@code true} if both sender email and sender password are configured via environment.
     */
    public boolean isSmtpConfigured() {
        return !AppConstants.SENDER_EMAIL.isBlank() && !AppConstants.SENDER_PASSWORD.isBlank();
    }

    /**
     * Sends a plain-text notification message.
     *
     * @param message the notification content
     */
    @Override
    public void sendNotification(String message) {
        System.out.println("[EscalationService] NOTIFICATION: " + message);
    }

    /**
     * Constructs and sends an HTML email to the caregiver using JavaMail API.
     *
     * @param patient    the patient who missed the dose
     * @param medication the missed critical medication
     * @throws EscalationException if SMTP is misconfigured or JavaMail fails to send
     */
    private void sendEscalationEmail(Patient patient, Medication medication)
            throws EscalationException {
        if (!isSmtpConfigured()) {
            throw new EscalationException(
                    "SMTP credentials not configured (set MEDASSIST_SENDER_EMAIL and MEDASSIST_SENDER_PASSWORD).");
        }
        if (patient.getCaregiver() == null || patient.getCaregiver().getEmail() == null
                || patient.getCaregiver().getEmail().isBlank()) {
            throw new EscalationException("Caregiver email address is missing.");
        }

        Properties props = new Properties();
        props.put("mail.smtp.auth", "true");
        props.put("mail.smtp.starttls.enable", "true");
        props.put("mail.smtp.host", AppConstants.SMTP_HOST);
        props.put("mail.smtp.port", String.valueOf(AppConstants.SMTP_PORT));
        props.put("mail.smtp.connectiontimeout", "10000");
        props.put("mail.smtp.timeout", "10000");

        Session session = Session.getInstance(props, new Authenticator() {
            @Override
            protected PasswordAuthentication getPasswordAuthentication() {
                return new PasswordAuthentication(
                        AppConstants.SENDER_EMAIL, AppConstants.SENDER_PASSWORD);
            }
        });

        try {
            Message msg = new MimeMessage(session);
            msg.setFrom(new InternetAddress(AppConstants.SENDER_EMAIL));
            msg.setRecipients(Message.RecipientType.TO,
                    InternetAddress.parse(patient.getCaregiver().getEmail()));
            msg.setSubject("⚠️ MedAssist ALERT: Critical Missed Dose — " + patient.getName());
            msg.setContent(buildEmailBody(patient, medication), "text/html; charset=utf-8");

            Transport.send(msg);
            System.out.println("[EscalationService] Email sent to: "
                    + patient.getCaregiver().getEmail());
        } catch (MessagingException e) {
            throw new EscalationException(
                    "Failed to send escalation email: " + e.getMessage(), e);
        }
    }

    /**
     * Builds the HTML body for the escalation email with proper HTML escaping.
     */
    private String buildEmailBody(Patient patient, Medication medication) {
        String cgName = escapeHtml(patient.getCaregiver() != null ? patient.getCaregiver().getName() : "Caregiver");
        String patientName = escapeHtml(patient.getName());
        String drugName = escapeHtml(medication.getDrugName());
        String dosage = escapeHtml(medication.getDosage());
        String sched = escapeHtml(String.valueOf(medication.getScheduledTime()));
        String status = escapeHtml(String.valueOf(medication.getStatus()));
        return "<html><body style='font-family:Arial,sans-serif;'>"
                + "<h2 style='color:#c0392b;'>⚠️ Critical Medication Alert</h2>"
                + "<p>Dear " + cgName + ",</p>"
                + "<p>Your patient <strong>" + patientName
                + "</strong> has <strong>missed a critical medication dose</strong>.</p>"
                + "<table border='1' cellpadding='8' style='border-collapse:collapse;'>"
                + "<tr><td><b>Medication</b></td><td>" + drugName + "</td></tr>"
                + "<tr><td><b>Dosage</b></td><td>" + dosage + "</td></tr>"
                + "<tr><td><b>Scheduled Time</b></td><td>" + sched + "</td></tr>"
                + "<tr><td><b>Status</b></td><td style='color:red;'>" + status + "</td></tr>"
                + "</table>"
                + "<p>Please check on " + patientName + " immediately.</p>"
                + "<p style='color:#7f8c8d;font-size:12px;'>"
                + escapeHtml(AppConstants.NON_CLINICAL_DISCLAIMER) + "</p>"
                + "</body></html>";
    }

    private static String escapeHtml(String value) {
        if (value == null) return "";
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    /**
     * Returns a defensive copy of the escalation history list.
     *
     * @return list of escalation alert messages sent during this session
     */
    public List<String> getEscalationHistory() {
        return new ArrayList<>(escalationHistory);
    }

    /**
     * Immediately triggers a non-destructive test escalation alert using a synthetic
     * copy so the patient's real medication status is NEVER corrupted.
     */
    public void triggerTestAlert() {
        Medication source = patient.getMedications().stream()
                .filter(Medication::isCritical)
                .findFirst()
                .orElse(null);

        String testName = source != null ? source.getDrugName() + " (TEST)" : "Aspirin (TEST)";
        String testDose = source != null ? source.getDosage() : "81mg";
        String testFreq = source != null ? source.getFrequency() : "once daily";
        java.time.LocalTime testTime = source != null && source.getScheduledTime() != null
                ? source.getScheduledTime()
                : java.time.LocalTime.now().withSecond(0).withNano(0);

        Medication testMed = new Medication(testName, testDose, testFreq, testTime, true);
        testMed.setStatus(MedicationStatus.CRITICAL_MISSED);

        // Allow repeating the test alert without mutating real dose state
        String key = doseKey(testMed);
        escalatedDoses.remove(key);
        saveEscalationState();

        escalate(patient, testMed);
    }
}
