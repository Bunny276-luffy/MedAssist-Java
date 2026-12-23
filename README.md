<div align="center">

# 💊 MedAssist — Offline-First Medication Adherence Prototype

![Java](https://img.shields.io/badge/Java-17-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white)
![Maven](https://img.shields.io/badge/Maven-3.9-C71A36?style=for-the-badge&logo=apachemaven&logoColor=white)
![Swing](https://img.shields.io/badge/UI-Java%20Swing-4A90D9?style=for-the-badge&logo=java&logoColor=white)
![Offline](https://img.shields.io/badge/Mode-Offline--First-16A34A?style=for-the-badge)
![License](https://img.shields.io/badge/License-MIT-green?style=for-the-badge)

**An offline-first Java 17 embedded-core prototype for a pocket medication-assistance device helping elderly and visually impaired patients manage medication schedules safely.**

</div>

> **⚠️ Non-Clinical Educational Prototype Disclaimer**
>
> **NOT FOR CLINICAL USE.** MedAssist is an educational/research prototype only. It is not a certified medical device and must never replace a physician, pharmacist, or prescribed medication label. Always verify medications, dosages, and warnings with a licensed healthcare professional.

---

## 🛡️ Pocket-Device Safety Architecture

MedAssist enforces strict fail-safe invariants across OCR, drug validation, voice interaction, persistence, and caregiver alerting:

| Safety Layer | Guarantee | Implementation |
|---|---|---|
| **Zero Fabricated Prescriptions** | No fictional/simulated OCR text is ever generated. Missing Tesseract, unreadable images, blank text, or low-confidence scans fail explicitly with `OCRFailureException`. | [OCRService.java](src/main/java/com/medassist/service/OCRService.java) |
| **Damaged-Label & LASA Protection** | Torn or smudged blister packs (e.g., `"Metfor..."`, `"Amlodpine"`) trigger high-visibility warnings with suggested drug names, alternative matches, and look-alike/sound-alike (`LASA`) hazards. | [OCRService.java](src/main/java/com/medassist/service/OCRService.java), [ScanPanel.java](src/main/java/com/medassist/ui/ScanPanel.java) |
| **Two-Step Human Confirmation** | OCR scans, voice commands, and manual entries with warnings **never** auto-save without explicit user confirmation after reviewing interactions, duplicate therapy, dosage, and LASA warnings. | [ScanPanel.java](src/main/java/com/medassist/ui/ScanPanel.java), [VoicePanel.java](src/main/java/com/medassist/ui/VoicePanel.java), [MedicationPanel.java](src/main/java/com/medassist/ui/MedicationPanel.java) |
| **Exact-First Medication Matching** | Voice commands never use blind `String.contains()` matching. Drugs with formulation modifiers (e.g., `"Aspirin"` vs `"Aspirin EC"`) are strictly distinguished. | [MedicationValidator.java](src/main/java/com/medassist/service/MedicationValidator.java) |
| **Strict Dosage & Duplicate Guards** | Dosages are checked using numeric+unit boundaries (preventing `"15mg"` from matching `"5mg"`). Duplicate-medication checks resolve canonical names while preserving formulation modifiers. | [MedicationValidator.java](src/main/java/com/medassist/service/MedicationValidator.java) |
| **Group & Pair Interaction Rules** | Checks both direct pairs (e.g., `Warfarin + Aspirin`) and drug-class rules (e.g., `ACE Inhibitors + Spironolactone`) plus duplicate-therapy rules offline, with deduplication. | [MedicationValidator.java](src/main/java/com/medassist/service/MedicationValidator.java), [interactions.json](src/main/resources/interactions.json) |
| **Power-Loss-Safe JSON Persistence** | Zero `ObjectInputStream` calls. Patient data (`patient_data.json`) and escalation dedup state (`escalation_state.json`) use synchronized `write → fsync → atomic rename` (with non-atomic fallback when required). Actual `TAKEN`/`MISSED`/`CRITICAL_MISSED`/`PENDING` statuses persist across restarts. | [FileStorageUtil.java](src/main/java/com/medassist/util/FileStorageUtil.java) |
| **Corrupt-Record Preservation** | Corrupt JSON files are backed up to `patient_data.json.corrupt.<timestamp>` and fail loudly instead of silently overwriting patient data with demo records. | [FileStorageUtil.java](src/main/java/com/medassist/util/FileStorageUtil.java), [MainFrame.java](src/main/java/com/medassist/ui/MainFrame.java) |
| **Persistent Escalation Deduplication** | Escalated `drugName\|scheduledTime` keys are persisted to `escalation_state.json` to suppress duplicate caregiver alerts across restarts. `Test Alert` never mutates real medication statuses. | [EscalationService.java](src/main/java/com/medassist/service/EscalationService.java) |
| **Deterministic Activity Monitor** | Zero `Math.random()`. Uses mouse-idle detection when available, falling back deterministically to waking hours (`06:00–21:59`) vs sleep hours (`22:00–05:59`). | [ActivityMonitor.java](src/main/java/com/medassist/service/ActivityMonitor.java) |
| **Cross-Platform Voice Fallback** | Uses Windows `System.Speech` via PowerShell on desktop Windows (terminating the subprocess on cancel), with spoken read-back in the selected language and graceful degradation on non-Windows/headless systems. | [SpeechAdapter.java](src/main/java/com/medassist/voice/SpeechAdapter.java), [WindowsSpeechRecognizer.java](src/main/java/com/medassist/voice/WindowsSpeechRecognizer.java) |
| **Zero Hardcoded Secrets** | SMTP credentials are read strictly from environment variables (`MEDASSIST_*`). Unconfigured environments fail safely to local escalation logging. | [AppConstants.java](src/main/java/com/medassist/util/AppConstants.java), [.env.example](.env.example) |

---

## 📚 Offline Reference Datasets

Bundled in `src/main/resources/` so all safety checks run with **zero internet access**:

- **[drugs.json](src/main/resources/drugs.json)** — Generic names, brand names, standard strengths, common dosage ranges, meal timing, drug classes, multilingual phonetic aliases (English, Hindi, Telugu), critical warnings, monitoring notes, and LASA references.
- **[interactions.json](src/main/resources/interactions.json)** — Informational drug-drug interaction rules (`CONTRAINDICATED` / `MAJOR` / `MODERATE` / `MINOR`), duplicate-therapy rules (`DUP-*`), and look-alike/sound-alike (`LASA`) pairs.

> Both datasets explicitly state: **NOT FOR CLINICAL USE** and are intended solely for educational/research prototype validation.

---

## ⚙️ Configuration (`.env.example`)

Never hardcode SMTP credentials in source code and never commit `.env` (it is excluded in `.gitignore`).

Copy `.env.example` to `.env` and export the variables into your environment before launching:

| Variable | Default | Purpose |
|---|---|---|
| `MEDASSIST_SMTP_HOST` | `smtp.gmail.com` | SMTP server host |
| `MEDASSIST_SMTP_PORT` | `587` | SMTP TLS port (validated `1–65535`) |
| `MEDASSIST_SENDER_EMAIL` | *(empty)* | Sender SMTP email address |
| `MEDASSIST_SENDER_PASSWORD` | *(empty)* | Sender app-specific password (never your main password) |
| `MEDASSIST_TESSDATA_PATH` | `./tessdata` | Optional path to Tesseract `tessdata` directory |

**PowerShell example:**
```powershell
$env:MEDASSIST_SMTP_HOST = "smtp.gmail.com"
$env:MEDASSIST_SMTP_PORT = "587"
$env:MEDASSIST_SENDER_EMAIL = "your-email@gmail.com"
$env:MEDASSIST_SENDER_PASSWORD = "your-app-password"
```

When `MEDASSIST_SENDER_EMAIL` or `MEDASSIST_SENDER_PASSWORD` is unset, caregiver escalations are logged locally (`LOCAL_ONLY`) in `escalation_log.txt` and deduplicated in `escalation_state.json`.

### OCR Setup (Optional)

1. Install Tesseract OCR (e.g., [UB-Mannheim/tesseract](https://github.com/UB-Mannheim/tesseract/wiki) on Windows).
2. Ensure `eng.traineddata` (and optionally `hin.traineddata`, `tel.traineddata`) are present in `./tessdata` or point `MEDASSIST_TESSDATA_PATH` to them.
3. Without Tesseract, scanning fails safely with an explicit `OCRFailureException` warning and guides the user to manual entry.

---

## 🚀 Build, Test, and Run

### Prerequisites

- **JDK 17+** (Temurin or equivalent)
- **Apache Maven 3.9+** (or included `mvnw.cmd` / `./mvnw`)

### Run Unit Tests

```powershell
mvn test
```

### Compile & Package

```powershell
mvn compile
mvn package
```

### Launch the Swing GUI

```powershell
mvn exec:java
```

> On PowerShell 5.1, run Maven goals as separate commands (do not chain with `&&`).

---

## 📁 Project Structure

```text
MedAssist-Java-main/
├── .env.example                            # SMTP & OCR environment variable template
├── .gitignore                              # Excludes target/, patient_data.json, *.ser, *.log, .env
├── pom.xml                                 # Maven build (Java 17, Jackson, Tess4J, JavaMail, JUnit 5)
├── tessdata/                               # Bundled eng / hin / tel Tesseract traineddata
├── src/main/resources/
│   ├── drugs.json                          # Offline medication reference dataset
│   └── interactions.json                   # Offline interaction, duplicate-therapy & LASA rules
├── src/main/java/com/medassist/
│   ├── MedAssistApp.java                   # EDT entry point & Nimbus dark theme setup
│   ├── model/                              # Patient, Medication, Caregiver, DoseLog, Prescription, enums
│   ├── service/
│   │   ├── OCRService.java                 # Fail-safe Tess4J OCR + damaged-label/LASA checks
│   │   ├── MedicationValidator.java        # Exact-first, formulation-aware matching & safety checks
│   │   ├── ReminderService.java            # Activity-aware reminder scheduling & status persistence
│   │   ├── EscalationService.java          # Caregiver email alerts + persistent dedup state
│   │   └── ActivityMonitor.java            # Deterministic idle/waking-hour detection
│   ├── voice/
│   │   ├── VoiceEngine.java                # Word-boundary NLP command parser & multilingual output
│   │   ├── SpeechAdapter.java              # Cross-platform / headless speech adapter + read-back
│   │   ├── WindowsSpeechRecognizer.java    # System.Speech bridge via PowerShell
│   │   └── LanguagePack.java               # English, Telugu, and Hindi phrases
│   ├── ui/
│   │   ├── MainFrame.java                  # Header, persistent disclaimer banner, tabs, About dialog
│   │   ├── MedicationPanel.java            # Dashboard, adherence %, validated Add/Mark/Remove
│   │   ├── ScanPanel.java                  # OCR workflow, image preview, damaged-label dialog
│   │   ├── VoicePanel.java                 # Voice commands, review dialog, exact-first execution
│   │   └── CaregiverPanel.java             # Caregiver card, escalation log, non-destructive test alert
│   ├── exception/                          # Custom checked exceptions
│   └── util/
│       ├── AppConstants.java               # Env-driven config & non-clinical disclaimer constant
│       ├── FileStorageUtil.java            # Synchronized fsync atomic JSON persistence
│       ├── RegexParser.java                # Layered OCR field extraction
│       └── DateTimeUtil.java               # Time/date display & scheduling helpers
└── src/test/java/com/medassist/            # JUnit 5 safety & regression test suite
```

**Generated at runtime (in `~/MedAssist/data/`):**
```text
patient_data.json           # Atomically written patient & medication statuses
escalation_state.json       # Persistent deduplication keys for caregiver alerts
dose_log.txt                # Append-only dose audit trail
escalation_log.txt          # Append-only caregiver escalation trail
```

---

## 🎙️ Voice Command Reference

```text
add <drug> <dosage> at <time>          → Validate, warn, confirm, and add medication
schedule <drug> at <time>              → Reschedule an exact-matched medication
mark <drug> as taken                   → Mark an exact-matched dose as TAKEN (+ DoseLog)
I missed my <drug> dose                → Mark an exact-matched dose as MISSED (+ DoseLog)
scan prescription                      → Direct user to Scan Rx tab
```

Supported spoken/text languages: **English**, **Telugu (తెలుగు)**, **Hindi (हिंदी)**.

---

## 📄 License

MIT License — Copyright (c) 2026 MedAssist Team. Educational/research prototype only — **not for clinical use**.
