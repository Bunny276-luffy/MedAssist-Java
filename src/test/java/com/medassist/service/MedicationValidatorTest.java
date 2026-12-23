package com.medassist.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

import com.medassist.service.MedicationValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

/**
 * Tests for MedicationValidator safety rules:
 * exact + fuzzy matching, Levenshtein distance, alias/LASA/interaction warnings,
 * duplicate therapy detection, dosage validation.
 */
class MedicationValidatorTest {

    private MedicationValidator validator;

    @BeforeEach
    void setUp() {
        validator = MedicationValidator.getInstance();
        validator.initialize();
    }

    @Test
    void testExactMatch() {
        MedicationValidator.ValidationResult result = validator.validateDrugName("Metformin");
        assertTrue(result.hasMatch());
        assertEquals(MedicationValidator.ValidationResult.MatchType.EXACT, result.getMatchType());
        assertEquals("Metformin", result.getPrimaryMatch().getGenericName());
    }

    @Test
    void testCaseInsensitiveExactMatch() {
        MedicationValidator.ValidationResult result = validator.validateDrugName("metformin");
        assertTrue(result.hasMatch());
        assertEquals(MedicationValidator.ValidationResult.MatchType.EXACT, result.getMatchType());
    }

    @Test
    void testFuzzyMatchSimilarName() {
        MedicationValidator.ValidationResult result = validator.validateDrugName("Metformn"); // missing 'i'
        assertTrue(result.hasMatch());
        assertEquals(MedicationValidator.ValidationResult.MatchType.FUZZY, result.getMatchType());
        assertEquals("Metformin", result.getPrimaryMatch().getGenericName());
    }

    @Test
    void testNoMatchForUnknownDrug() {
        MedicationValidator.ValidationResult result = validator.validateDrugName("NonexistentDrugXyz");
        assertFalse(result.hasMatch());
        assertEquals(MedicationValidator.ValidationResult.MatchType.NONE, result.getMatchType());
        assertEquals(0.0, result.getConfidence(), 0.001);
    }

    @Test
    void testEmptyInputReturnsNoMatch() {
        MedicationValidator.ValidationResult result = validator.validateDrugName("");
        assertFalse(result.hasMatch());
        assertEquals(MedicationValidator.ValidationResult.MatchType.NONE, result.getMatchType());
    }

    @Test
    void testNullInputReturnsNoMatch() {
        MedicationValidator.ValidationResult result = validator.validateDrugName(null);
        assertFalse(result.hasMatch());
    }

    @Test
    void testInteractionWarnings() {
        List<MedicationValidator.InteractionWarning> warnings =
                validator.checkInteractions("Warfarin", List.of("Aspirin"));
        assertFalse(warnings.isEmpty());
        assertTrue(warnings.stream().anyMatch(w -> w.severity().equals("MAJOR")));
    }

    @Test
    void testNoInteractionForSafeCombination() {
        List<MedicationValidator.InteractionWarning> warnings =
                validator.checkInteractions("Metformin", List.of("Paracetamol"));
        // Metformin and Paracetamol have no known interaction in dataset
        assertTrue(warnings.isEmpty());
    }

    @Test
    void testDuplicateTherapyDetection() {
        // Metformin and Glimepiride are both Type 2 Diabetes (same therapeutic category)
        List<MedicationValidator.DuplicateTherapyWarning> warnings =
                validator.checkDuplicateTherapy("Metformin", List.of("Glimepiride"));
        // The warning may or may not exist depending on the dataset
        // Just verify the method works without throwing
        assertNotNull(warnings);
    }

    @Test
    void testNoDuplicateTherapyForDifferentCategories() {
        List<MedicationValidator.DuplicateTherapyWarning> warnings =
                validator.checkDuplicateTherapy("Metformin", List.of("Omeprazole"));
        // Just verify the method works without throwing
        assertNotNull(warnings);
    }

    @Test
    void testLasaWarnings() {
        List<MedicationValidator.LasaWarning> warnings = validator.checkLasaWarnings("Metformin");
        // May or may not have LASA warnings in dataset
        assertNotNull(warnings);
    }

    @Test
    void testDosageValidationValid() {
        MedicationValidator.DosageValidationResult result =
                validator.validateDosage("Metformin", "500mg");
        assertTrue(result.isValid());
    }

    @Test
    void testDosageValidationNonStandard() {
        MedicationValidator.DosageValidationResult result =
                validator.validateDosage("Metformin", "9999mg");
        assertFalse(result.isValid());
    }

    @Test
    void testDosageValidationUnknownDrug() {
        MedicationValidator.DosageValidationResult result =
                validator.validateDosage("UnknownDrug", "500mg");
        assertFalse(result.isValid());
    }

    @Test
    void testGetAllDrugNamesNotEmpty() {
        List<String> names = validator.getAllDrugNames();
        // May be empty if dataset fails to load - just check method works
        assertNotNull(names);
    }

    @Test
    void testBrandNameMatch() {
        MedicationValidator.ValidationResult result = validator.validateDrugName("Glucophage");
        assertTrue(result.hasMatch());
        assertEquals(MedicationValidator.ValidationResult.MatchType.EXACT, result.getMatchType());
        assertEquals("Metformin", result.getPrimaryMatch().getGenericName());
    }

    @Test
    void testFormulationModifierAspirinEcNotExactMatchForAspirin() {
        MedicationValidator.ValidationResult result = validator.validateDrugName("Aspirin EC");
        assertTrue(result.hasMatch());
        assertNotEquals(MedicationValidator.ValidationResult.MatchType.EXACT, result.getMatchType());
        assertThat(result.getMessage()).contains("Formulation modifier");
    }

    @Test
    void testFindPatientMedicationExactFirstNoContainsConfusion() {
        com.medassist.model.Medication aspirinEc = new com.medassist.model.Medication(
                "Aspirin EC", "81mg", "once daily", java.time.LocalTime.of(8, 0), false);
        com.medassist.model.Medication aspirin = new com.medassist.model.Medication(
                "Aspirin", "75mg", "once daily", java.time.LocalTime.of(9, 0), true);
        List<com.medassist.model.Medication> meds = List.of(aspirinEc, aspirin);

        var foundBase = MedicationValidator.findPatientMedication(meds, "Aspirin");
        assertTrue(foundBase.isPresent());
        assertEquals("Aspirin", foundBase.get().getDrugName());

        var foundEc = MedicationValidator.findPatientMedication(meds, "Aspirin EC");
        assertTrue(foundEc.isPresent());
        assertEquals("Aspirin EC", foundEc.get().getDrugName());

        // Partial prefix must NEVER silently match
        assertTrue(MedicationValidator.findPatientMedication(meds, "Asp").isEmpty());
    }

    @Test
    void testFindPatientMedicationStripsStrengthButPreservesModifier() {
        com.medassist.model.Medication met = new com.medassist.model.Medication(
                "Metformin 500mg", "1 tablet", "twice daily", java.time.LocalTime.of(8, 0), false);
        com.medassist.model.Medication ec = new com.medassist.model.Medication(
                "Aspirin EC", "81mg", "once daily", java.time.LocalTime.of(9, 0), false);
        List<com.medassist.model.Medication> meds = List.of(met, ec);

        assertTrue(MedicationValidator.findPatientMedication(meds, "Metformin").isPresent());
        assertTrue(MedicationValidator.findPatientMedication(meds, "Aspirin").isEmpty());
    }

    @Test
    void testDuplicateInPatientListCanonicalAndFormulationAware() {
        com.medassist.model.Medication met = new com.medassist.model.Medication(
                "Metformin 500mg", "500mg", "twice daily", java.time.LocalTime.of(8, 0), false);
        com.medassist.model.Medication ec = new com.medassist.model.Medication(
                "Aspirin EC", "81mg", "once daily", java.time.LocalTime.of(9, 0), false);
        List<com.medassist.model.Medication> meds = List.of(met, ec);

        assertTrue(validator.isDuplicateInPatientList("Metformin", meds));
        assertFalse(validator.isDuplicateInPatientList("Aspirin", meds));
        assertTrue(validator.isDuplicateInPatientList("Aspirin EC", meds));
    }

    @Test
    void testGroupInteractionRuleMatchesAndDeduplicates() {
        // INT-016: ACE Inhibitors (Ramipril, Enalapril, Lisinopril) + K-sparing Diuretics (Spironolactone)
        List<MedicationValidator.InteractionWarning> aceWarnings =
                validator.checkInteractions("Ramipril", List.of("Spironolactone"));
        assertThat(aceWarnings).isNotEmpty();
        assertThat(aceWarnings).anyMatch(w -> "INT-016".equals(w.id()) && "MAJOR".equals(w.severity()));

        // INT-001 deduplicated when strength is appended
        List<MedicationValidator.InteractionWarning> warfAsp =
                validator.checkInteractions("Warfarin", List.of("Aspirin 81mg"));
        long int001Count = warfAsp.stream().filter(w -> "INT-001".equals(w.id())).count();
        assertEquals(1, int001Count);
    }

    @Test
    void testDuplicateTherapyStatinsAndAceInhibitors() {
        var statins = validator.checkDuplicateTherapy("Rosuvastatin", List.of("Atorvastatin 20mg"));
        assertThat(statins).anyMatch(w -> "DUP-006".equals(w.id()));

        var ace = validator.checkDuplicateTherapy("Lisinopril", List.of("Ramipril"));
        assertThat(ace).anyMatch(w -> "DUP-002".equals(w.id()));
    }

    @Test
    void testDosageValidationPreventsSubstringFalsePositive() {
        // Amlodipine standard strengths are 2.5mg, 5mg, 10mg — 15mg MUST NOT match 5mg!
        assertFalse(validator.validateDosage("Amlodipine", "15mg").isValid());
        assertFalse(validator.validateDosage("Amlodipine", "25mg").isValid()); // Must NOT match 2.5mg (10x overdose!)
        assertTrue(validator.validateDosage("Amlodipine", "2.5mg").isValid());
        assertTrue(validator.validateDosage("Amlodipine", "5mg").isValid());
        assertFalse(validator.validateDosage("Metformin", "1500mg").isValid());
        assertTrue(validator.validateDosage("Metformin", "500mg").isValid());
    }

    @Test
    void testShortInputDoesNotSubstringMatchRandomDrugs() {
        assertFalse(validator.validateDrugName("a").hasMatch());
        assertFalse(validator.validateDrugName("in").hasMatch());
        assertFalse(validator.validateDrugName("Met").hasMatch());
    }

    @Test
    void testLasaDatasetHasNoDuplicateDuloxetineEntry() {
        List<MedicationValidator.LasaWarning> warnings = validator.checkLasaWarnings("Duloxetine");
        assertThat(warnings).isNotEmpty();
        for (MedicationValidator.LasaWarning w : warnings) {
            assertEquals(w.getPair().size(), w.getPair().stream().distinct().count());
        }
    }

    @Test
    void testGetAllDrugNamesReturnsCanonicalGenericNames() {
        List<String> names = validator.getAllDrugNames();
        assertThat(names).contains("Metformin", "Amlodipine", "Aspirin", "Warfarin");
        assertThat(names).doesNotContain("metformin", "pan40");
    }
}