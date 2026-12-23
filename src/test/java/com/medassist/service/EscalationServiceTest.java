package com.medassist.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

import com.medassist.model.Caregiver;
import com.medassist.model.Language;
import com.medassist.model.Medication;
import com.medassist.model.MedicationStatus;
import com.medassist.model.Patient;
import com.medassist.util.FileStorageUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;

/**
 * Isolated tests for {@link EscalationService} persistent deduplication
 * and non-destructive test alerts.
 */
class EscalationServiceTest {

    @TempDir
    Path tempDir;
    private Patient patient;
    private EscalationService escalationService;

    @BeforeEach
    void setUp() {
        System.setProperty("medassist.test.data.dir", tempDir.toString());
        Caregiver cg = new Caregiver("Test Caregiver", "test@example.com", "1234567890", "Test");
        patient = new Patient("P-TEST", "Test Patient", Language.ENGLISH, cg);
        escalationService = new EscalationService(patient);
    }

    @AfterEach
    void tearDown() {
        escalationService.stopMonitoring();
        System.clearProperty("medassist.test.data.dir");
    }

    @Test
    void testEscalationDeduplicationInSession() {
        Medication med = new Medication("Aspirin", "75mg", "once daily", LocalTime.of(9, 0), true);
        med.setStatus(MedicationStatus.CRITICAL_MISSED);
        patient.addMedication(med);

        escalationService.escalate(patient, med);
        assertTrue(escalationService.isAlreadyEscalated(med));
        assertEquals(1, escalationService.getEscalationHistory().size());

        // Second escalate for same med+time must be deduplicated
        escalationService.escalate(patient, med);
        assertEquals(1, escalationService.getEscalationHistory().size());
    }

    @Test
    void testEscalationStatePersistenceAcrossRestart() {
        Medication med = new Medication("Aspirin", "75mg", "once daily", LocalTime.of(9, 0), true);
        med.setStatus(MedicationStatus.CRITICAL_MISSED);
        patient.addMedication(med);

        escalationService.escalate(patient, med);
        assertTrue(Files.exists(tempDir.resolve("escalation_state.json")));

        // Simulate application restart
        EscalationService restarted = new EscalationService(patient);
        try {
            assertTrue(restarted.isAlreadyEscalated(med));
            restarted.escalate(patient, med);
            assertEquals(0, restarted.getEscalationHistory().size());
        } finally {
            restarted.stopMonitoring();
        }
    }

    @Test
    void testTriggerTestAlertDoesNotMutateRealMedicationStatus() {
        Medication realMed = new Medication("Amlodipine", "5mg", "once daily", LocalTime.of(9, 0), true);
        realMed.setStatus(MedicationStatus.PENDING);
        patient.addMedication(realMed);

        escalationService.triggerTestAlert();
        assertEquals(MedicationStatus.PENDING, realMed.getStatus());
        assertThat(FileStorageUtil.readEscalationLog()).contains("(TEST)");
    }

    @Test
    void testStopMonitoring() {
        escalationService.startMonitoring();
        escalationService.stopMonitoring();
    }
}
