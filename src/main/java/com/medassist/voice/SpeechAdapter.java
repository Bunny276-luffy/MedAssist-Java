package com.medassist.voice;

import java.util.function.Consumer;

/**
 * Cross-platform speech recognition adapter with graceful degradation.
 * 
 * <p>Provides a unified API for speech recognition across platforms:
 * <ul>
 *   <li>Windows: Uses {@link WindowsSpeechRecognizer} via PowerShell</li>
 *   <li>Linux/macOS: Falls back to simulated input (headless/test mode)</li>
 *   <li>Headless CI: Returns immediately with empty result</li>
 * </ul>
 * 
 * <p>The adapter ensures consistent behavior regardless of platform:
 * <ul>
 *   <li>Always returns via callback (never blocks)</li>
 *   <li>Provides spoken read-back of recognized text on Windows</li>
 *   <li>Gracefully degrades when speech recognition is unavailable</li>
 * </ul>
 */
public class SpeechAdapter {

    private final WindowsSpeechRecognizer windowsRecognizer;
    private final VoiceEngine voiceEngine;
    private final boolean isWindows;
    private final boolean isHeadless;

    /**
     * Creates a new SpeechAdapter with automatic platform detection.
     * 
     * @param voiceEngine the voice engine for spoken read-back
     */
    public SpeechAdapter(VoiceEngine voiceEngine) {
        this.voiceEngine = voiceEngine;
        this.windowsRecognizer = new WindowsSpeechRecognizer();
        this.isWindows = System.getProperty("os.name").toLowerCase().contains("windows");
        this.isHeadless = isHeadlessEnvironment();
    }

    /**
     * Starts listening for speech input.
     * 
     * <p>On Windows: Uses Windows Speech Recognition via PowerShell.
     * On other platforms or headless: Immediately invokes onResult with empty string
     * and onError with a descriptive message.</p>
     * 
     * @param onResult callback receiving the transcribed text (never null)
     * @param onError  callback receiving an error description
     */
    public void startListening(Consumer<String> onResult, Consumer<String> onError) {
        startListening(com.medassist.model.Language.ENGLISH, onResult, onError);
    }

    /**
     * Starts listening for speech input with spoken read-back in the specified language.
     *
     * @param language language for spoken read-back confirmation
     * @param onResult callback receiving the transcribed text (never null)
     * @param onError  callback receiving an error description
     */
    public void startListening(com.medassist.model.Language language,
                               Consumer<String> onResult,
                               Consumer<String> onError) {
        com.medassist.model.Language effectiveLang =
                language != null ? language : com.medassist.model.Language.ENGLISH;

        if (isHeadless) {
            // Headless environment - immediate fallback
            onError.accept("Speech recognition unavailable in headless environment. Please type your command.");
            onResult.accept("");
            return;
        }

        if (isWindows) {
            // Use Windows Speech Recognition
            windowsRecognizer.startListening(
                transcribed -> {
                    if (transcribed != null && !transcribed.isBlank()) {
                        // Spoken read-back of recognized text in patient's selected language
                        voiceEngine.speak("I heard: " + transcribed.split("\n")[0].trim(), effectiveLang);
                    }
                    onResult.accept(transcribed != null ? transcribed : "");
                },
                error -> onError.accept(error)
            );
        } else {
            // Non-Windows platform - graceful degradation
            String msg = "Speech recognition is only available on Windows. " +
                "Please type your command in the input field.";
            onError.accept(msg);
            onResult.accept("");
        }
    }

    /**
     * Stops any in-progress recognition.
     */
    public void stopListening() {
        if (windowsRecognizer != null) {
            windowsRecognizer.stopListening();
        }
    }

    /**
     * Checks if a recognition session is currently active.
     * 
     * @return true if listening, false otherwise
     */
    public boolean isListening() {
        return windowsRecognizer != null && windowsRecognizer.isListening();
    }

    /**
     * Shuts down internal resources.
     */
    public void shutdown() {
        if (windowsRecognizer != null) {
            windowsRecognizer.shutdown();
        }
    }

    /**
     * Detects if we're running in a headless environment (CI, server, etc.).
     */
    private boolean isHeadlessEnvironment() {
        // Check for common headless indicators
        String display = System.getenv("DISPLAY");
        String xdgSession = System.getenv("XDG_SESSION_TYPE");
        boolean noGraphics = Boolean.getBoolean("java.awt.headless");
        
        // Also check for CI environment variables
        boolean isCI = System.getenv("CI") != null 
            || System.getenv("GITHUB_ACTIONS") != null
            || System.getenv("GITLAB_CI") != null
            || System.getenv("JENKINS_URL") != null;
        
        return noGraphics || (display == null && !isWindows) || isCI;
    }
}