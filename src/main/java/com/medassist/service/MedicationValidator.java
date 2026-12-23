package com.medassist.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.medassist.model.Medication;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Validates medications against offline reference datasets and checks for interactions,
 * duplicate therapy, look-alike/sound-alike (LASA) hazards, and dosage safety.
 *
 * <p>Loads {@code drugs.json} and {@code interactions.json} from the classpath.
 * All operations are offline-first and require no network connectivity.
 * The validator is thread-safe after initialization.</p>
 *
 * @author MedAssist Team
 * @version 3.0
 * @since 1.0
 */
public class MedicationValidator {

    private static final Logger log = LoggerFactory.getLogger(MedicationValidator.class);

    // Configuration constants
    private static final int MAX_LEVENSHTEIN_DISTANCE = 2;
    private static final double MIN_SIMILARITY_THRESHOLD = 0.75;
    private static final int MIN_PREFIX_MATCH_LENGTH = 4;
    private static final int MIN_SUBSTRING_MATCH_LENGTH = 4;

    /**
     * Formulation modifiers that change release rate, concentration, or indication.
     * Inputs carrying one of these modifiers must NEVER silently match a base drug.
     */
    private static final Set<String> FORMULATION_MODIFIERS = Set.of(
            "ec", "er", "xr", "sr", "dr", "mr", "cr", "xl", "la", "ir", "sl",
            "hctz", "u100", "u300", "mf", "ds", "plus", "forte"
    );

    /** Matches trailing strength expressions like "500mg", "5 mg", "25mcg", "100 U/mL". */
    private static final Pattern TRAILING_STRENGTH_PATTERN = Pattern.compile(
            "(?i)\\s+\\d+(?:\\.\\d+)?\\s*(?:mg|mcg|g|ml|iu|u/ml|units?|tabs?|tablets?|caps?|capsules?)\\b\\s*$");

    /** Extracts numeric value + unit for strict dosage comparison (no substring traps like 150mg matching 50mg). */
    private static final Pattern DOSAGE_TOKEN_PATTERN = Pattern.compile(
            "(?i)(?<![0-9.])(\\d+(?:\\.\\d+)?)\\s*(mg|mcg|g|ml|iu|u/ml|units?)\\b");

    // Known drug-class keywords in interactions.json mapped to generic names
    private static final Map<String, List<String>> CLASS_EXPANSIONS = Map.ofEntries(
            Map.entry("aceinhibitors", List.of("Ramipril", "Enalapril", "Lisinopril", "Perindopril")),
            Map.entry("acei", List.of("Ramipril", "Enalapril", "Lisinopril", "Perindopril")),
            Map.entry("arbs", List.of("Telmisartan", "Losartan", "Valsartan", "Olmesartan", "Candesartan", "Irbesartan")),
            Map.entry("arb", List.of("Telmisartan", "Losartan", "Valsartan", "Olmesartan", "Candesartan", "Irbesartan")),
            Map.entry("statins", List.of("Atorvastatin", "Rosuvastatin", "Simvastatin", "Pravastatin")),
            Map.entry("ssris", List.of("Sertraline", "Escitalopram", "Fluoxetine", "Paroxetine", "Citalopram")),
            Map.entry("snris", List.of("Duloxetine", "Venlafaxine", "Desvenlafaxine")),
            Map.entry("protonpumpinhibitors", List.of("Omeprazole", "Pantoprazole", "Esomeprazole", "Rabeprazole", "Lansoprazole")),
            Map.entry("ppis", List.of("Omeprazole", "Pantoprazole", "Esomeprazole", "Rabeprazole", "Lansoprazole")),
            Map.entry("benzodiazepines", List.of("Alprazolam", "Clonazepam", "Lorazepam", "Diazepam")),
            Map.entry("anticoagulants", List.of("Warfarin", "Rivaroxaban", "Apixaban", "Dabigatran")),
            Map.entry("doacs", List.of("Rivaroxaban", "Apixaban", "Dabigatran")),
            Map.entry("ksparingdiuretics", List.of("Spironolactone", "Eplerenone", "Amiloride")),
            Map.entry("thiazide", List.of("Hydrochlorothiazide", "Chlorthalidone", "Indapamide")),
            Map.entry("loop", List.of("Furosemide", "Bumetanide", "Torsemide"))
    );

    // Internal data structures
    private final Map<String, DrugReference> genericDrugIndex = new ConcurrentHashMap<>();
    private final Map<String, DrugReference> drugIndex = new ConcurrentHashMap<>();
    private final List<InteractionRule> interactionRules = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, Set<String>> ruleTokensA = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> ruleTokensB = new ConcurrentHashMap<>();
    private final List<DuplicateTherapyRule> duplicateTherapyRules = Collections.synchronizedList(new ArrayList<>());
    private final List<LasaWarning> lasaWarnings = Collections.synchronizedList(new ArrayList<>());

    private boolean initialized = false;

    private MedicationValidator() {}

    /**
     * Returns the singleton instance, initializing on first access.
     */
    public static MedicationValidator getInstance() {
        return Holder.INSTANCE;
    }

    private static class Holder {
        private static final MedicationValidator INSTANCE = new MedicationValidator();
    }

    /**
     * Initializes the validator by loading reference datasets from classpath resources.
     * Idempotent — subsequent calls are no-ops.
     */
    public synchronized void initialize() {
        if (initialized) {
            log.debug("MedicationValidator already initialized");
            return;
        }

        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());

        try {
            try (InputStream is = getClass().getClassLoader().getResourceAsStream("drugs.json")) {
                if (is == null) {
                    throw new IllegalStateException("drugs.json not found in classpath");
                }
                DrugsDataset drugsDataset = mapper.readValue(is, DrugsDataset.class);
                buildDrugIndex(drugsDataset);
                log.info("Loaded {} medications from drugs.json", safeList(drugsDataset.getMedications()).size());
            }

            try (InputStream is = getClass().getClassLoader().getResourceAsStream("interactions.json")) {
                if (is == null) {
                    throw new IllegalStateException("interactions.json not found in classpath");
                }
                InteractionsDataset interactionsDataset = mapper.readValue(is, InteractionsDataset.class);
                buildInteractionIndexes(interactionsDataset);
                log.info("Loaded {} interactions, {} duplicate therapy rules, {} LASA warnings",
                        safeList(interactionsDataset.getInteractions()).size(),
                        safeList(interactionsDataset.getDuplicateTherapyWarnings()).size(),
                        safeList(interactionsDataset.getLasaWarnings()).size());
            }

            initialized = true;
            log.info("MedicationValidator initialization complete");

        } catch (Exception e) {
            log.error("Failed to initialize MedicationValidator", e);
            throw new IllegalStateException("MedicationValidator initialization failed: " + e.getMessage(), e);
        }
    }

    /**
     * Validates a medication name and returns the best matching drug reference(s).
     *
     * <p>Matching priority:
     * <ol>
     *   <li>Exact match on generic name (case-insensitive, formulation modifiers preserved)</li>
     *   <li>Exact match on brand name (case-insensitive)</li>
     *   <li>Exact match on phonetic alias (case-insensitive)</li>
     *   <li>Formulation-modifier safety check (e.g., {@code "Aspirin EC"} vs {@code "Aspirin"}
     *       returns {@code FUZZY}/confirmation warning, NEVER {@code EXACT})</li>
     *   <li>Prefix match (input is prefix of known drug, min 4 chars)</li>
     *   <li>Levenshtein distance ≤ 2 (typo tolerance, similarity ≥ 0.75)</li>
     *   <li>Substring containment match (min 4 chars)</li>
     * </ol>
     */
    public ValidationResult validateDrugName(String inputName) {
        ensureInitialized();

        if (inputName == null || inputName.isBlank()) {
            return ValidationResult.empty("Empty medication name provided");
        }

        // Strip trailing dosage strength (e.g. "Metformin 500mg" -> "Metformin") while keeping modifiers (e.g. "Aspirin EC")
        String cleanedInput = stripTrailingStrength(inputName.trim());
        String normalized = normalize(cleanedInput);
        log.debug("Validating drug name: '{}' (cleaned: '{}', normalized: '{}')", inputName, cleanedInput, normalized);

        if (normalized.isEmpty()) {
            return ValidationResult.empty("No readable medication characters found");
        }

        // 1. Exact generic name match
        DrugReference exactGeneric = genericDrugIndex.get(normalized);
        if (exactGeneric != null) {
            return ValidationResult.exactMatch(exactGeneric, inputName);
        }

        // 2. Exact brand name match
        for (DrugReference drug : genericDrugIndex.values()) {
            for (String brand : safeList(drug.getBrandNames())) {
                if (normalize(brand).equals(normalized)) {
                    return ValidationResult.exactMatch(drug, inputName, "Matched brand name: " + brand);
                }
            }
        }

        // 3. Exact phonetic alias match
        for (DrugReference drug : genericDrugIndex.values()) {
            for (Map.Entry<String, List<String>> entry : safeMap(drug.getPhoneticAliases()).entrySet()) {
                for (String alias : safeList(entry.getValue())) {
                    if (normalize(alias).equals(normalized)) {
                        return ValidationResult.exactMatch(drug, inputName,
                                "Matched phonetic alias (" + entry.getKey() + "): " + alias);
                    }
                }
            }
        }

        // 3b. Guard against formulation modifier confusion (e.g. "Aspirin EC" vs "Aspirin", "Metformin ER" vs "Metformin")
        String modifier = extractFormulationModifier(cleanedInput);
        if (modifier != null) {
            String withoutModifier = removeFormulationModifier(cleanedInput, modifier);
            DrugReference baseDrug = findCanonicalDrug(withoutModifier);
            if (baseDrug != null) {
                FuzzyMatch match = new FuzzyMatch(baseDrug, 0.72,
                        "base drug (formulation modifier '" + modifier.toUpperCase(Locale.ROOT) + "' differs)", 2);
                return ValidationResult.formulationMismatch(match, inputName, modifier.toUpperCase(Locale.ROOT));
            }
        }

        // 4. Prefix match (min 4 chars)
        if (normalized.length() >= MIN_PREFIX_MATCH_LENGTH) {
            List<DrugReference> prefixMatches = genericDrugIndex.values().stream()
                    .filter(drug -> normalize(drug.getGenericName()).startsWith(normalized))
                    .sorted(Comparator.comparing(DrugReference::getGenericName))
                    .collect(Collectors.toList());

            if (!prefixMatches.isEmpty()) {
                return ValidationResult.prefixMatch(prefixMatches, inputName);
            }
        }

        // 5. Levenshtein distance match (fuzzy)
        List<FuzzyMatch> fuzzyMatches = new ArrayList<>();
        Set<String> seenDrugs = new HashSet<>();
        for (DrugReference drug : genericDrugIndex.values()) {
            String genericNorm = normalize(drug.getGenericName());
            int distGeneric = levenshteinDistance(normalized, genericNorm);
            if (distGeneric <= MAX_LEVENSHTEIN_DISTANCE && distGeneric > 0) {
                double similarity = 1.0 - (double) distGeneric / Math.max(normalized.length(), genericNorm.length());
                if (similarity >= MIN_SIMILARITY_THRESHOLD) {
                    fuzzyMatches.add(new FuzzyMatch(drug, similarity, "generic", distGeneric));
                    seenDrugs.add(genericNorm);
                }
            }
            for (String brand : safeList(drug.getBrandNames())) {
                String brandNorm = normalize(brand);
                int distBrand = levenshteinDistance(normalized, brandNorm);
                if (distBrand <= MAX_LEVENSHTEIN_DISTANCE && distBrand > 0) {
                    double similarity = 1.0 - (double) distBrand / Math.max(normalized.length(), brandNorm.length());
                    if (similarity >= MIN_SIMILARITY_THRESHOLD && seenDrugs.add(genericNorm)) {
                        fuzzyMatches.add(new FuzzyMatch(drug, similarity, "brand: " + brand, distBrand));
                    }
                }
            }
        }

        fuzzyMatches.sort(Comparator.comparingDouble(FuzzyMatch::similarity).reversed());
        if (!fuzzyMatches.isEmpty()) {
            return ValidationResult.fuzzyMatch(fuzzyMatches, inputName);
        }

        // 6. Substring match (min 4 chars to prevent dangerous short-token collisions)
        if (normalized.length() >= MIN_SUBSTRING_MATCH_LENGTH) {
            List<DrugReference> substringMatches = genericDrugIndex.values().stream()
                    .filter(drug -> {
                        String genericNorm = normalize(drug.getGenericName());
                        return genericNorm.contains(normalized)
                                || (genericNorm.length() >= MIN_SUBSTRING_MATCH_LENGTH && normalized.contains(genericNorm));
                    })
                    .sorted(Comparator.comparing(DrugReference::getGenericName))
                    .collect(Collectors.toList());

            if (!substringMatches.isEmpty()) {
                return ValidationResult.substringMatch(substringMatches, inputName);
            }
        }

        return ValidationResult.noMatch(inputName,
                "No matching medication found in offline database. Please verify spelling or enter manually.");
    }

    /**
     * Finds a medication in the patient's medication list using strict exact-first matching.
     *
     * <p>NEVER uses naive {@code String.contains()} matching so drugs like {@code "Aspirin"}
     * and {@code "Aspirin EC"} (or {@code "Metformin"} and {@code "Metoprolol"}) can never
     * be silently confused.</p>
     *
     * <p>Matching priority:
     * <ol>
     *   <li>Case-insensitive exact full-name match (e.g., {@code "Aspirin EC"} == {@code "Aspirin EC"})</li>
     *   <li>Case-insensitive exact base-name match after stripping trailing strength only
     *       (e.g., {@code "Metformin"} matches {@code "Metformin 500mg"}, while
     *       {@code "Aspirin"} does NOT match {@code "Aspirin EC"})</li>
     * </ol>
     * Returns empty if no unambiguous exact match exists.</p>
     */
    public static Optional<Medication> findPatientMedication(List<Medication> medications, String query) {
        if (medications == null || query == null || query.isBlank()) {
            return Optional.empty();
        }
        String trimmedQuery = query.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");

        // 1. Strict full-name exact match
        List<Medication> exactFull = medications.stream()
                .filter(m -> m.getDrugName() != null
                        && m.getDrugName().trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ")
                        .equals(trimmedQuery))
                .toList();
        if (exactFull.size() == 1) {
            return Optional.of(exactFull.get(0));
        }
        if (exactFull.size() > 1) {
            return Optional.empty(); // Ambiguous duplicate entries
        }

        // 2. Exact match after stripping trailing dosage strength (preserving EC/XR/SR/ER/DR/MR/etc.)
        String queryBase = stripTrailingStrength(trimmedQuery).trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        List<Medication> exactBase = medications.stream()
                .filter(m -> {
                    if (m.getDrugName() == null) return false;
                    String medBase = stripTrailingStrength(m.getDrugName())
                            .trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
                    return medBase.equals(queryBase);
                })
                .toList();

        return exactBase.size() == 1 ? Optional.of(exactBase.get(0)) : Optional.empty();
    }

    /**
     * Checks whether a medication with the same canonical drug (and same formulation modifier)
     * already exists in the patient's medication list.
     */
    public boolean isDuplicateInPatientList(String candidateName, List<Medication> existingMeds) {
        ensureInitialized();
        if (candidateName == null || existingMeds == null || existingMeds.isEmpty()) {
            return false;
        }
        String candClean = stripTrailingStrength(candidateName.trim());
        String candMod = extractFormulationModifier(candClean);
        DrugReference candRef = findCanonicalDrug(candClean);

        for (Medication med : existingMeds) {
            if (med.getDrugName() == null) continue;
            if (med.getDrugName().trim().equalsIgnoreCase(candidateName.trim())) {
                return true;
            }
            String existClean = stripTrailingStrength(med.getDrugName().trim());
            String existMod = extractFormulationModifier(existClean);
            if (!Objects.equals(candMod, existMod)) {
                continue; // Distinct formulations (e.g. Aspirin vs Aspirin EC) are not silently equated
            }
            if (candRef != null) {
                DrugReference existRef = findCanonicalDrug(existClean);
                if (existRef != null && existRef.getGenericName().equalsIgnoreCase(candRef.getGenericName())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Checks for drug-drug interactions between a new medication and existing medications.
     * Supports exact drug names, brand names, trailing strengths (e.g. {@code "Aspirin 81mg"}),
     * and class/group rules in {@code interactions.json}. Deduplicates results by rule ID.
     */
    public List<InteractionWarning> checkInteractions(String newDrugGenericName, List<String> existingDrugGenericNames) {
        ensureInitialized();

        List<InteractionWarning> warnings = new ArrayList<>();
        if (newDrugGenericName == null || existingDrugGenericNames == null) {
            return warnings;
        }

        DrugReference newDrugRef = findCanonicalDrug(newDrugGenericName);
        String newCanonical = newDrugRef != null ? newDrugRef.getGenericName() : stripTrailingStrength(newDrugGenericName);
        String newNorm = normalize(newCanonical);
        if (newNorm.isEmpty()) {
            log.warn("Cannot check interactions for unknown drug: {}", newDrugGenericName);
            return warnings;
        }

        Set<String> seenRuleAndPair = new HashSet<>();

        for (String existing : existingDrugGenericNames) {
            if (existing == null || existing.isBlank()) continue;
            DrugReference existingRef = findCanonicalDrug(existing);
            String existCanonical = existingRef != null ? existingRef.getGenericName() : stripTrailingStrength(existing);
            String existNorm = normalize(existCanonical);
            if (existNorm.isEmpty() || existNorm.equals(newNorm)) continue;

            for (InteractionRule rule : interactionRules) {
                String ruleKey = rule.getId() != null ? rule.getId() : (rule.getDrugA() + "|" + rule.getDrugB());
                Set<String> tokensA = ruleTokensA.getOrDefault(ruleKey, Set.of());
                Set<String> tokensB = ruleTokensB.getOrDefault(ruleKey, Set.of());

                boolean matchesForward = tokensA.contains(newNorm) && tokensB.contains(existNorm);
                boolean matchesReverse = tokensB.contains(newNorm) && tokensA.contains(existNorm);

                if (matchesForward || matchesReverse) {
                    String dedupKey = ruleKey + "|" + existNorm;
                    if (seenRuleAndPair.add(dedupKey)) {
                        warnings.add(new InteractionWarning(
                                rule.getId(),
                                newCanonical,
                                existCanonical,
                                rule.getSeverity(),
                                rule.getMechanism(),
                                rule.getClinicalEffect(),
                                rule.getManagement(),
                                rule.getEvidenceLevel()
                        ));
                    }
                }
            }
        }

        warnings.sort(Comparator.comparingInt(w -> switch (w.severity() == null ? "" : w.severity().toUpperCase(Locale.ROOT)) {
            case "CRITICAL", "CONTRAINDICATED" -> 0;
            case "MAJOR" -> 1;
            case "MODERATE" -> 2;
            case "MINOR" -> 3;
            default -> 4;
        }));

        return warnings;
    }

    /**
     * Checks for duplicate therapy (same therapeutic class) with existing medications.
     */
    public List<DuplicateTherapyWarning> checkDuplicateTherapy(String newDrugGenericName, List<String> existingDrugGenericNames) {
        ensureInitialized();

        List<DuplicateTherapyWarning> warnings = new ArrayList<>();
        if (newDrugGenericName == null || existingDrugGenericNames == null) {
            return warnings;
        }

        DrugReference newDrugRef = findCanonicalDrug(newDrugGenericName);
        if (newDrugRef == null) {
            return warnings;
        }
        String newNorm = normalize(newDrugRef.getGenericName());
        Set<String> seen = new HashSet<>();

        for (DuplicateTherapyRule rule : duplicateTherapyRules) {
            Set<String> ruleDrugNorms = safeList(rule.getDrugs()).stream()
                    .map(this::normalize)
                    .collect(Collectors.toSet());
            if (!ruleDrugNorms.contains(newNorm)) {
                continue;
            }
            for (String existing : existingDrugGenericNames) {
                DrugReference existingRef = findCanonicalDrug(existing);
                if (existingRef == null) continue;
                String existNorm = normalize(existingRef.getGenericName());
                if (existNorm.equals(newNorm)) continue; // Same drug is handled by duplicate-medication guard
                if (ruleDrugNorms.contains(existNorm) && seen.add(rule.getId() + "|" + existNorm)) {
                    warnings.add(new DuplicateTherapyWarning(
                            rule.getId(),
                            rule.getCategory(),
                            newDrugRef.getGenericName(),
                            existingRef.getGenericName(),
                            rule.getSeverity(),
                            rule.getWarning(),
                            rule.getEvidenceLevel()
                    ));
                }
            }
        }

        return warnings;
    }

    /**
     * Checks for Look-Alike/Sound-Alike (LASA) warnings for a medication.
     */
    public List<LasaWarning> checkLasaWarnings(String drugGenericName) {
        ensureInitialized();

        DrugReference ref = findCanonicalDrug(drugGenericName);
        String norm = ref != null ? normalize(ref.getGenericName()) : normalize(stripTrailingStrength(drugGenericName));
        if (norm.isEmpty()) return List.of();

        return lasaWarnings.stream()
                .filter(w -> safeList(w.getPair()).stream().anyMatch(p -> normalize(p).equals(norm)))
                .collect(Collectors.toList());
    }

    /**
     * Validates a dosage against standard strengths for a medication using strict
     * numeric+unit matching (prevents false positives like {@code "150mg"} matching {@code "50mg"}).
     */
    public DosageValidationResult validateDosage(String drugGenericName, String dosage) {
        ensureInitialized();

        DrugReference ref = findCanonicalDrug(drugGenericName);
        if (ref == null) {
            return DosageValidationResult.unknownDrug(drugGenericName, dosage);
        }
        if (dosage == null || dosage.isBlank()) {
            return DosageValidationResult.nonStandard(dosage, safeList(ref.getStandardStrengths()), ref.getCommonDosageRange());
        }

        String inputDoseToken = extractDosageToken(dosage);
        String inputLiteral = dosage.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
        List<String> strengths = safeList(ref.getStandardStrengths());

        for (String strength : strengths) {
            String stdToken = extractDosageToken(strength);
            if (inputDoseToken != null && stdToken != null) {
                if (inputDoseToken.equals(stdToken)) {
                    return DosageValidationResult.valid(dosage, strength, ref.getCommonDosageRange());
                }
                continue; // NEVER fall back to stripping decimal points (prevents 2.5mg == 25mg 10x overdose!)
            }
            String stdLiteral = strength.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
            if (inputLiteral.equals(stdLiteral)) {
                return DosageValidationResult.valid(dosage, strength, ref.getCommonDosageRange());
            }
        }

        return DosageValidationResult.nonStandard(dosage, strengths, ref.getCommonDosageRange());
    }

    public String getMealTiming(String drugGenericName) {
        ensureInitialized();
        DrugReference ref = findCanonicalDrug(drugGenericName);
        return ref != null ? ref.getMealTiming() : null;
    }

    public List<String> getCriticalWarnings(String drugGenericName) {
        ensureInitialized();
        DrugReference ref = findCanonicalDrug(drugGenericName);
        return ref != null ? safeList(ref.getCriticalWarnings()) : Collections.emptyList();
    }

    public List<String> getMonitoringRequirements(String drugGenericName) {
        ensureInitialized();
        DrugReference ref = findCanonicalDrug(drugGenericName);
        return ref != null ? safeList(ref.getRequiresMonitoring()) : Collections.emptyList();
    }

    /**
     * Returns all known canonical generic drug names sorted alphabetically.
     */
    public List<String> getAllDrugNames() {
        ensureInitialized();
        return genericDrugIndex.values().stream()
                .map(DrugReference::getGenericName)
                .distinct()
                .sorted()
                .toList();
    }

    // =========================================================================
    // Private helper methods
    // =========================================================================

    private void ensureInitialized() {
        if (!initialized) {
            initialize();
        }
    }

    private void buildDrugIndex(DrugsDataset dataset) {
        for (DrugReference drug : safeList(dataset.getMedications())) {
            String key = normalize(drug.getGenericName());
            genericDrugIndex.put(key, drug);
            drugIndex.put(key, drug);

            for (String brand : safeList(drug.getBrandNames())) {
                drugIndex.putIfAbsent(normalize(brand), drug);
            }
        }
    }

    private void buildInteractionIndexes(InteractionsDataset dataset) {
        for (InteractionRule rule : safeList(dataset.getInteractions())) {
            interactionRules.add(rule);
            String ruleKey = rule.getId() != null ? rule.getId() : (rule.getDrugA() + "|" + rule.getDrugB());
            ruleTokensA.put(ruleKey, expandRuleTokens(rule.getDrugA()));
            ruleTokensB.put(ruleKey, expandRuleTokens(rule.getDrugB()));
        }

        duplicateTherapyRules.addAll(safeList(dataset.getDuplicateTherapyWarnings()));
        lasaWarnings.addAll(safeList(dataset.getLasaWarnings()));
    }

    /**
     * Expands an interaction rule side like {@code "ACE Inhibitors (Ramipril, Enalapril, Lisinopril)"}
     * into normalized individual drug names for reliable offline matching.
     */
    private Set<String> expandRuleTokens(String rawSide) {
        Set<String> tokens = new HashSet<>();
        if (rawSide == null || rawSide.isBlank()) {
            return tokens;
        }
        tokens.add(normalize(rawSide));

        String[] parts = rawSide.split("[/,()]+");
        for (String part : parts) {
            String cleaned = part.trim();
            if (cleaned.isEmpty()) continue;
            String norm = normalize(cleaned);
            if (norm.isEmpty()) continue;
            tokens.add(norm);

            // Expand class names if known
            List<String> expanded = CLASS_EXPANSIONS.get(norm);
            if (expanded != null) {
                for (String drugName : expanded) {
                    tokens.add(normalize(drugName));
                }
            }
            // Resolve brand names to canonical generic name
            DrugReference ref = drugIndex.get(norm);
            if (ref != null) {
                tokens.add(normalize(ref.getGenericName()));
            }
        }
        return tokens;
    }

    private DrugReference findCanonicalDrug(String input) {
        if (input == null || input.isBlank()) return null;
        String cleaned = stripTrailingStrength(input.trim());
        String normalized = normalize(cleaned);
        if (normalized.isEmpty()) return null;

        DrugReference ref = drugIndex.get(normalized);
        if (ref != null) {
            return ref;
        }
        for (DrugReference drug : genericDrugIndex.values()) {
            if (normalize(drug.getGenericName()).equals(normalized)) {
                return drug;
            }
            for (String brand : safeList(drug.getBrandNames())) {
                if (normalize(brand).equals(normalized)) {
                    return drug;
                }
            }
        }
        return null;
    }

    /**
     * Strips trailing dosage strength only (e.g. "Metformin 500mg" -> "Metformin"),
     * keeping formulation modifiers like "EC", "XR", "SR", "DR" intact.
     */
    public static String stripTrailingStrength(String input) {
        if (input == null) return "";
        return TRAILING_STRENGTH_PATTERN.matcher(input.trim()).replaceAll("").trim();
    }

    private static String extractFormulationModifier(String input) {
        if (input == null || input.isBlank()) return null;
        String[] words = input.trim().toLowerCase(Locale.ROOT).split("[\\s\\-]+");
        if (words.length < 2) return null;
        String last = words[words.length - 1].replaceAll("[^a-z0-9]", "");
        return FORMULATION_MODIFIERS.contains(last) ? last : null;
    }

    private static String removeFormulationModifier(String input, String modifier) {
        return input.replaceAll("(?i)[\\s\\-]+" + Pattern.quote(modifier) + "\\s*$", "").trim();
    }

    private static String extractDosageToken(String dosage) {
        if (dosage == null) return null;
        Matcher m = DOSAGE_TOKEN_PATTERN.matcher(dosage.trim());
        if (m.find()) {
            // Canonicalize numeric string (e.g. "500.0" -> "500", "2.5" -> "2.5")
            String numStr = m.group(1);
            try {
                double val = Double.parseDouble(numStr);
                if (val == Math.rint(val)) {
                    numStr = String.valueOf((long) val);
                } else {
                    numStr = Double.toString(val);
                }
            } catch (NumberFormatException ignored) {}
            String unit = m.group(2).toLowerCase(Locale.ROOT);
            if (unit.equals("units")) unit = "unit";
            return numStr + unit;
        }
        return null;
    }

    private String normalize(String input) {
        if (input == null) return "";
        return input.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]", "");
    }

    private static <T> List<T> safeList(List<T> list) {
        return list == null ? List.of() : list;
    }

    private static <K, V> Map<K, V> safeMap(Map<K, V> map) {
        return map == null ? Map.of() : map;
    }

    private int levenshteinDistance(String s1, String s2) {
        if (s1 == null || s2 == null) return Integer.MAX_VALUE;
        if (s1.equals(s2)) return 0;
        if (s1.isEmpty()) return s2.length();
        if (s2.isEmpty()) return s1.length();

        int[] prev = new int[s2.length() + 1];
        int[] curr = new int[s2.length() + 1];

        for (int j = 0; j <= s2.length(); j++) {
            prev[j] = j;
        }

        for (int i = 1; i <= s1.length(); i++) {
            curr[0] = i;
            for (int j = 1; j <= s2.length(); j++) {
                int cost = (s1.charAt(i - 1) == s2.charAt(j - 1)) ? 0 : 1;
                curr[j] = Math.min(Math.min(
                        curr[j - 1] + 1,
                        prev[j] + 1),
                        prev[j - 1] + cost
                );
            }
            int[] temp = prev;
            prev = curr;
            curr = temp;
        }

        return prev[s2.length()];
    }

    // =========================================================================
    // Data Transfer Objects
    // =========================================================================

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class DrugReference {
        private String genericName;
        private List<String> brandNames;
        private List<String> standardStrengths;
        private String commonDosageRange;
        private String mealTiming;
        private String drugClass;
        private String therapeuticCategory;
        private List<String> lasaWarnings;
        private Map<String, List<String>> phoneticAliases;
        private List<String> criticalWarnings;
        private String pregnancyCategory;
        private List<String> requiresMonitoring;

        public String getGenericName() { return genericName; }
        public void setGenericName(String genericName) { this.genericName = genericName; }
        public List<String> getBrandNames() { return brandNames; }
        public void setBrandNames(List<String> brandNames) { this.brandNames = brandNames; }
        public List<String> getStandardStrengths() { return standardStrengths; }
        public void setStandardStrengths(List<String> standardStrengths) { this.standardStrengths = standardStrengths; }
        public String getCommonDosageRange() { return commonDosageRange; }
        public void setCommonDosageRange(String commonDosageRange) { this.commonDosageRange = commonDosageRange; }
        public String getMealTiming() { return mealTiming; }
        public void setMealTiming(String mealTiming) { this.mealTiming = mealTiming; }
        public String getDrugClass() { return drugClass; }
        public void setDrugClass(String drugClass) { this.drugClass = drugClass; }
        public String getTherapeuticCategory() { return therapeuticCategory; }
        public void setTherapeuticCategory(String therapeuticCategory) { this.therapeuticCategory = therapeuticCategory; }
        public List<String> getLasaWarnings() { return lasaWarnings; }
        public void setLasaWarnings(List<String> lasaWarnings) { this.lasaWarnings = lasaWarnings; }
        public Map<String, List<String>> getPhoneticAliases() { return phoneticAliases; }
        public void setPhoneticAliases(Map<String, List<String>> phoneticAliases) { this.phoneticAliases = phoneticAliases; }
        public List<String> getCriticalWarnings() { return criticalWarnings; }
        public void setCriticalWarnings(List<String> criticalWarnings) { this.criticalWarnings = criticalWarnings; }
        public String getPregnancyCategory() { return pregnancyCategory; }
        public void setPregnancyCategory(String pregnancyCategory) { this.pregnancyCategory = pregnancyCategory; }
        public List<String> getRequiresMonitoring() { return requiresMonitoring; }
        public void setRequiresMonitoring(List<String> requiresMonitoring) { this.requiresMonitoring = requiresMonitoring; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class DrugsDataset {
        private String version;
        private String description;
        private String disclaimer;
        private String lastUpdated;
        private List<DrugReference> medications;

        public String getVersion() { return version; }
        public void setVersion(String version) { this.version = version; }
        public String getDescription() { return description; }
        public void setDescription(String description) { this.description = description; }
        public String getDisclaimer() { return disclaimer; }
        public void setDisclaimer(String disclaimer) { this.disclaimer = disclaimer; }
        public String getLastUpdated() { return lastUpdated; }
        public void setLastUpdated(String lastUpdated) { this.lastUpdated = lastUpdated; }
        public List<DrugReference> getMedications() { return medications; }
        public void setMedications(List<DrugReference> medications) { this.medications = medications; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class InteractionsDataset {
        private String version;
        private String description;
        private String disclaimer;
        private String lastUpdated;
        private List<InteractionRule> interactions;
        private List<DuplicateTherapyRule> duplicateTherapyWarnings;
        private List<LasaWarning> lasaWarnings;

        public List<InteractionRule> getInteractions() { return interactions; }
        public void setInteractions(List<InteractionRule> interactions) { this.interactions = interactions; }
        public List<DuplicateTherapyRule> getDuplicateTherapyWarnings() { return duplicateTherapyWarnings; }
        public void setDuplicateTherapyWarnings(List<DuplicateTherapyRule> duplicateTherapyWarnings) { this.duplicateTherapyWarnings = duplicateTherapyWarnings; }
        public List<LasaWarning> getLasaWarnings() { return lasaWarnings; }
        public void setLasaWarnings(List<LasaWarning> lasaWarnings) { this.lasaWarnings = lasaWarnings; }
    }

    public static class InteractionRule {
        private String id;
        private String drugA;
        private String drugB;
        private String severity;
        private String mechanism;
        private String clinicalEffect;
        private String management;
        private String evidenceLevel;

        public InteractionRule() {}
        public InteractionRule(String id, String drugA, String drugB, String severity,
                               String mechanism, String clinicalEffect, String management, String evidenceLevel) {
            this.id = id; this.drugA = drugA; this.drugB = drugB; this.severity = severity;
            this.mechanism = mechanism; this.clinicalEffect = clinicalEffect;
            this.management = management; this.evidenceLevel = evidenceLevel;
        }
        public String getId() { return id; }
        public void setId(String id) { this.id = id; }
        public String getDrugA() { return drugA; }
        public void setDrugA(String drugA) { this.drugA = drugA; }
        public String getDrugB() { return drugB; }
        public void setDrugB(String drugB) { this.drugB = drugB; }
        public String getSeverity() { return severity; }
        public void setSeverity(String severity) { this.severity = severity; }
        public String getMechanism() { return mechanism; }
        public void setMechanism(String mechanism) { this.mechanism = mechanism; }
        public String getClinicalEffect() { return clinicalEffect; }
        public void setClinicalEffect(String clinicalEffect) { this.clinicalEffect = clinicalEffect; }
        public String getManagement() { return management; }
        public void setManagement(String management) { this.management = management; }
        public String getEvidenceLevel() { return evidenceLevel; }
        public void setEvidenceLevel(String evidenceLevel) { this.evidenceLevel = evidenceLevel; }
    }

    public static class DuplicateTherapyRule {
        private String id;
        private String category;
        private List<String> drugs;
        private String severity;
        private String warning;
        private String evidenceLevel;

        public String getId() { return id; }
        public void setId(String id) { this.id = id; }
        public String getCategory() { return category; }
        public void setCategory(String category) { this.category = category; }
        public List<String> getDrugs() { return drugs; }
        public void setDrugs(List<String> drugs) { this.drugs = drugs; }
        public String getSeverity() { return severity; }
        public void setSeverity(String severity) { this.severity = severity; }
        public String getWarning() { return warning; }
        public void setWarning(String warning) { this.warning = warning; }
        public String getEvidenceLevel() { return evidenceLevel; }
        public void setEvidenceLevel(String evidenceLevel) { this.evidenceLevel = evidenceLevel; }
    }

    public static class LasaWarning {
        private List<String> pair;
        private String risk;
        private String severity;

        public List<String> getPair() { return pair; }
        public void setPair(List<String> pair) { this.pair = pair; }
        public String getRisk() { return risk; }
        public void setRisk(String risk) { this.risk = risk; }
        public String getSeverity() { return severity; }
        public void setSeverity(String severity) { this.severity = severity; }
    }

    // =========================================================================
    // Result Classes
    // =========================================================================

    public static class ValidationResult {
        private final boolean hasMatch;
        private final MatchType matchType;
        private final DrugReference primaryMatch;
        private final List<FuzzyMatch> fuzzyMatches;
        private final List<DrugReference> alternativeMatches;
        private final String message;
        private final String originalInput;
        private final double confidence;

        private ValidationResult(boolean hasMatch, MatchType matchType, DrugReference primaryMatch,
                                 List<FuzzyMatch> fuzzyMatches, List<DrugReference> alternativeMatches,
                                 String message, String originalInput, double confidence) {
            this.hasMatch = hasMatch;
            this.matchType = matchType;
            this.primaryMatch = primaryMatch;
            this.fuzzyMatches = fuzzyMatches;
            this.alternativeMatches = alternativeMatches;
            this.message = message;
            this.originalInput = originalInput;
            this.confidence = confidence;
        }

        public static ValidationResult exactMatch(DrugReference drug, String originalInput) {
            return exactMatch(drug, originalInput, "Exact match found");
        }

        public static ValidationResult exactMatch(DrugReference drug, String originalInput, String detail) {
            return new ValidationResult(true, MatchType.EXACT, drug, List.of(), List.of(),
                    detail, originalInput, 1.0);
        }

        public static ValidationResult formulationMismatch(FuzzyMatch match, String originalInput, String modifier) {
            return new ValidationResult(true, MatchType.FUZZY, match.drug(), List.of(match), List.of(),
                    "Formulation modifier '" + modifier + "' detected — NOT identical to base "
                            + match.drug().getGenericName() + ". Explicit confirmation required.",
                    originalInput, match.similarity());
        }

        public static ValidationResult fuzzyMatch(List<FuzzyMatch> matches, String originalInput) {
            FuzzyMatch best = matches.get(0);
            return new ValidationResult(true, MatchType.FUZZY, best.drug(), matches, List.of(),
                    "Similar medication(s) found - please confirm", originalInput, best.similarity());
        }

        public static ValidationResult prefixMatch(List<DrugReference> matches, String originalInput) {
            return new ValidationResult(true, MatchType.PREFIX, matches.get(0), List.of(), matches,
                    "Prefix match - possible damaged/truncated label, please confirm", originalInput, 0.8);
        }

        public static ValidationResult substringMatch(List<DrugReference> matches, String originalInput) {
            return new ValidationResult(true, MatchType.SUBSTRING, matches.get(0), List.of(), matches,
                    "Partial match found - please confirm", originalInput, 0.6);
        }

        public static ValidationResult noMatch(String originalInput, String message) {
            return new ValidationResult(false, MatchType.NONE, null, List.of(), List.of(),
                    message, originalInput, 0.0);
        }

        public static ValidationResult empty(String message) {
            return new ValidationResult(false, MatchType.NONE, null, List.of(), List.of(),
                    message, "", 0.0);
        }

        public boolean hasMatch() { return hasMatch; }
        public MatchType getMatchType() { return matchType; }
        public DrugReference getPrimaryMatch() { return primaryMatch; }
        public List<FuzzyMatch> getFuzzyMatches() { return fuzzyMatches; }
        public List<DrugReference> getAlternativeMatches() { return alternativeMatches; }
        public String getMessage() { return message; }
        public String getOriginalInput() { return originalInput; }
        public double getConfidence() { return confidence; }

        public enum MatchType {
            EXACT, FUZZY, PREFIX, SUBSTRING, NONE
        }
    }

    public record FuzzyMatch(DrugReference drug, double similarity, String matchedField, int editDistance) {}

    public record InteractionWarning(
            String id,
            String drugA,
            String drugB,
            String severity,
            String mechanism,
            String clinicalEffect,
            String management,
            String evidenceLevel
    ) {}

    public record DuplicateTherapyWarning(
            String id,
            String category,
            String newDrug,
            String existingDrug,
            String severity,
            String warning,
            String evidenceLevel
    ) {}

    public record DosageValidationResult(
            boolean isValid,
            String message,
            String inputDosage,
            List<String> standardStrengths,
            String commonRange
    ) {
        public static DosageValidationResult valid(String input, String matched, String range) {
            return new DosageValidationResult(true, "Dosage matches standard strength: " + matched, input, List.of(matched), range);
        }
        public static DosageValidationResult nonStandard(String input, List<String> standard, String range) {
            return new DosageValidationResult(false, "Non-standard dosage. Standard strengths: " + String.join(", ", standard), input, standard, range);
        }
        public static DosageValidationResult unknownDrug(String drug, String dosage) {
            return new DosageValidationResult(false, "Unknown drug: " + drug + " - cannot validate dosage", dosage, List.of(), "");
        }
    }
}
