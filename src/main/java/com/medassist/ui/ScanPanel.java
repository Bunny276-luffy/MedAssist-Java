package com.medassist.ui;

import com.medassist.exception.OCRFailureException;
import com.medassist.model.Medication;
import com.medassist.model.Patient;
import com.medassist.model.Prescription;
import com.medassist.service.MedicationValidator;
import com.medassist.service.OCRService;
import com.medassist.util.AppConstants;
import com.medassist.util.FileStorageUtil;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.TitledBorder;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.time.LocalTime;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * Swing panel that implements the prescription scanning workflow.
 *
 * <p>The {@code ScanPanel} provides a file chooser to select a prescription image,
 * runs {@link OCRService#extractPrescription} in a background {@link SwingWorker}
 * to keep the UI responsive, displays the extracted fields in editable text fields,
 * and allows the user to confirm and add the prescription to the patient's schedule.</p>
 *
 * @author MedAssist Team
 * @version 1.0
 * @see OCRService
 */
public class ScanPanel extends JPanel {

    private static final long serialVersionUID = 1L;

    private final Patient patient;
    private final OCRService ocrService;
    private final MedicationValidator validator;

    // ---- Result Fields ----
    private JTextField drugNameField;
    private JTextField dosageField;
    private JTextField frequencyField;
    private JTextField durationField;
    private JTextField confidenceField;
    private JLabel statusLabel;
    private JButton chooseImageBtn;
    private JButton confirmAddBtn;
    private JProgressBar progressBar;
    private JLabel imagePreviewLabel;
    private File   lastImageFile;

    /** Holds the most recently extracted prescription. */
    private Prescription currentPrescription;

    /**
     * Constructs a new {@code ScanPanel} for the given patient.
     *
     * @param patient    the patient to whom a new prescription may be added; must not be {@code null}
     * @param ocrService the OCR service to use for image extraction; must not be {@code null}
     */
    public ScanPanel(Patient patient, OCRService ocrService) {
        this.patient = patient;
        this.ocrService = ocrService;
        this.validator = MedicationValidator.getInstance();
        // Initialize validator (loads reference datasets)
        this.validator.initialize();
        initComponents();
    }

    /**
     * Initialises and lays out all Swing components.
     */
    private void initComponents() {
        setLayout(new BorderLayout(12, 12));
        setBackground(new Color(18, 18, 30));
        setBorder(new EmptyBorder(15, 15, 15, 15));

        // ---- Header with disclaimer ----
        JPanel headerPanel = new JPanel(new BorderLayout(0, 8));
        headerPanel.setOpaque(false);

        JLabel header = new JLabel("🔬  Scan Prescription (OCR)");
        header.setFont(new Font("Segoe UI", Font.BOLD, 20));
        header.setForeground(new Color(130, 200, 255));
        header.setBorder(new EmptyBorder(0, 0, 4, 0));

        // Non-clinical disclaimer
        JLabel disclaimer = new JLabel(AppConstants.NON_CLINICAL_DISCLAIMER);
        disclaimer.setFont(new Font("Segoe UI", Font.ITALIC, 11));
        disclaimer.setForeground(new Color(255, 180, 80));
        disclaimer.setBorder(new EmptyBorder(0, 0, 4, 0));

        headerPanel.add(header, BorderLayout.NORTH);
        headerPanel.add(disclaimer, BorderLayout.SOUTH);
        add(headerPanel, BorderLayout.NORTH);

        // ---- Center: control + results ----
        JPanel centerPanel = new JPanel(new BorderLayout(12, 12));
        centerPanel.setBackground(new Color(18, 18, 30));

        centerPanel.add(createControlPanel(), BorderLayout.NORTH);

        JPanel previewAndResults = new JPanel(new BorderLayout(0, 10));
        previewAndResults.setBackground(new Color(18, 18, 30));
        previewAndResults.add(createPreviewPanel(),  BorderLayout.NORTH);
        previewAndResults.add(createResultsPanel(),  BorderLayout.CENTER);
        centerPanel.add(previewAndResults, BorderLayout.CENTER);
        add(centerPanel, BorderLayout.CENTER);

        // ---- South: status bar + confirm button ----
        add(createBottomPanel(), BorderLayout.SOUTH);
    }

    /**
     * Creates the top control panel with the file chooser button and progress bar.
     *
     * @return styled control {@link JPanel}
     */
    private JPanel createControlPanel() {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 5));
        panel.setBackground(new Color(25, 25, 40));
        panel.setBorder(BorderFactory.createLineBorder(new Color(60, 80, 120)));

        JLabel instrLabel = new JLabel("Select a prescription image (JPEG/PNG/TIFF):");
        instrLabel.setForeground(new Color(180, 180, 200));
        instrLabel.setFont(new Font("Segoe UI", Font.PLAIN, 14));

        chooseImageBtn = createStyledButton("📁  Choose Image", new Color(52, 152, 219));
        chooseImageBtn.setName("btnChooseImage");
        chooseImageBtn.addActionListener(e -> onChooseImage());

        // Manual entry button
        JButton manualEntryBtn = createStyledButton("✏️  Enter Manually", new Color(80, 80, 120));
        manualEntryBtn.addActionListener(e -> onManualEntry());

        progressBar = new JProgressBar();
        progressBar.setIndeterminate(false);
        progressBar.setVisible(false);
        progressBar.setPreferredSize(new Dimension(200, 22));
        progressBar.setString("Processing...");
        progressBar.setStringPainted(true);
        progressBar.setForeground(new Color(52, 152, 219));

        panel.add(instrLabel);
        panel.add(chooseImageBtn);
        panel.add(manualEntryBtn);
        panel.add(progressBar);
        return panel;
    }

    /**
     * Handles manual entry button - navigates to Medications tab.
     */
    private void onManualEntry() {
        // Find MainFrame and switch to Medications tab
        Window window = SwingUtilities.getWindowAncestor(this);
        if (window instanceof MainFrame mainFrame) {
            mainFrame.switchToMedicationsTab();
            statusLabel.setForeground(new Color(100, 220, 140));
            statusLabel.setText("📝 Switched to Medications tab for manual entry.");
        }
    }

    /**
     * Creates a preview panel that shows a scaled thumbnail of the chosen image.
     * Hidden until an image is selected.
     *
     * @return the preview {@link JPanel}
     */
    private JPanel createPreviewPanel() {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBackground(new Color(18, 18, 30));
        panel.setBorder(BorderFactory.createLineBorder(new Color(60, 80, 120)));

        imagePreviewLabel = new JLabel("No image selected", JLabel.CENTER);
        imagePreviewLabel.setForeground(new Color(100, 100, 130));
        imagePreviewLabel.setFont(new Font("Segoe UI", Font.ITALIC, 13));
        imagePreviewLabel.setPreferredSize(new Dimension(0, 30));
        imagePreviewLabel.setBorder(new EmptyBorder(4, 10, 4, 10));
        panel.add(imagePreviewLabel, BorderLayout.CENTER);
        return panel;
    }

    /**
     * Creates the results form panel displaying extracted prescription fields.
     *
     * @return styled results {@link JPanel}
     */
    private JPanel createResultsPanel() {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBackground(new Color(25, 25, 40));
        TitledBorder border = BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(new Color(60, 80, 120)),
                "Extracted Prescription Fields");
        border.setTitleColor(new Color(130, 200, 255));
        border.setTitleFont(new Font("Segoe UI", Font.BOLD, 13));
        panel.setBorder(border);

        drugNameField  = createResultField("Drug Name",   panel, 0);
        dosageField    = createResultField("Dosage",      panel, 1);
        frequencyField = createResultField("Frequency",   panel, 2);
        durationField  = createResultField("Duration",    panel, 3);
        confidenceField = createResultField("Confidence", panel, 4);
        confidenceField.setEditable(false);

        // Add validation info panel
        GridBagConstraints infoC = new GridBagConstraints();
        infoC.gridx = 0; infoC.gridy = 5;
        infoC.gridwidth = 2;
        infoC.fill = GridBagConstraints.HORIZONTAL;
        infoC.insets = new Insets(8, 10, 6, 10);

        JLabel infoLabel = new JLabel("ℹ  Drug names are validated against offline reference database. " +
                "⚠ warnings indicate uncertain matches requiring confirmation.");
        infoLabel.setFont(new Font("Segoe UI", Font.ITALIC, 11));
        infoLabel.setForeground(new Color(130, 200, 255));
        panel.add(infoLabel, infoC);

        return panel;
    }

    /**
     * Helper method to add a labelled text field row to the results panel.
     *
     * @param label     the field label text
     * @param container the container to add to
     * @param row       the grid row index
     * @return the created {@link JTextField}
     */
    private JTextField createResultField(String label, JPanel container, int row) {
        GridBagConstraints lblC = new GridBagConstraints();
        lblC.gridx = 0; lblC.gridy = row;
        lblC.anchor = GridBagConstraints.WEST;
        lblC.insets = new Insets(6, 10, 6, 10);

        JLabel lbl = new JLabel(label + ":");
        lbl.setForeground(new Color(160, 180, 220));
        lbl.setFont(new Font("Segoe UI", Font.PLAIN, 14));
        container.add(lbl, lblC);

        GridBagConstraints fldC = new GridBagConstraints();
        fldC.gridx = 1; fldC.gridy = row;
        fldC.fill = GridBagConstraints.HORIZONTAL;
        fldC.weightx = 1.0;
        fldC.insets = new Insets(6, 0, 6, 10);

        JTextField field = new JTextField(25);
        field.setBackground(new Color(35, 35, 55));
        field.setForeground(Color.WHITE);
        field.setCaretColor(Color.WHITE);
        field.setFont(new Font("Segoe UI", Font.PLAIN, 14));
        field.setBorder(BorderFactory.createLineBorder(new Color(80, 100, 150)));
        container.add(field, fldC);
        return field;
    }

    /**
     * Creates the bottom panel containing the status label and confirm button.
     *
     * @return styled bottom {@link JPanel}
     */
    private JPanel createBottomPanel() {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBackground(new Color(18, 18, 30));

        statusLabel = new JLabel(" ");
        statusLabel.setForeground(new Color(100, 220, 140));
        statusLabel.setFont(new Font("Segoe UI", Font.ITALIC, 13));

        confirmAddBtn = createStyledButton("✅  Confirm & Add to Schedule", new Color(39, 174, 96));
        confirmAddBtn.setName("btnConfirmAdd");
        confirmAddBtn.setEnabled(false);
        confirmAddBtn.addActionListener(e -> onConfirmAdd());

        panel.add(statusLabel, BorderLayout.CENTER);
        panel.add(confirmAddBtn, BorderLayout.EAST);
        return panel;
    }

    /**
     * Handles the 'Choose Image' button click.
     * Opens a {@link JFileChooser} and runs OCR in a background {@link SwingWorker}.
     */
    private void onChooseImage() {
        JFileChooser fileChooser = new JFileChooser();
        fileChooser.setDialogTitle("Select Prescription Image");
        fileChooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter(
                "Image Files (JPG, PNG, TIFF)", "jpg", "jpeg", "png", "tiff", "tif"));

        int returnVal = fileChooser.showOpenDialog(this);
        if (returnVal != JFileChooser.APPROVE_OPTION) {
            return;
        }

        File imageFile = fileChooser.getSelectedFile();
        lastImageFile = imageFile;
        statusLabel.setText("Processing: " + imageFile.getName() + " ...");
        confirmAddBtn.setEnabled(false);
        chooseImageBtn.setEnabled(false);
        progressBar.setVisible(true);
        progressBar.setIndeterminate(true);
        clearFields();

        // Show image preview immediately
        showImagePreview(imageFile);

        // Run OCR in background thread to keep UI responsive
        SwingWorker<Prescription, Void> worker = new SwingWorker<>() {
            @Override
            protected Prescription doInBackground() throws Exception {
                return ocrService.extractPrescription(imageFile);
            }

            @Override
            protected void done() {
                progressBar.setIndeterminate(false);
                progressBar.setVisible(false);
                chooseImageBtn.setEnabled(true);
                try {
                    currentPrescription = get();
                    populateFields(currentPrescription);
                    confirmAddBtn.setEnabled(true);
                    statusLabel.setForeground(new Color(100, 220, 140));
                    statusLabel.setText("✅ OCR complete. Review fields and confirm.");
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    String msg = cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
                    statusLabel.setForeground(new Color(220, 80, 80));
                    statusLabel.setText("❌ Damaged / unreadable label — manual verification required.");
                    confirmAddBtn.setEnabled(false);

                    JTextArea area = new JTextArea(msg);
                    area.setWrapStyleWord(true);
                    area.setLineWrap(true);
                    area.setEditable(false);
                    area.setBackground(new Color(35, 35, 55));
                    area.setForeground(Color.WHITE);
                    area.setFont(new Font("Segoe UI", Font.PLAIN, 13));
                    area.setBorder(new EmptyBorder(8, 10, 8, 10));
                    JScrollPane scroll = new JScrollPane(area);
                    scroll.setPreferredSize(new Dimension(460, 140));
                    JOptionPane.showMessageDialog(ScanPanel.this,
                            scroll,
                            "⚠  OCR Failed / Damaged Label Warning",
                            JOptionPane.WARNING_MESSAGE);
                }
            }
        };
        worker.execute();
    }

    /**
     * Handles the 'Confirm & Add' button click.
     * Performs explicit two-step confirmation: first confirms the OCR-extracted fields,
     * then runs MedicationValidator checks (exact match, duplicate medication,
     * interaction warnings, LASA warnings) before adding to the patient's schedule.
     */
    private void onConfirmAdd() {
        String name  = drugNameField.getText().trim();
        String dose  = dosageField.getText().trim();
        String freq  = frequencyField.getText().trim();

        if (name.isEmpty() || dose.isEmpty() || freq.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Drug Name, Dosage, and Frequency are required.",
                    "Incomplete Fields", JOptionPane.WARNING_MESSAGE);
            return;
        }

        // ── Step 1: Run MedicationValidator validation ──
        MedicationValidator.ValidationResult validation = validator.validateDrugName(name);

        if (!validation.hasMatch()) {
            JOptionPane.showMessageDialog(this,
                    "⚠  Medication \"" + name + "\" not found in offline reference database.\n"
                    + validation.getMessage() + "\n\n"
                    + "Please verify the drug name or enter details manually.",
                    "Unverified Medication", JOptionPane.WARNING_MESSAGE);
            return;
        }

        String canonicalName = validation.getPrimaryMatch().getGenericName();
        boolean isExact = validation.getMatchType() == MedicationValidator.ValidationResult.MatchType.EXACT;

        // ── Step 2: Confirmation for fuzzy/similar matches ──
        if (!isExact) {
            int confirm = JOptionPane.showConfirmDialog(this,
                    "⚠  Did you mean \"" + canonicalName + "\" instead of \"" + name + "\"?\n"
                    + "Match type: " + validation.getMatchType() + "\n"
                    + "Confidence: " + String.format("%.0f%%", validation.getConfidence() * 100) + "\n\n"
                    + "Proceed with \"" + canonicalName + "\"?",
                    "Confirm Medication Name",
                    JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (confirm != JOptionPane.YES_OPTION) {
                statusLabel.setForeground(new Color(220, 160, 80));
                statusLabel.setText("⚠  Confirmation cancelled — please edit the drug name.");
                return;
            }
        }

        // Strip any inline "[⚠ ...]" annotation added by OCRService for display before validating
        String cleanDose = dose.replaceAll("\\s*\\[⚠.*?\\]", "").trim();
        if (cleanDose.isEmpty()) {
            cleanDose = dose;
        }

        // ── Step 3: Duplicate-medication check (canonical + formulation aware) ──
        if (validator.isDuplicateInPatientList(canonicalName, patient.getMedications())) {
            JOptionPane.showMessageDialog(this,
                    "⚠  \"" + canonicalName + "\" is already in your medication list.\n"
                    + "Use the Medications tab to update its schedule instead.",
                    "Duplicate Medication", JOptionPane.WARNING_MESSAGE);
            return;
        }

        // ── Step 4: Dosage, Interaction, Duplicate-Therapy, and LASA warnings ──
        List<String> existingNames = patient.getMedications().stream()
                .map(Medication::getDrugName).toList();
        StringBuilder warningMsg = new StringBuilder();

        MedicationValidator.DosageValidationResult dosageVal =
                validator.validateDosage(canonicalName, cleanDose);
        if (!dosageVal.isValid()) {
            warningMsg.append("⚠  Dosage warning: ").append(dosageVal.message()).append("\n\n");
        }

        List<MedicationValidator.InteractionWarning> interactions =
                validator.checkInteractions(canonicalName, existingNames);
        if (!interactions.isEmpty()) {
            warningMsg.append("⚠  Interaction warning(s) for ").append(canonicalName).append(":\n");
            for (MedicationValidator.InteractionWarning iw : interactions) {
                warningMsg.append("  • [").append(iw.severity()).append("] with ")
                        .append(iw.drugB()).append(": ")
                        .append(iw.clinicalEffect()).append(" — ").append(iw.management()).append("\n");
            }
            warningMsg.append("\nConsult your healthcare professional before proceeding.\n\n");
        }

        List<MedicationValidator.DuplicateTherapyWarning> dupTherapies =
                validator.checkDuplicateTherapy(canonicalName, existingNames);
        if (!dupTherapies.isEmpty()) {
            warningMsg.append("⚠  Duplicate-therapy warning(s):\n");
            for (MedicationValidator.DuplicateTherapyWarning dw : dupTherapies) {
                warningMsg.append("  • [").append(dw.severity()).append("] ")
                        .append(dw.category()).append(" (with ").append(dw.existingDrug()).append("): ")
                        .append(dw.warning()).append("\n");
            }
            warningMsg.append("\n");
        }

        List<MedicationValidator.LasaWarning> lasaWarnings =
                validator.checkLasaWarnings(canonicalName);
        if (!lasaWarnings.isEmpty()) {
            warningMsg.append("⚠  Look-Alike/Sound-Alike (LASA) warning(s):\n");
            for (MedicationValidator.LasaWarning lw : lasaWarnings) {
                String counterparts = lw.getPair() == null ? "" :
                        lw.getPair().stream()
                                .filter(p -> p != null && !p.equalsIgnoreCase(canonicalName))
                                .distinct()
                                .reduce((a, b) -> a + " / " + b)
                                .orElse("");
                warningMsg.append("  • [").append(lw.getSeverity()).append("] ")
                        .append(canonicalName).append(" vs ").append(counterparts)
                        .append(" — ").append(lw.getRisk()).append("\n");
            }
            warningMsg.append("Please verify the physical label before taking.\n\n");
        }

        // ── Step 5: Final two-step confirmation with all warnings ──
        String confirmMessage = warningMsg.toString()
                + "Add \"" + canonicalName + "\" (" + cleanDose + ", " + freq
                + ") to the schedule?\nThis will save to patient records.";

        int finalConfirm = JOptionPane.showConfirmDialog(this,
                confirmMessage,
                "Final Confirmation — Add Medication",
                JOptionPane.YES_NO_OPTION,
                warningMsg.isEmpty() ? JOptionPane.QUESTION_MESSAGE : JOptionPane.WARNING_MESSAGE);
        if (finalConfirm != JOptionPane.YES_OPTION) {
            statusLabel.setForeground(new Color(220, 160, 80));
            statusLabel.setText("⚠  Add cancelled by user.");
            return;
        }

        // ── Add the medication ──
        try {
            LocalTime scheduleTime = LocalTime.now().plusHours(1).withSecond(0).withNano(0);

            Medication med = new Medication(canonicalName, cleanDose, freq, scheduleTime, false);
            patient.addMedication(med);
            FileStorageUtil.savePatient(patient);

            statusLabel.setForeground(new Color(100, 220, 140));
            statusLabel.setText("✅ " + canonicalName + " added to schedule at "
                    + scheduleTime + ".");
            confirmAddBtn.setEnabled(false);

        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this,
                    "Failed to save patient: " + ex.getMessage(),
                    "Save Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * Populates the result text fields from the given prescription.
     *
     * @param p the prescription to display
     */
    private void populateFields(Prescription p) {
        drugNameField.setText(p.getDrugName());
        dosageField.setText(p.getDosage());
        frequencyField.setText(p.getFrequency());
        durationField.setText(p.getDuration());
        confidenceField.setText(String.format("%.0f%%", p.getConfidence() * 100));
    }

    /**
     * Clears all result text fields.
     */
    private void clearFields() {
        drugNameField.setText("");
        dosageField.setText("");
        frequencyField.setText("");
        durationField.setText("");
        confidenceField.setText("");
    }

    /**
     * Reads the image file and displays a scaled thumbnail (max 200 px tall)
     * in the {@link #imagePreviewLabel}.
     *
     * @param file the image file to preview
     */
    private void showImagePreview(File file) {
        try {
            BufferedImage original = ImageIO.read(file);
            if (original == null) {
                imagePreviewLabel.setIcon(null);
                imagePreviewLabel.setText("⚠  Could not load image preview.");
                imagePreviewLabel.setPreferredSize(new Dimension(0, 30));
                return;
            }
            int maxH = 200;
            int origW = original.getWidth();
            int origH = original.getHeight();
            int scaledH = Math.min(origH, maxH);
            int scaledW = (int) ((double) origW / origH * scaledH);

            Image scaled = original.getScaledInstance(scaledW, scaledH, Image.SCALE_SMOOTH);
            ImageIcon icon = new ImageIcon(scaled);

            imagePreviewLabel.setIcon(icon);
            imagePreviewLabel.setText(null);
            imagePreviewLabel.setHorizontalAlignment(JLabel.CENTER);
            imagePreviewLabel.setPreferredSize(new Dimension(0, scaledH + 8));
            imagePreviewLabel.getParent().revalidate();
            imagePreviewLabel.getParent().repaint();
        } catch (Exception ex) {
            imagePreviewLabel.setIcon(null);
            imagePreviewLabel.setText("Preview unavailable: " + ex.getMessage());
        }
    }

    /**
     * Creates a standardized styled button.
     *
     * @param text  button label
     * @param color button background color
     * @return styled {@link JButton}
     */
    private JButton createStyledButton(String text, Color color) {
        JButton btn = new JButton(text);
        btn.setBackground(color);
        btn.setForeground(Color.WHITE);
        btn.setFont(new Font("Segoe UI", Font.BOLD, 13));
        btn.setFocusPainted(false);
        btn.setBorderPainted(false);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.setPreferredSize(new Dimension(220, 36));
        return btn;
    }
}
