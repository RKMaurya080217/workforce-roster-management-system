# Weekly Roster Management System (WRMS)

Enterprise-grade workforce roster planning, automated 24×7 shift generation, pre-generation slot pinning, historical roster import with in-process OCR, leave & preference approvals, shift handovers/exchanges, version control with rollback, and multi-format reporting.

---

## 1. Tech Stack & Runtime Architecture

| Layer | Technology |
|---|---|
| **Runtime & Framework** | Java 17+ (`pom.xml` targets release `17`), Spring Boot `3.3.5`, Spring Security, Spring Data JPA |
| **Auth & API Docs** | JWT (`jjwt 0.12.6`), API keys (`X-API-Key`), Swagger / OpenAPI (`springdoc 2.6.0`) |
| **Local Database** | SQLite (`sqlite-jdbc 3.46.1.0`, `hibernate-community-dialects`) at `data/wrms.db` (`local` profile) |
| **Production Database** | MySQL 8.0+ (`mysql-connector-j`) with HikariCP (`prod` profile on Railway / Docker) |
| **Import & OCR** | Apache POI `5.3.0` (XLS/XLSX), Apache PDFBox `3.0.3` (PDF), **Tess4J `5.11.0`** in-process OCR (`libtesseract5` / `eng`) |
| **Frontend SPA** | Static HTML/CSS/JS (`src/main/resources/static/`), SSE live updates, Firebase Web Push (FCM) |
| **Email & Scheduling** | Brevo HTTPS Transactional Email API / SMTP failover, scheduled auto-finalization & alerts |
| **Deployment** | Multi-stage `Dockerfile` (`eclipse-temurin:17-jre-noble` + `libtesseract5`), Railway (`railway.json`, `healthcheckPath: /api/public/health`) |

---

## 2. Core Roster Engine Rules (24×7 Night-First)

WRMS generates Monday–Sunday weekly rosters (default **6 working days / 1 weekly off**, optional **5 working days / 2 weekly offs**) using a constraint-aware multi-candidate solver:

### Daily Headcount Tiers
Based on active working employees on a day (`W = totalActive - OFF - LEAVE`, respecting gender eligibility):
- **`W >= 7`**: `NIGHT = 1`, `EVENING = 2`, `MORNING = 2`, `GENERAL = W - 5`
- **`W == 6`**: `NIGHT = 1`, `EVENING = 1`, `MORNING = 2`, `GENERAL = 2` *(preserves weekday Development team `G = 2` and `M = 2` minimum)*
- **`W == 5`**: `NIGHT = 1`, `EVENING = 1`, `MORNING = 1`, `GENERAL = 2`
- **`W == 4`**: `NIGHT = 1`, `EVENING = 1`, `MORNING = 1`, `GENERAL = 1`
- **`W == 3`**: `NIGHT = 1`, `EVENING = 1`, `MORNING = 1`, `GENERAL = 0`
- **`W < 3`**: Prioritizes `MORNING` → `EVENING` → `NIGHT` (respecting gender rules)

### Hard Constraints & Fairness
- **24×7 Night Coverage:** In 6-day mode, every day Mon–Sun targets exactly **1 eligible Male** on `NIGHT` (with a strict safety-net pass respecting `resolveEffectiveMaxNights`, `DO_NOT_ASSIGN`, and pinned slots).
- **Consecutive Night Blocks (`2+2+2+1`) & Recovery `OFF`:** Assigns clustered 2-night blocks followed immediately by recovery `OFF`. `WEEKLY_OFF` is never placed immediately before a `NIGHT` shift in the same cycle. Cross-cycle Sunday `NIGHT` forces Monday recovery `OFF`.
- **Monthly Night Fairness (~6 nights/month):** `planNightSchedule` counts each eligible Male's `NIGHT` assignments across the rolling 30-day / current-month window (`getMonthlyNightCountCached`) and prioritizes employees with the fewest nights ahead of perturbation/capacity tie-breakers.
- **Smooth `EVENING -> NIGHT -> OFF` Transitions:** 2-day (`D+1` / `D+2`) lookahead prioritizes upcoming planned `NIGHT` workers for `EVENING` shifts so consecutive-day `MORNING = 2` rest capacity remains available.
- **Minimum 12-Hour Rest:** Enforced between consecutive working shifts (`ShiftTimingCalculator`).
- **Gender Safety Rules:** Female employees are assigned `MORNING` or `GENERAL` only (never `EVENING` or `NIGHT`). Male employees are eligible for all 4 shifts.
- **`DO_NOT_ASSIGN` & Approved Preferences:** Negative restrictions (`DO_NOT_ASSIGN` / avoid) are enforced strictly. Approved shift preferences (e.g., `GENERAL`-only, `EVENING -> NIGHT`) are treated as high-priority whitelists, reinforced with 1-to-1 swaps and 2-step `MORNING -> GENERAL` / `EVENING -> MORNING` slides inside `RosterConstraintRepairer`.
- **Shift Handovers & Exchanges:** Employees can submit shift handover/exchange requests scoped to their own duties with Admin approval and audit trails.
- **Zero-Email Draft Guarantee:** Generating draft rosters or multiple candidates sends **zero** emails. Emails are sent only on explicit publish/finalization.

---

## 3. Pre-Generation Dummy Roster Grid

Before generating a weekly roster or candidates, Admins can use the interactive **7-day (Active Employees × Mon–Sun) Pre-Generation Picker Grid** inside the **Generate Weekly Roster** modal:
- Lock any cell to: `AUTO`, `OFF`, `LEAVE`, `MORNING` (`MOR`), `GENERAL` (`GEN`), `EVENING` (`EVE`), or `NIGHT` (`NGT`).
- **Gender-restricted UI & backend:** `EVENING` and `NIGHT` are hidden/disabled for Female employees and rejected by the backend.
- **Auto-derived recovery `OFF`:** Pinning `NIGHT` on day `D` automatically locks `D+1` as recovery `OFF` (unless `D+1` is also pinned `NIGHT`, `OFF`, `LEAVE`, or DB leave). Pinning a daytime shift immediately after a pinned `NIGHT` throws `CRITICAL CONFLICT`.
- **Approved DB leaves** are pre-displayed read-only.
- **Immutable solver pins:** Sent via `RosterGenerateRequest.pinnedSlots` (`employeeId -> YYYY-MM-DD -> status`) to `POST /api/rosters/generate` and `POST /api/rosters/generate-candidates`. Pinned slots are never overwritten across `planNightSchedule`, `planWeeklyOffs`, `generateDay`, `repairDailyCoverage`, `RosterConstraintRepairer`, or manual-override re-application. Over-booked or infeasible pin combinations fail fast with `CRITICAL CONFLICT`.

---

## 4. Modular Service Architecture

Core roster logic lives in `com.weeklyroster.service`:
- **`RosterService`**: Orchestrates weekly generation, multi-candidate search, pre-gen pin validation (`validateAndNormalizePinnedSlots`, `reapplyPinnedSlots`), `planNightSchedule`, `planWeeklyOffs`, `generateDay`, `solveDay`, `calculateDailyFeasibleDemands`, and persistence.
- **`ShiftTimingCalculator`**: Pure stateless helper for shift start/end timestamps, overnight end handling, rest-duration calculation, and the 12-hour minimum rest rule.
- **`RosterScoringHelper`**: Pure stateless candidate scoring, SHA-256 roster fingerprinting, fairness/continuity/preference breakdown, and `resolveEffectiveMaxNights`.
- **`RosterValidationAndReportingHelper`**: Pure stateless final validation (`evaluateFinalValidation`), conflict reporting, and coverage diagnostics.
- **`RosterConstraintRepairer`**: Stateless callback-driven repair helper (`rebalanceDailyCoverage`, `ensureMinimumNightAllocation`, `enforceAndRepairExactWeeklyOff`, `repairRestIntervalViolations`, `verifyAndRepairMandatoryWeeklyOffs`, `balanceMaleEveningAssignments`, and preference-restoring swaps/slides).

---

## 5. Historical Roster Import & In-Process OCR

Supports **CSV, XLS, XLSX, digital/scanned PDF, PNG, JPG, and JPEG** under `/api/admin/roster-imports/**`:
- Uses in-process **Tess4J `5.11.0`** (`TesseractOcrEngine`) with bundled/system `eng` traineddata and PDFBox `3.0.3` page rendering (bounded MediaBox/pixel limits).
- All extracted rows always enter `PENDING_REVIEW` staging — never written directly to production roster tables.
- Admin review, manual correction, incomplete-extraction blocking, validation, explicit confirmation, and batch-scoped rollback are mandatory.

---

## 6. Local Setup & Running

### Prerequisites
- **Java 17+** (`java -version`)
- Port **8080** available (override via `PORT` / `SERVER_PORT`)

### Run Locally (SQLite Mode)
```bash
# Using Maven Wrapper (Linux/macOS)
./mvnw spring-boot:run

# Using Maven (Windows)
mvn spring-boot:run

# Or launch the packaged client release on Windows
run.bat
```
- **Web UI:** `http://localhost:8080/`
- **Swagger / OpenAPI:** `http://localhost:8080/swagger-ui.html`
- **Health Check:** `http://localhost:8080/api/public/health`
- **Local DB:** `data/wrms.db` (auto-created on first run in `local` profile)

---

## 7. Running Tests

Tests run against isolated SQLite test databases under `target/test-wrms*.db*` (never `data/wrms.db`).

```bash
# Targeted roster, preference, pre-gen grid & 24x7 solver suite (8 classes)
mvn -B test -Dtest="Strict24x7SolverAndFullPinGridTest,PreGenerationOffLeavePickerTest,RosterPreferenceAndWeeklyOffRegressionTest,RosterServiceTest,RosterWeeklyOffOptimizationTest,Batch119FairRosterOptimizationTest,Batch120UltimateRosterEngineTest,Batch138AdvancedRosterEngineCorrectionTest"

# Full regression suite
mvn -B test
```

---

## 8. Production Environment Variables (Names Only)

In `prod` profile (`SPRING_PROFILES_ACTIVE=prod`), WRMS fails fast if `JWT_SECRET` is missing, default, or shorter than 32 bytes, and skips default demo credential seeding unless explicit env vars are provided.

- **Core / Security:** `SPRING_PROFILES_ACTIVE`, `PORT`, `JWT_SECRET`, `ADMIN_USERNAME`, `ADMIN_PASSWORD`, `DEFAULT_EMPLOYEE_PASSWORD`
- **MySQL / Railway DB:** `SPRING_DATASOURCE_URL` / `DB_URL` / `JDBC_DATABASE_URL` or `MYSQLHOST`, `MYSQLPORT`, `MYSQLDATABASE`, `MYSQLUSER`, `MYSQLPASSWORD` (plus optional `HIKARI_MAX_POOL_SIZE`, `HIKARI_MIN_IDLE`, `HIKARI_CONN_TIMEOUT`, `HIKARI_MAX_LIFETIME`, `HIKARI_IDLE_TIMEOUT`, `HIKARI_VALIDATION_TIMEOUT`, `HIKARI_LEAK_DETECTION_THRESHOLD`)
- **Email (Brevo / SMTP):** `BREVO_API_KEY`, `BREVO_API_BASE_URL`, `BREVO_API_URL`, `BREVO_SENDER_EMAIL`, `BREVO_SENDER_NAME`, `BREVO_REPLY_TO`, `MAIL_USERNAME`
- **Web Push (FCM):** `FCM_ENABLED`, `FCM_WEB_API_KEY` / `FIREBASE_API_KEY`, `FCM_WEB_PROJECT_ID` / `FIREBASE_PROJECT_ID`, `FCM_WEB_MESSAGING_SENDER_ID` / `FIREBASE_MESSAGING_SENDER_ID`, `FCM_WEB_APP_ID` / `FIREBASE_APP_ID`, `FCM_VAPID_KEY` / `FIREBASE_VAPID_KEY`, `FIREBASE_CLIENT_EMAIL` / `FCM_CLIENT_EMAIL`, `FIREBASE_PRIVATE_KEY` / `FCM_PRIVATE_KEY`
- **OCR (Optional overrides):** `WRMS_OCR_TESSERACT_PATH`, tessdata/language settings configured under `wrms.import.ocr.*`

---

## 9. Additional Documentation

- Full API Reference: [WRMS_COMPLETE_API_DOCUMENTATION.md](WRMS_COMPLETE_API_DOCUMENTATION.md)
- External API & Onboarding: [docs/external-api/](docs/external-api/README.md)
- Firebase Cloud Messaging Setup: [docs/FCM_SETUP.md](docs/FCM_SETUP.md)
- Architecture & Release Docs: [WRMS Documents/](WRMS%20Documents/)
- Postman Collection: [postman/weekly-roster-management-system.postman_collection.json](postman/weekly-roster-management-system.postman_collection.json)
