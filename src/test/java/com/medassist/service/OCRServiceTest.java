package com.medassist.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

import com.medassist.exception.OCRFailureException;
import com.medassist.model.Prescription;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Tests for OCRService safety rules:
 * - Zero fictional prescription generation
 * - Explicit failure on damaged/low-confidence labels
 * - Routing through MedicationValidator
 */
class OCRServiceTest {

    private OCRService ocrService;

    @TempDir
    Path tempDir;

    @Test
    void testExtractPrescriptionThrowsOnNonExistentFile() {
        ocrService = new OCRService();
        File nonExistent = tempDir.resolve("nonexistent.jpg").toFile();

        OCRFailureException ex = assertThrows(OCRFailureException.class,
                () -> ocrService.extractPrescription(nonExistent));
        assertThat(ex.getMessage()).contains("does not exist");
    }

    @Test
    void testExtractPrescriptionThrowsOnNullFile() {
        ocrService = new OCRService();

        OCRFailureException ex = assertThrows(OCRFailureException.class,
                () -> ocrService.extractPrescription(null));
        assertThat(ex.getMessage()).contains("does not exist");
    }

    @Test
    void testExtractPrescriptionThrowsOnEmptyImage() throws IOException {
        ocrService = new OCRService();
        // Create an empty/corrupt image file
        File emptyImage = tempDir.resolve("empty.jpg").toFile();
        Files.write(emptyImage.toPath(), new byte[0]);

        // Should fail either from image read or OCR processing
        assertThrows(OCRFailureException.class,
                () -> ocrService.extractPrescription(emptyImage));
    }

    @Test
    void testNoFictionalPrescriptionsGenerated() throws IOException {
        ocrService = new OCRService();
        // Create a text file that looks like an image but isn't
        File fakeImage = tempDir.resolve("fake.jpg").toFile();
        Files.write(fakeImage.toPath(), "not an image".getBytes());

        // Must fail explicitly - NO fictional prescriptions
        assertThrows(OCRFailureException.class,
                () -> ocrService.extractPrescription(fakeImage));
    }

    @Test
    void testLowConfidenceImageFails() throws IOException {
        ocrService = new OCRService();
        // Create a very small/corrupt image
        File lowQuality = tempDir.resolve("low.jpg").toFile();
        byte[] minimalJpeg = {(byte)0xFF, (byte)0xD8, (byte)0xFF, (byte)0xD9}; // minimal JPEG header
        Files.write(lowQuality.toPath(), minimalJpeg);

        // Should fail with low confidence or OCR failure
        assertThrows(OCRFailureException.class,
                () -> ocrService.extractPrescription(lowQuality));
    }

    @Test
    void testTornBlisterPackMetforPrefixFailsSafelyWithLasaWarning() {
        ocrService = new OCRService();
        OCRFailureException ex = assertThrows(OCRFailureException.class,
                () -> ocrService.parseAndValidateOcrText("Metfor... 500mg once daily", 0.85, "torn.png"));
        assertThat(ex.getMessage())
                .contains("Metformin")
                .contains("DAMAGED OR UNCERTAIN LABEL")
                .contains("LASA WARNING")
                .contains("Metoprolol");
    }

    @Test
    void testSmudgedBlisterPackAmlodpineFuzzyFailsSafelyWithSuggestion() {
        ocrService = new OCRService();
        OCRFailureException ex = assertThrows(OCRFailureException.class,
                () -> ocrService.parseAndValidateOcrText("Amlodpine 5mg once daily", 0.85, "smudged.png"));
        assertThat(ex.getMessage())
                .contains("Amlodipine")
                .contains("FUZZY")
                .contains("LASA WARNING");
    }

    @Test
    void testExactMatchIncludesLasaWarningOnPrescription() throws OCRFailureException {
        ocrService = new OCRService();
        Prescription rx = ocrService.parseAndValidateOcrText("Metformin 500mg twice daily", 0.85, "clear.png");
        assertEquals("Metformin", rx.getDrugName());
        assertThat(rx.getDosage()).contains("500mg").contains("LASA");
        assertThat(rx.getConfidence()).isGreaterThanOrEqualTo(0.75);
    }

    @Test
    void testUnverifiedGarbageLabelFailsSafely() {
        ocrService = new OCRService();
        OCRFailureException ex = assertThrows(OCRFailureException.class,
                () -> ocrService.parseAndValidateOcrText("Drug: Xqzptrmnv 50mg", 0.85, "garbage.png"));
        assertThat(ex.getMessage()).contains("UNVERIFIED/DAMAGED LABEL");
    }

    @Test
    void testBlankOcrTextFailsSafely() {
        ocrService = new OCRService();
        assertThrows(OCRFailureException.class,
                () -> ocrService.parseAndValidateOcrText("   \n  ", 0.85, "blank.png"));
    }
}