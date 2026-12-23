package com.medassist.service;

import com.medassist.exception.OCRFailureException;
import com.medassist.model.Prescription;
import com.medassist.util.AppConstants;
import com.medassist.util.RegexParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import javax.imageio.ImageIO;

/**
 * Service responsible for extracting prescription data from images using OCR.
 *
 * <p>{@code OCRService} wraps the Tess4J library (a Java wrapper for Tesseract OCR)
 * to perform optical character recognition on a given image file. The raw OCR text
 * is passed to {@link RegexParser} to extract structured prescription fields, and
 * extracted medication names are validated against the offline {@link MedicationValidator}
 * reference dataset.</p>
 *
 * <p><b>Zero Fabricated Prescriptions:</b> If Tess4J is unavailable, the image is
 * unreadable, or OCR text is torn/smudged/ambiguous (e.g., {@code "Metfor..."} or
 * {@code "Amlodpine"}), the service fails explicitly with {@link OCRFailureException}
 * carrying the high-visibility damaged-label / look-alike-sound-alike (LASA) warning
 * and manual-entry guidance. NO fictional prescriptions are ever generated.</p>
 *
 * @author MedAssist Team
 * @version 3.0
 * @see RegexParser
 * @see MedicationValidator
 * @see OCRFailureException
 */
public class OCRService {

    private static final Logger log = LoggerFactory.getLogger(OCRService.class);

    /** Minimum OCR confidence threshold for accepting results without failing safe. */
    private static final double MIN_CONFIDENCE_THRESHOLD = AppConstants.OCR_CONFIDENCE_THRESHOLD;

    /**
     * Constructs a new {@code OCRService} instance.
     */
    public OCRService() {
        // No-arg constructor
    }

    /**
     * Reads a prescription image and extracts drug name, dosage, frequency, and duration.
     *
     * @param imageFile the prescription image file to process; must not be {@code null}
     * @return a {@link Prescription} object populated with validated extracted fields
     * @throws OCRFailureException if the image cannot be read, OCR fails, text is damaged/ambiguous,
     *                             or confidence is below threshold
     */
    public Prescription extractPrescription(File imageFile) throws OCRFailureException {
        if (imageFile == null || !imageFile.exists() || !imageFile.isFile()) {
            throw new OCRFailureException("Image file does not exist: "
                    + (imageFile != null ? imageFile.getAbsolutePath() : "null"));
        }

        if (imageFile.length() == 0) {
            throw new OCRFailureException("Image file is empty (0 bytes): " + imageFile.getName()
                    + ". Please select a valid prescription image or enter medication details manually.");
        }

        String ocrText;
        double confidence;

        try {
            ocrText = performOCR(imageFile);
            confidence = 0.85; // Base confidence when OCR engine returns text
        } catch (OCRFailureException e) {
            throw e;
        } catch (Exception e) {
            log.error("Tess4J OCR failed for file: {}", imageFile.getName(), e);
            throw new OCRFailureException(
                    "OCR processing failed. Tesseract may not be installed or configured correctly. "
                            + "Please ensure Tesseract OCR is installed and 'tessdata' folder is present "
                            + "(current path: " + AppConstants.TESSDATA_PATH + "). "
                            + "Alternatively, you can enter the medication details manually.",
                    e
            );
        }

        return parseAndValidateOcrText(ocrText, confidence, imageFile.getName());
    }

    /**
     * Parses raw OCR text and validates it against the offline reference dataset.
     * Exposed as package-private/public helper so damaged-label and LASA handling
     * can be rigorously unit-tested without native Tesseract binaries.
     *
     * @param ocrText    raw text returned by OCR
     * @param confidence base OCR confidence (0.0–1.0)
     * @param sourceName image filename for diagnostics
     * @return validated {@link Prescription} (only for exact, high-confidence matches)
     * @throws OCRFailureException for empty, torn, smudged, unverified, fuzzy, prefix,
     *                             substring, or low-confidence labels
     */
    public Prescription parseAndValidateOcrText(String ocrText, double confidence, String sourceName)
            throws OCRFailureException {
        if (ocrText == null || ocrText.isBlank()) {
            throw new OCRFailureException("OCR returned empty text for file: " + sourceName
                    + ". The image may be unclear, blank, or unsupported format. "
                    + "Please try a clearer image or enter medication details manually.");
        }

        log.info("Raw OCR text for {}:\n{}", sourceName, ocrText);

        Map<String, String> parsed = RegexParser.parsePrescription(ocrText);

        if (parsed.isEmpty()) {
            throw new OCRFailureException("Could not extract any medication information from the image. "
                    + "The image may be damaged, blurry, or contain unsupported text. "
                    + "Please try a clearer photo of the prescription or enter details manually.");
        }

        String drugName = parsed.getOrDefault("drugName", "").trim();
        if (drugName.isEmpty() || drugName.equalsIgnoreCase("Unidentified")) {
            throw new OCRFailureException("Could not identify a medication name in the scanned image. "
                    + "Please ensure the prescription is clearly visible and try again, "
                    + "or enter the medication details manually using the 'Add Medication' button.");
        }

        // Detect obvious torn/truncated blister-pack markers (e.g., "Metfor...", "Amlod-??")
        boolean looksTruncated = ocrText.contains("...")
                || ocrText.contains("…")
                || drugName.endsWith(".")
                || drugName.contains("?")
                || drugName.contains("*");

        MedicationValidator validator = MedicationValidator.getInstance();
        MedicationValidator.ValidationResult validation = validator.validateDrugName(drugName);

        String dosage = parsed.getOrDefault("dosage", "—");
        String frequency = parsed.getOrDefault("frequency", "—");
        String duration = parsed.getOrDefault("duration", "—");

        Prescription prescription = new Prescription(drugName, dosage, frequency, duration, confidence);

        StringBuilder warningDetails = new StringBuilder();

        if (!validation.hasMatch()) {
            confidence = Math.min(confidence, 0.40);
            warningDetails.append("UNVERIFIED/DAMAGED LABEL: \"").append(drugName)
                    .append("\" was not found in the offline medication database. ")
                    .append(validation.getMessage());
        } else if (validation.getMatchType() != MedicationValidator.ValidationResult.MatchType.EXACT
                || looksTruncated) {
            String matchedName = validation.getPrimaryMatch().getGenericName();
            confidence = Math.min(confidence, looksTruncated ? 0.55 : 0.70);
            warningDetails.append("DAMAGED OR UNCERTAIN LABEL: Read \"").append(drugName)
                    .append("\" (match type: ").append(validation.getMatchType())
                    .append("). Did you mean \"").append(matchedName).append("\"?");

            // Include alternative matches (e.g., Metformin vs Metoprolol)
            if (validation.getAlternativeMatches().size() > 1) {
                String alts = validation.getAlternativeMatches().stream()
                        .map(MedicationValidator.DrugReference::getGenericName)
                        .collect(Collectors.joining(", "));
                warningDetails.append(" Possible matches: ").append(alts).append(".");
            }

            // Include LASA warnings prominently
            List<MedicationValidator.LasaWarning> lasa = validator.checkLasaWarnings(matchedName);
            if (!lasa.isEmpty()) {
                warningDetails.append(" LASA WARNING: ").append(formatLasaWarnings(matchedName, lasa));
            }
            prescription.setDosage(dosage + " [⚠ Did you mean: " + matchedName + "?]");
        } else {
            // Exact match — still attach dosage and LASA warnings (NEVER skip LASA on exact match!)
            String canonicalName = validation.getPrimaryMatch().getGenericName();
            MedicationValidator.DosageValidationResult dosageVal = validator.validateDosage(
                    canonicalName,
                    parsed.getOrDefault("dosage", ""));
            StringBuilder dosageNotes = new StringBuilder(dosage);
            if (!dosageVal.isValid() && !dosage.equals("—")) {
                dosageNotes.append(" [⚠ ").append(dosageVal.message()).append("]");
            }
            List<MedicationValidator.LasaWarning> lasa = validator.checkLasaWarnings(canonicalName);
            if (!lasa.isEmpty()) {
                dosageNotes.append(" [⚠ LASA: ")
                        .append(formatLasaCounterparts(canonicalName, lasa))
                        .append("]");
            }
            prescription.setDrugName(canonicalName);
            prescription.setDosage(dosageNotes.toString());
        }

        prescription.setConfidence(confidence);

        // Fail safely whenever confidence is below threshold OR label is damaged/uncertain
        if (confidence < MIN_CONFIDENCE_THRESHOLD) {
            throw new OCRFailureException(
                    "OCR confidence too low (" + String.format("%.0f%%", confidence * 100) + "). "
                            + warningDetails
                            + " Do NOT guess from a damaged blister pack — please inspect the physical label "
                            + "or enter the medication manually with a caregiver/pharmacist.");
        }

        return prescription;
    }

    private String formatLasaWarnings(String canonicalName, List<MedicationValidator.LasaWarning> lasa) {
        return lasa.stream()
                .map(lw -> "[" + lw.getSeverity() + "] " + canonicalName
                        + " vs " + formatCounterpartsOnly(canonicalName, lw.getPair())
                        + " — " + lw.getRisk())
                .collect(Collectors.joining("; "));
    }

    private String formatLasaCounterparts(String canonicalName, List<MedicationValidator.LasaWarning> lasa) {
        return lasa.stream()
                .map(lw -> formatCounterpartsOnly(canonicalName, lw.getPair()) + " (" + lw.getSeverity() + ")")
                .collect(Collectors.joining(", "));
    }

    private String formatCounterpartsOnly(String canonicalName, List<String> pair) {
        if (pair == null) return "";
        return pair.stream()
                .filter(p -> p != null && !p.equalsIgnoreCase(canonicalName))
                .distinct()
                .collect(Collectors.joining(" / "));
    }

    /**
     * Attempts to perform OCR on the image file using Tess4J.
     *
     * <p>Tess4J (net.sourceforge.tess4j.Tesseract) is loaded via reflection so that
     * the application can still compile and run if Tess4J native binaries are absent,
     * but OCR will fail explicitly rather than falling back to simulation.</p>
     *
     * @param imageFile the image file to process
     * @return the raw OCR output string
     * @throws Exception if Tess4J is unavailable or OCR fails
     */
    protected String performOCR(File imageFile) throws Exception {
        BufferedImage img = ImageIO.read(imageFile);
        if (img == null) {
            throw new IOException("ImageIO could not decode: " + imageFile.getName());
        }

        Class<?> tesseractClass = Class.forName("net.sourceforge.tess4j.Tesseract");
        Object tesseract = tesseractClass.getDeclaredConstructor().newInstance();

        tesseractClass.getMethod("setDatapath", String.class)
                .invoke(tesseract, AppConstants.TESSDATA_PATH);
        tesseractClass.getMethod("setLanguage", String.class)
                .invoke(tesseract, "eng");

        return (String) tesseractClass.getMethod("doOCR", BufferedImage.class)
                .invoke(tesseract, img);
    }
}
