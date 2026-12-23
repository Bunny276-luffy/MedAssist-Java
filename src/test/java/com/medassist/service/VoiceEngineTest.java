package com.medassist.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

import com.medassist.util.AppConstants;
import com.medassist.voice.VoiceEngine;
import org.junit.jupiter.api.Test;

import java.util.Map;

/**
 * Tests for VoiceEngine natural-language parsing and command extraction.
 */
class VoiceEngineTest {

    private VoiceEngine voiceEngine;

    @Test
    void testParseCommandAdd() {
        voiceEngine = new VoiceEngine();
        assertEquals(AppConstants.CMD_ADD, voiceEngine.parseCommand("add Aspirin 100mg at 9am"));
        assertEquals(AppConstants.CMD_ADD, voiceEngine.parseCommand("ADD METFORMIN"));
        assertEquals(AppConstants.CMD_ADD, voiceEngine.parseCommand("Add my medication"));
    }

    @Test
    void testParseCommandSchedule() {
        voiceEngine = new VoiceEngine();
        assertEquals(AppConstants.CMD_SCHEDULE, voiceEngine.parseCommand("schedule Atorvastatin at 9pm"));
        assertEquals(AppConstants.CMD_SCHEDULE, voiceEngine.parseCommand("remind me to take Metformin"));
    }

    @Test
    void testParseCommandTaken() {
        voiceEngine = new VoiceEngine();
        assertEquals(AppConstants.CMD_TAKEN, voiceEngine.parseCommand("mark Metformin as taken"));
        assertEquals(AppConstants.CMD_TAKEN, voiceEngine.parseCommand("I took my Aspirin"));
        assertEquals(AppConstants.CMD_TAKEN, voiceEngine.parseCommand("taken Amlodipine"));
    }

    @Test
    void testParseCommandMissed() {
        voiceEngine = new VoiceEngine();
        assertEquals(AppConstants.CMD_MISSED, voiceEngine.parseCommand("I missed my Aspirin dose"));
        assertEquals(AppConstants.CMD_MISSED, voiceEngine.parseCommand("missed Metformin"));
    }

    @Test
    void testParseCommandScan() {
        voiceEngine = new VoiceEngine();
        assertEquals(AppConstants.CMD_SCAN, voiceEngine.parseCommand("scan prescription"));
        assertEquals(AppConstants.CMD_SCAN, voiceEngine.parseCommand("SCAN RX"));
    }

    @Test
    void testParseCommandUnknown() {
        voiceEngine = new VoiceEngine();
        assertEquals(AppConstants.CMD_UNKNOWN, voiceEngine.parseCommand("random gibberish"));
        assertEquals(AppConstants.CMD_UNKNOWN, voiceEngine.parseCommand(""));
        assertEquals(AppConstants.CMD_UNKNOWN, voiceEngine.parseCommand(null));
    }

    @Test
    void testExtractMedicationDetailsAdd() {
        voiceEngine = new VoiceEngine();
        Map<String, String> details = voiceEngine.extractMedicationDetails("add Aspirin 100mg at 9am once daily");
        assertEquals("Aspirin", details.get("drugName"));
        assertEquals("100mg", details.get("dosage"));
        assertEquals("09:00", details.get("time"));
        assertEquals("once daily", details.get("frequency"));
    }

    @Test
    void testExtractMedicationDetailsTaken() {
        voiceEngine = new VoiceEngine();
        Map<String, String> details = voiceEngine.extractMedicationDetails("mark Metformin as taken");
        assertEquals("Metformin", details.get("drugName"));
    }

    @Test
    void testExtractMedicationDetailsMissed() {
        voiceEngine = new VoiceEngine();
        Map<String, String> details = voiceEngine.extractMedicationDetails("I missed my Amlodipine dose");
        assertEquals("Amlodipine", details.get("drugName"));
    }

    @Test
    void testExtractMedicationDetailsSchedule() {
        voiceEngine = new VoiceEngine();
        Map<String, String> details = voiceEngine.extractMedicationDetails("schedule Atorvastatin 20mg at 9pm twice daily");
        assertEquals("Atorvastatin", details.get("drugName"));
        assertEquals("20mg", details.get("dosage"));
        assertEquals("21:00", details.get("time"));
        assertEquals("twice daily", details.get("frequency"));
    }

    @Test
    void testSpeakDoesNotThrow() {
        voiceEngine = new VoiceEngine();
        // Just verify it doesn't throw
        voiceEngine.speak("Test message", com.medassist.model.Language.ENGLISH);
    }

    @Test
    void testParseCommandUsesWordBoundaries() {
        voiceEngine = new VoiceEngine();
        assertEquals(AppConstants.CMD_UNKNOWN, voiceEngine.parseCommand("check my address"));
        assertEquals(AppConstants.CMD_UNKNOWN, voiceEngine.parseCommand("that was a mistake"));
        assertEquals(AppConstants.CMD_UNKNOWN, voiceEngine.parseCommand("dismiss the banner"));
    }

    @Test
    void testExtractMedicationDetailsRejectsInvalidTime() {
        voiceEngine = new VoiceEngine();
        Map<String, String> details = voiceEngine.extractMedicationDetails("add Aspirin 100mg at 25:99");
        assertNull(details.get("time"));
    }
}