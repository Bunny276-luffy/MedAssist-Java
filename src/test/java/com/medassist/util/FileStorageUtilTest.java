package com.medassist.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.medassist.model.Caregiver;
import com.medassist.model.Language;
import com.medassist.model.Medication;
import com.medassist.model.MedicationStatus;
import com.medassist.model.Patient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;

/**
 * Tests for FileStorageUtil atomic JSON persistence:
 * - patient_data.json preserving dose statuses across restarts
 * - Atomic write guarantee
 */
class FileStorageUtilTest {

    @TempDir
    Path tempDir;
    private Path testDataDir;

    @BeforeEach
    void setUp() throws IOException {
        // Create test data directory
        testDataDir = tempDir.resolve("MedAssist").resolve("data");
        Files.createDirectories(testDataDir);
        
        // Override AppConstants via system property for FileStorageUtil test override
        System.setProperty("medassist.test.data.dir", testDataDir.toString());
    }

    @AfterEach
    void tearDown() {
        System.clearProperty("medassist.test.data.dir");
    }

    @Test
    void testSaveAndLoadPatientPreservesDoseStatuses() throws Exception {
        Caregiver cg = new Caregiver("Test CG", "cg@test.com", "123", "Test");
        Patient patient = new Patient("P-1", "Test Patient", Language.ENGLISH, cg);
        
        Medication med1 = new Medication("Metformin", "500mg", "twice daily", LocalTime.of(8, 0), false);
        med1.setStatus(MedicationStatus.TAKEN);
        
        Medication med2 = new Medication("Aspirin", "81mg", "once daily", LocalTime.of(9, 0), true);
        med2.setStatus(MedicationStatus.MISSED);
        
        patient.addMedication(med1);
        patient.addMedication(med2);
        
        FileStorageUtil.savePatient(patient);
        
        // Load back and verify statuses are preserved (NOT reset to PENDING)
        Patient loaded = FileStorageUtil.loadPatient();
        assertNotNull(loaded);
        assertEquals(2, loaded.getMedications().size());
        
        // Find medications and verify statuses preserved
        Medication loadedMetformin = null;
        Medication loadedAspirin = null;
        for (Medication m : loaded.getMedications()) {
            if (m.getDrugName().equalsIgnoreCase("Metformin")) loadedMetformin = m;
            if (m.getDrugName().equalsIgnoreCase("Aspirin")) loadedAspirin = m;
        }
        
        assertNotNull(loadedMetformin);
        assertNotNull(loadedAspirin);
        // Status should be preserved across restart (not reset to PENDING)
        assertEquals(MedicationStatus.TAKEN, loadedMetformin.getStatus());
        assertEquals(MedicationStatus.MISSED, loadedAspirin.getStatus());
    }

    @Test
    void testSaveCreatesAtomicFile() throws Exception {
        Caregiver cg = new Caregiver("Test CG", "cg@test.com", "123", "Test");
        Patient patient = new Patient("P-2", "Test Patient", Language.ENGLISH, cg);
        patient.addMedication(new Medication("TestDrug", "10mg", "once daily", LocalTime.of(8, 0), false));
        
        FileStorageUtil.savePatient(patient);
        
        Path jsonPath = testDataDir.resolve("patient_data.json");
        assertTrue(Files.exists(jsonPath), "patient_data.json should exist at " + jsonPath);
        
        // Verify no temp file left behind
        Path tempPath = testDataDir.resolve("patient_data.json.tmp");
        assertFalse(Files.exists(tempPath), "No .tmp file should remain after atomic write");
    }

    @Test
    void testLoadPatientReturnsNullWhenNoFile() throws IOException {
        // Ensure no patient file exists
        Path jsonPath = testDataDir.resolve("patient_data.json");
        if (Files.exists(jsonPath)) {
            Files.delete(jsonPath);
        }
        
        Patient loaded = FileStorageUtil.loadPatient();
        assertNull(loaded);
    }

    @Test
    void testPatientDataIsValidJson() throws IOException {
        Caregiver cg = new Caregiver("Test CG", "cg@test.com", "123", "Test");
        Patient patient = new Patient("P-3", "Test Patient", Language.ENGLISH, cg);
        patient.addMedication(new Medication("TestDrug", "10mg", "once daily", LocalTime.of(8, 0), false));
        
        FileStorageUtil.savePatient(patient);
        
        Path jsonPath = testDataDir.resolve("patient_data.json");
        String content = Files.readString(jsonPath);
        
        // Verify it's valid JSON
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.readTree(content);
        
        // Verify key fields present
        assertThat(content).contains("patientId");
        assertThat(content).contains("Test Patient");
        assertThat(content).contains("TestDrug");
    }

    @Test
    void testDoseStatusPreservedAcrossMultipleRestarts() throws Exception {
        Caregiver cg = new Caregiver("Test CG", "cg@test.com", "123", "Test");
        Patient patient = new Patient("P-4", "Test Patient", Language.ENGLISH, cg);
        
        Medication med = new Medication("CriticalDrug", "5mg", "once daily", LocalTime.of(21, 0), true);
        med.setStatus(MedicationStatus.CRITICAL_MISSED);
        patient.addMedication(med);
        
        FileStorageUtil.savePatient(patient);
        
        // Simulate restart - load patient
        Patient loaded1 = FileStorageUtil.loadPatient();
        assertNotNull(loaded1);
        assertEquals(MedicationStatus.CRITICAL_MISSED, 
                loaded1.getMedications().get(0).getStatus());
        
        // Simulate another restart
        Patient loaded2 = FileStorageUtil.loadPatient();
        assertNotNull(loaded2);
        assertEquals(MedicationStatus.CRITICAL_MISSED, 
                loaded2.getMedications().get(0).getStatus());
    }

    @Test
    void testCorruptJsonIsBackedUpAndThrowsInsteadOfReturningNull() throws Exception {
        Path jsonPath = testDataDir.resolve("patient_data.json");
        Files.writeString(jsonPath, "{ this is corrupt json");

        assertThrows(IOException.class, FileStorageUtil::loadPatient);

        boolean backupCreated = Files.list(testDataDir)
                .anyMatch(p -> p.getFileName().toString().startsWith("patient_data.json.corrupt."));
        assertTrue(backupCreated, "Corrupt patient_data.json must be backed up before failing");
    }

    @Test
    void testLegacySerFileIsNotDeserialized() throws Exception {
        Path serPath = testDataDir.resolve("patient_data.ser");
        Files.write(serPath, new byte[]{(byte) 0xAC, (byte) 0xED, 0x00, 0x05});

        Patient loaded = FileStorageUtil.loadPatient();
        assertNull(loaded, "Legacy .ser must never be deserialized via ObjectInputStream");
    }

    @Test
    void testDoseAndEscalationLogsRespectTestDataDir() throws IOException {
        FileStorageUtil.saveEscalationLog("Test alert message");
        assertThat(FileStorageUtil.readEscalationLog()).contains("Test alert message");
        assertTrue(Files.exists(testDataDir.resolve("escalation_log.txt")));

        com.medassist.model.DoseLog dose = new com.medassist.model.DoseLog(
                "Metformin", LocalTime.of(8, 0), LocalTime.of(8, 5), MedicationStatus.TAKEN);
        FileStorageUtil.saveDoseLog(dose);
        assertTrue(Files.exists(testDataDir.resolve("dose_log.txt")));
    }
}