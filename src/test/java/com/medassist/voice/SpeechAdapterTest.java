package com.medassist.voice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

import com.medassist.voice.VoiceEngine;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Tests for SpeechAdapter cross-platform behavior and graceful degradation.
 */
class SpeechAdapterTest {

    @Test
    void testSpeechAdapterCreation() {
        VoiceEngine voiceEngine = new VoiceEngine();
        SpeechAdapter adapter = new SpeechAdapter(voiceEngine);
        
        // Should create without throwing
        assertNotNull(adapter);
        assertFalse(adapter.isListening());
    }

    @Test
    void testSpeechAdapterShutdown() {
        VoiceEngine voiceEngine = new VoiceEngine();
        SpeechAdapter adapter = new SpeechAdapter(voiceEngine);
        
        // Should shutdown without throwing
        adapter.shutdown();
    }

    @Test
    void testStartListeningInHeadlessReturnsEmptyResult() throws InterruptedException {
        String previous = System.getProperty("java.awt.headless");
        System.setProperty("java.awt.headless", "true");
        try {
            VoiceEngine voiceEngine = new VoiceEngine();
            SpeechAdapter adapter = new SpeechAdapter(voiceEngine);

            CountDownLatch latch = new CountDownLatch(1);
            String[] resultHolder = {null};
            String[] errorHolder = {null};

            Consumer<String> onResult = s -> {
                resultHolder[0] = s;
                latch.countDown();
            };
            Consumer<String> onError = s -> {
                errorHolder[0] = s;
                latch.countDown();
            };

            adapter.startListening(onResult, onError);

            boolean completed = latch.await(5, TimeUnit.SECONDS);
            assertTrue(completed, "Callback should be invoked in headless mode");
            assertEquals("", resultHolder[0]);
            assertNotNull(errorHolder[0]);
            assertTrue(errorHolder[0].contains("headless") || errorHolder[0].contains("unavailable"));

            adapter.shutdown();
        } finally {
            if (previous == null) {
                System.clearProperty("java.awt.headless");
            } else {
                System.setProperty("java.awt.headless", previous);
            }
        }
    }
}