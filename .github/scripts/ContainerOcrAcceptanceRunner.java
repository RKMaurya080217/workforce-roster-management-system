import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;

/**
 * Standalone Linux Docker container acceptance runner for WRMS Phase 13.
 * Executes real HTTP requests against the containerized Spring Boot application.
 */
public class ContainerOcrAcceptanceRunner {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final String baseUrl;
    private final String adminUser;
    private final String adminPass;
    private final HttpClient http;
    private String jwtToken;

    public ContainerOcrAcceptanceRunner(String baseUrl, String adminUser, String adminPass) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.adminUser = adminUser;
        this.adminPass = adminPass;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    public static void main(String[] args) throws Exception {
        String baseUrl = args.length > 0 ? args[0] : System.getProperty("wrms.ci.baseUrl", "http://127.0.0.1:8080");
        String user = System.getenv().getOrDefault("WRMS_CI_ADMIN_USER", "ciadmin");
        String pass = System.getenv().getOrDefault("WRMS_CI_ADMIN_PASS", "CiAdmin#Ocr2026!");
        try {
            new ContainerOcrAcceptanceRunner(baseUrl, user, pass).runAll();
        } catch (Throwable t) {
            System.out.println("RUNNER_FAILURE=" + t.getClass().getName() + ": " + t.getMessage());
            t.printStackTrace(System.out);
            if (t instanceof Exception e) throw e;
            throw new RuntimeException(t);
        }
    }

    public void runAll() throws Exception {
        verifyPublicHealth();
        verifyUnauthorizedRejected();
        authenticateAdmin();
        verifyCapabilities();
        verifyCsvRegression();
        verifyDigitalPdfRegression();
        verifyCleanPngWithConfirmAndRollback();
        verifyCleanJpg();
        verifyExifRotatedJpeg();
        verifyPixelRotatedPngOsd();
        verifySinglePageScannedPdf();
        verifyMultiPageScannedPdf();
        verifyMixedHybridPdf();
        verifyNoisyLowQualityPngBlocked();
        verifyMixedPdfUnreadablePageBlocked();
        verifyTwoConcurrentOcrUploads();
        System.out.println("PHASE13_CONTAINER_ACCEPTANCE_ALL_PASSED=true");
    }

    private void verifyPublicHealth() throws Exception {
        HttpResponse<String> resp = get("/api/public/health", false);
        assertStatus(resp, 200, "publicHealth");
        JsonNode json = MAPPER.readTree(resp.body());
        assertTrue("HEALTHY".equals(json.path("overallStatus").asText()),
                "Expected HEALTHY public health, got: " + resp.body());
        System.out.println("PUBLIC_HEALTH_OK=" + resp.body());
    }

    private void verifyUnauthorizedRejected() throws Exception {
        HttpResponse<String> resp = get("/api/admin/roster-imports/capabilities", false);
        int code = resp.statusCode();
        assertTrue(code == 401 || code == 403,
                "Expected 401/403 for unauthenticated capabilities call, got: " + code);
        System.out.println("RBAC_UNAUTHENTICATED_STATUS=" + code);
    }

    private void authenticateAdmin() throws Exception {
        String payload = MAPPER.writeValueAsString(Map.of("username", adminUser, "password", adminPass));
        HttpResponse<String> resp = postJson("/api/auth/login", payload, false);
        assertStatus(resp, 200, "adminLogin");
        JsonNode json = MAPPER.readTree(resp.body());
        jwtToken = json.path("token").asText();
        assertTrue(jwtToken != null && !jwtToken.isBlank(), "Admin login returned empty JWT");
        System.out.println("ADMIN_LOGIN_OK=true user=" + json.path("user").path("username").asText());
    }

    private void verifyCapabilities() throws Exception {
        HttpResponse<String> resp = get("/api/admin/roster-imports/capabilities", true);
        assertStatus(resp, 200, "capabilities");
        JsonNode json = MAPPER.readTree(resp.body());
        assertTrue(json.path("ocrAvailable").asBoolean(false), "Expected ocrAvailable=true, got: " + resp.body());
        assertTrue("Tesseract OCR".equals(json.path("ocrEngineName").asText()), "Unexpected ocrEngineName");
        assertTrue(!json.path("aiVisionEnabled").asBoolean(true), "aiVisionEnabled must remain false");
        System.out.println("CAPABILITIES_JSON=" + resp.body());
    }

    private void verifyCsvRegression() throws Exception {
        String csv = "Emp Code,Employee Name,2019-01-07,2019-01-08\n"
                + "EMP001,Rajat Maurya,M,G\n";
        long start = System.currentTimeMillis();
        JsonNode batch = uploadBytes("ci_regression.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8), "CI CSV regression");
        long elapsed = System.currentTimeMillis() - start;
        assertTrue("CSV".equals(batch.path("sourceFormat").asText()), "Expected CSV sourceFormat");
        assertTrue("CSV_PARSER".equals(batch.path("extractionMethod").asText()), "Expected CSV_PARSER");
        confirmAndRollback(batch, 2, "CI CSV regression rollback");
        System.out.println("CASE_CSV_REGRESSION=PASSED durationMs=" + elapsed);
    }

    private void verifyDigitalPdfRegression() throws Exception {
        byte[] pdf = createDigitalPdf(new String[]{
                "Emp Code   Employee Name   2019-02-04   2019-02-05",
                "EMP002     Prachi Mishra   E            OFF"
        });
        long start = System.currentTimeMillis();
        JsonNode batch = uploadBytes("ci_digital.pdf", "application/pdf", pdf, "CI Digital PDF regression");
        long elapsed = System.currentTimeMillis() - start;
        assertTrue("PDF_TEXT".equals(batch.path("extractionMethod").asText()), "Expected PDF_TEXT");
        confirmAndRollback(batch, 2, "CI Digital PDF rollback");
        System.out.println("CASE_DIGITAL_PDF_REGRESSION=PASSED durationMs=" + elapsed);
    }

    private void verifyCleanPngWithConfirmAndRollback() throws Exception {
        String[] lines = new String[]{
                String.format("%-10s %-18s %-12s %-12s %-12s %-12s", "Emp Code", "Employee Name", "2020-01-06", "2020-01-07", "2020-01-08", "2020-01-09"),
                String.format("%-10s %-18s %-12s %-12s %-12s %-12s", "EMP001", "Rajat Maurya", "M", "G", "E", "OFF"),
                String.format("%-10s %-18s %-12s %-12s %-12s %-12s", "EMP002", "Prachi Mishra", "N", "WO", "M", "E")
        };
        byte[] png = renderRosterImage("png", lines, 1500, 360, false, false);
        long start = System.currentTimeMillis();
        JsonNode batch = uploadBytes("linux_clean_png.png", "image/png", png, "Linux PNG OCR");
        long elapsed = System.currentTimeMillis() - start;

        assertOcrPageExecuted(batch, 0);
        JsonNode rows = batch.path("extractedRoster").path("rows");
        assertTrue(rows.size() == 2, "PNG expected 2 rows, got " + rows.size());
        assertRowCells(rows.get(0), "EMP001", List.of("MORNING", "GENERAL", "EVENING", "OFF"));
        assertRowCells(rows.get(1), "EMP002", List.of("NIGHT", "OFF", "MORNING", "EVENING"));
        logOcrCase("PNG_CLEAN", batch, elapsed, "EMP001:[M,G,E,OFF], EMP002:[N,WO,M,E]");
        confirmAndRollback(batch, 8, "Linux PNG confirm/rollback verified");
    }

    private void verifyCleanJpg() throws Exception {
        String[] lines = new String[]{
                String.format("%-10s %-18s %-12s %-12s", "Emp Code", "Employee Name", "2020-02-03", "2020-02-04"),
                String.format("%-10s %-18s %-12s %-12s", "EMP001", "Rajat Maurya", "M", "N")
        };
        byte[] jpg = renderRosterImage("jpg", lines, 1200, 260, false, false);
        long start = System.currentTimeMillis();
        JsonNode batch = uploadBytes("linux_clean_jpg.jpg", "image/jpeg", jpg, "Linux JPG OCR");
        long elapsed = System.currentTimeMillis() - start;

        assertTrue("JPG".equals(batch.path("sourceFormat").asText()), "Expected JPG sourceFormat");
        assertOcrPageExecuted(batch, 0);
        JsonNode rows = batch.path("extractedRoster").path("rows");
        assertTrue(rows.size() == 1, "JPG expected 1 row, got " + rows.size());
        assertRowCells(rows.get(0), "EMP001", List.of("MORNING", "NIGHT"));
        logOcrCase("JPG_CLEAN", batch, elapsed, "EMP001:[M,N]");
    }

    private void verifyExifRotatedJpeg() throws Exception {
        String[] lines = new String[]{
                String.format("%-10s %-18s %-12s %-12s", "Emp Code", "Employee Name", "2020-03-02", "2020-03-03"),
                String.format("%-10s %-18s %-12s %-12s", "EMP001", "Rajat Maurya", "G", "E")
        };
        BufferedImage rotated270 = rotateImage(drawRosterBitmap(lines, 1200, 260, false, false), 270);
        byte[] exifJpeg = writeJpegWithExifOrientation(rotated270, 6);
        long start = System.currentTimeMillis();
        JsonNode batch = uploadBytes("linux_exif6.jpeg", "image/jpeg", exifJpeg, "Linux EXIF rotated JPEG OCR");
        long elapsed = System.currentTimeMillis() - start;

        assertOcrPageExecuted(batch, 0);
        JsonNode rows = batch.path("extractedRoster").path("rows");
        assertTrue(rows.size() == 1, "EXIF JPEG expected 1 row, got " + rows.size());
        assertRowCells(rows.get(0), "EMP001", List.of("GENERAL", "EVENING"));
        logOcrCase("JPEG_EXIF6_ROTATED", batch, elapsed, "EMP001:[G,E]");
    }

    private void verifyPixelRotatedPngOsd() throws Exception {
        String[] lines = new String[]{
                String.format("%-10s %-18s %-12s %-12s", "Emp Code", "Employee Name", "2020-03-09", "2020-03-10"),
                String.format("%-10s %-18s %-12s %-12s", "EMP001", "Rajat Maurya", "M", "OFF")
        };
        BufferedImage rotated = rotateImage(drawRosterBitmap(lines, 1200, 260, false, false), 270);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(rotated, "png", baos);
        long start = System.currentTimeMillis();
        JsonNode batch = uploadBytes("linux_pixel_rotated_osd.png", "image/png", baos.toByteArray(), "Linux OSD rotated PNG");
        long elapsed = System.currentTimeMillis() - start;

        assertOcrPageExecuted(batch, 0);
        JsonNode rows = batch.path("extractedRoster").path("rows");
        assertTrue(rows.size() == 1, "OSD PNG expected 1 row, got " + rows.size());
        assertRowCells(rows.get(0), "EMP001", List.of("MORNING", "OFF"));
        logOcrCase("PNG_PIXEL_ROTATED_OSD", batch, elapsed, "EMP001:[M,OFF]");
    }

    private void verifySinglePageScannedPdf() throws Exception {
        byte[] pdf = createScannedPdf(Collections.singletonList(
                drawRosterBitmap(new String[]{
                        String.format("%-10s %-18s %-12s %-12s", "Emp Code", "Employee Name", "2020-04-13", "2020-04-14"),
                        String.format("%-10s %-18s %-12s %-12s", "EMP001", "Rajat Maurya", "M", "G")
                }, 1200, 260, false, false)
        ));
        long start = System.currentTimeMillis();
        JsonNode batch = uploadBytes("linux_single_scanned.pdf", "application/pdf", pdf, "Linux single-page scanned PDF");
        long elapsed = System.currentTimeMillis() - start;

        assertTrue("OCR".equals(batch.path("extractionMethod").asText()), "Expected OCR extractionMethod");
        JsonNode meta = batch.path("extractedRoster").path("sourceMetadata");
        assertTrue(meta.path("totalPages").asInt() == 1 && meta.path("scannedPages").asInt() == 1, "Expected 1 scanned page");
        assertOcrPageExecuted(batch, 0);
        JsonNode rows = batch.path("extractedRoster").path("rows");
        assertTrue(rows.size() == 1, "Single scanned PDF expected 1 row");
        assertRowCells(rows.get(0), "EMP001", List.of("MORNING", "GENERAL"));
        logOcrCase("PDF_SINGLE_SCANNED", batch, elapsed, "EMP001:[M,G]");
    }

    private void verifyMultiPageScannedPdf() throws Exception {
        byte[] pdf = createScannedPdf(List.of(
                drawRosterBitmap(new String[]{
                        String.format("%-10s %-18s %-12s", "Emp Code", "Employee Name", "2020-05-04"),
                        String.format("%-10s %-18s %-12s", "EMP001", "Rajat Maurya", "M")
                }, 1200, 260, false, false),
                drawRosterBitmap(new String[]{
                        String.format("%-10s %-18s %-12s", "Emp Code", "Employee Name", "2020-05-05"),
                        String.format("%-10s %-18s %-12s", "EMP001", "Rajat Maurya", "OFF")
                }, 1200, 260, false, false),
                drawRosterBitmap(new String[]{
                        String.format("%-10s %-18s %-12s", "Emp Code", "Employee Name", "2020-05-06"),
                        String.format("%-10s %-18s %-12s", "EMP001", "Rajat Maurya", "E")
                }, 1200, 260, false, false)
        ));
        long start = System.currentTimeMillis();
        JsonNode batch = uploadBytes("linux_multi_scanned_3p.pdf", "application/pdf", pdf, "Linux 3-page scanned PDF");
        long elapsed = System.currentTimeMillis() - start;

        assertTrue("OCR".equals(batch.path("extractionMethod").asText()), "Expected OCR method");
        JsonNode meta = batch.path("extractedRoster").path("sourceMetadata");
        assertTrue(meta.path("totalPages").asInt() == 3 && meta.path("scannedPages").asInt() == 3, "Expected 3 scanned pages");
        for (int p = 0; p < 3; p++) {
            assertOcrPageExecuted(batch, p);
        }
        JsonNode rows = batch.path("extractedRoster").path("rows");
        assertTrue(rows.size() == 3, "3-page scanned PDF expected 3 rows, got " + rows.size());
        assertRowCells(rows.get(0), "EMP001", List.of("MORNING"));
        assertRowCells(rows.get(1), "EMP001", List.of("OFF"));
        assertRowCells(rows.get(2), "EMP001", List.of("EVENING"));
        logOcrCase("PDF_MULTI_SCANNED_3P", batch, elapsed, "P1=M, P2=OFF, P3=E");
    }

    private void verifyMixedHybridPdf() throws Exception {
        byte[] pdf = createMixedDigitalPlusScannedPdf(
                new String[]{
                        "Emp Code   Employee Name   2020-06-01",
                        "EMP001     Rajat Maurya    G"
                },
                drawRosterBitmap(new String[]{
                        String.format("%-10s %-18s %-12s", "Emp Code", "Employee Name", "2020-06-02"),
                        String.format("%-10s %-18s %-12s", "EMP001", "Rajat Maurya", "N")
                }, 1200, 260, false, false)
        );
        long start = System.currentTimeMillis();
        JsonNode batch = uploadBytes("linux_mixed_hybrid.pdf", "application/pdf", pdf, "Linux hybrid PDF");
        long elapsed = System.currentTimeMillis() - start;

        assertTrue("HYBRID_PDF".equals(batch.path("extractionMethod").asText()), "Expected HYBRID_PDF");
        JsonNode pages = batch.path("extractedRoster").path("sourcePages");
        assertTrue("PDF_TEXT".equals(pages.get(0).path("extractionMethod").asText()), "Page 1 must be PDF_TEXT");
        assertTrue("OCR".equals(pages.get(1).path("extractionMethod").asText()), "Page 2 must be OCR");
        assertOcrPageExecuted(batch, 1);

        JsonNode rows = batch.path("extractedRoster").path("rows");
        assertTrue(rows.size() == 2, "Hybrid PDF expected 2 rows, got " + rows.size());
        assertRowCells(rows.get(0), "EMP001", List.of("GENERAL"));
        assertRowCells(rows.get(1), "EMP001", List.of("NIGHT"));
        logOcrCase("PDF_MIXED_HYBRID", batch, elapsed, "P1(PDF_TEXT)=G, P2(OCR)=N");
    }

    private void verifyNoisyLowQualityPngBlocked() throws Exception {
        byte[] noisy = renderRosterImage("png", new String[]{
                "Emp Code   Employee Name      2020-04-06   2020-04-07",
                "UNKNOWN99  Blurry Alias       Z9           L"
        }, 900, 220, true, false);
        long start = System.currentTimeMillis();
        JsonNode batch = uploadBytes("linux_noisy_low_quality.png", "image/png", noisy, "Linux noisy image");
        long elapsed = System.currentTimeMillis() - start;

        long id = batch.path("id").asLong();
        long ver = batch.path("version").asLong();
        JsonNode val = validateBatch(id);
        assertTrue(!val.path("canConfirm").asBoolean(true), "Noisy image must NOT allow confirmation");
        HttpResponse<String> conf = postJson("/api/admin/roster-imports/" + id + "/confirm",
                "{\"expectedVersion\":" + ver + ",\"acknowledgeWarnings\":true}", true);
        assertStatus(conf, 400, "noisyConfirmBlocked");
        logOcrCase("PNG_NOISY_BLOCKED", batch, elapsed, "canConfirm=false, confirmHttp=400");
    }

    private void verifyMixedPdfUnreadablePageBlocked() throws Exception {
        byte[] partialBad = createMixedDigitalPlusScannedPdf(
                new String[]{
                        "Emp Code   Employee Name   2020-07-06",
                        "EMP001     Rajat Maurya    M"
                },
                drawRosterBitmap(new String[]{""}, 500, 200, true, true)
        );
        long start = System.currentTimeMillis();
        JsonNode batch = uploadBytes("linux_mixed_unreadable_p2.pdf", "application/pdf", partialBad, "Linux incomplete PDF");
        long elapsed = System.currentTimeMillis() - start;

        JsonNode page2 = batch.path("extractedRoster").path("sourcePages").get(1);
        assertTrue(page2 != null && page2.path("ocrExecuted").asBoolean(false), "Page 2 OCR must have executed");
        int p2Rows = page2.path("extractedRowCount").asInt(-1);
        assertTrue(p2Rows >= 0, "Page 2 source diagnostic summary must be preserved");

        long id = batch.path("id").asLong();
        long ver = batch.path("version").asLong();
        JsonNode val = validateBatch(id);
        assertTrue(!val.path("canConfirm").asBoolean(true), "Incomplete PDF must NOT allow confirmation");
        assertTrue(val.path("errorCount").asInt() >= 1, "Expected >= 1 validation error");

        HttpResponse<String> conf = postJson("/api/admin/roster-imports/" + id + "/confirm",
                "{\"expectedVersion\":" + ver + ",\"acknowledgeWarnings\":true}", true);
        assertStatus(conf, 400, "incompletePdfConfirmBlocked");
        JsonNode latest = MAPPER.readTree(get("/api/admin/roster-imports/" + id, true).body());
        assertTrue("PENDING_REVIEW".equals(latest.path("status").asText()), "Status must stay PENDING_REVIEW");
        assertTrue(latest.path("importedAssignmentsCount").asInt(-1) == 0, "Zero partial writes allowed");
        logOcrCase("PDF_MIXED_UNREADABLE_P2_BLOCKED", batch, elapsed,
                "p2Ocr=true, p2Rows=" + p2Rows + ", canConfirm=false, confirmHttp=400, status=PENDING_REVIEW");
    }

    private void verifyTwoConcurrentOcrUploads() throws Exception {
        byte[] imgA = renderRosterImage("png", new String[]{
                String.format("%-10s %-18s %-12s", "Emp Code", "Employee Name", "2020-08-03"),
                String.format("%-10s %-18s %-12s", "EMP001", "Rajat Maurya", "M")
        }, 1200, 260, false, false);
        byte[] imgB = renderRosterImage("png", new String[]{
                String.format("%-10s %-18s %-12s", "Emp Code", "Employee Name", "2020-08-04"),
                String.format("%-10s %-18s %-12s", "EMP002", "Prachi Mishra", "E")
        }, 1200, 260, false, false);

        long start = System.currentTimeMillis();
        CompletableFuture<JsonNode> f1 = CompletableFuture.supplyAsync(() -> {
            try {
                return uploadBytes("concurrent_a.png", "image/png", imgA, "Concurrent A");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        CompletableFuture<JsonNode> f2 = CompletableFuture.supplyAsync(() -> {
            try {
                return uploadBytes("concurrent_b.png", "image/png", imgB, "Concurrent B");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        JsonNode b1 = f1.get();
        JsonNode b2 = f2.get();
        long elapsed = System.currentTimeMillis() - start;

        assertOcrPageExecuted(b1, 0);
        assertOcrPageExecuted(b2, 0);
        assertTrue(b1.path("extractedRoster").path("rows").size() == 1, "Concurrent A expected 1 row");
        assertTrue(b2.path("extractedRoster").path("rows").size() == 1, "Concurrent B expected 1 row");
        System.out.println("CONCURRENT_2_UPLOADS=PASSED totalElapsedMs=" + elapsed
                + " batchA=" + b1.path("batchCode").asText() + " batchB=" + b2.path("batchCode").asText());
    }

    private void confirmAndRollback(JsonNode batch, int expectedAssignments, String reason) throws Exception {
        long id = batch.path("id").asLong();
        long ver = batch.path("version").asLong();
        JsonNode val = validateBatch(id);
        assertTrue(val.path("canConfirm").asBoolean(false),
                "Expected canConfirm=true for batch " + id + ", got errors=" + val.path("errorCount"));
        assertTrue(val.path("plannedAssignmentsCount").asInt() == expectedAssignments,
                "Expected plannedAssignmentsCount=" + expectedAssignments + ", got " + val.path("plannedAssignmentsCount"));

        HttpResponse<String> confResp = postJson("/api/admin/roster-imports/" + id + "/confirm",
                "{\"expectedVersion\":" + ver + ",\"confirmationNotes\":\"Phase 13 CI verify\",\"acknowledgeWarnings\":true}", true);
        assertStatus(confResp, 200, "confirm");
        JsonNode confirmed = MAPPER.readTree(confResp.body());
        assertTrue("IMPORTED".equals(confirmed.path("status").asText()), "Expected IMPORTED status");
        assertTrue(confirmed.path("importedAssignmentsCount").asInt() == expectedAssignments, "Imported assignment count mismatch");

        long verAfter = confirmed.path("version").asLong();
        HttpResponse<String> rbResp = postJson("/api/admin/roster-imports/" + id + "/rollback",
                MAPPER.writeValueAsString(Map.of("expectedVersion", verAfter, "reason", reason)), true);
        assertStatus(rbResp, 200, "rollback");
        JsonNode rolledBack = MAPPER.readTree(rbResp.body());
        assertTrue("ROLLED_BACK".equals(rolledBack.path("status").asText()), "Expected ROLLED_BACK status");
    }

    private void assertOcrPageExecuted(JsonNode batch, int pageIdx) {
        assertTrue(batch.path("extractedRoster").path("sourceMetadata").path("ocrAvailable").asBoolean(false),
                "Expected sourceMetadata.ocrAvailable=true");
        JsonNode page = batch.path("extractedRoster").path("sourcePages").get(pageIdx);
        assertTrue(page != null && page.path("ocrExecuted").asBoolean(false),
                "Expected sourcePages[" + pageIdx + "].ocrExecuted=true");
    }

    private void assertRowCells(JsonNode row, String expectedEmpCode, List<String> expectedShifts) {
        String matchedCode = row.path("employeeMatch").path("matchedEmployeeCode").asText("");
        if (matchedCode.isBlank()) {
            matchedCode = row.path("rawEmployeeCode").asText("");
        }
        assertTrue(expectedEmpCode.equalsIgnoreCase(matchedCode.trim()),
                "Expected employee " + expectedEmpCode + ", got '" + matchedCode + "'");
        JsonNode cells = row.path("cells");
        assertTrue(cells.size() == expectedShifts.size(),
                "Expected " + expectedShifts.size() + " cells for " + expectedEmpCode + ", got " + cells.size());
        for (int i = 0; i < expectedShifts.size(); i++) {
            String actual = cells.get(i).path("normalizedShift").asText("");
            assertTrue(expectedShifts.get(i).equals(actual),
                    "Expected shift[" + i + "]=" + expectedShifts.get(i) + ", got '" + actual + "'");
        }
    }

    private void logOcrCase(String label, JsonNode batch, long elapsedMs, String summary) {
        JsonNode er = batch.path("extractedRoster");
        JsonNode meta = er.path("sourceMetadata");
        JsonNode val = er.path("validationResult");
        StringBuilder extracted = new StringBuilder();
        for (JsonNode row : er.path("rows")) {
            if (extracted.length() > 0) extracted.append("; ");
            extracted.append(row.path("employeeMatch").path("matchedEmployeeCode").asText(row.path("rawEmployeeCode").asText("?")))
                    .append(":[");
            JsonNode cells = row.path("cells");
            for (int i = 0; i < cells.size(); i++) {
                if (i > 0) extracted.append(",");
                extracted.append(cells.get(i).path("normalizedShift").asText("?"));
            }
            extracted.append("]");
        }
        System.out.println("LINUX_OCR_CASE [" + label + "] method=" + batch.path("extractionMethod").asText()
                + " conf=" + meta.path("overallConfidence").asText("N/A")
                + " score=" + meta.path("confidenceScore").asDouble(0.0)
                + " rows=" + er.path("rows").size()
                + " validCells=" + val.path("validCells").asInt() + "/" + val.path("totalCells").asInt()
                + " errs=" + val.path("errorCount").asInt()
                + " warns=" + val.path("warningCount").asInt()
                + " durationMs=" + elapsedMs
                + " expected={" + summary + "}"
                + " extracted={" + extracted + "}");
    }

    private JsonNode validateBatch(long id) throws Exception {
        HttpResponse<String> resp = postJson("/api/admin/roster-imports/" + id + "/validate", "", true);
        assertStatus(resp, 200, "validate");
        return MAPPER.readTree(resp.body());
    }

    private JsonNode uploadBytes(String filename, String contentType, byte[] bytes, String notes) throws Exception {
        String boundary = "----WrmsCiBoundary" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        writeStr(body, "--" + boundary + "\r\n");
        writeStr(body, "Content-Disposition: form-data; name=\"notes\"\r\n\r\n" + notes + "\r\n");
        writeStr(body, "--" + boundary + "\r\n");
        writeStr(body, "Content-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\n");
        writeStr(body, "Content-Type: " + contentType + "\r\n\r\n");
        body.write(bytes);
        writeStr(body, "\r\n--" + boundary + "--\r\n");

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/admin/roster-imports/upload"))
                .timeout(Duration.ofSeconds(60))
                .header("Authorization", "Bearer " + jwtToken)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        assertStatus(resp, 201, "upload(" + filename + ")");
        return MAPPER.readTree(resp.body());
    }

    private HttpResponse<String> get(String path, boolean auth) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(30))
                .GET();
        if (auth) b.header("Authorization", "Bearer " + jwtToken);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postJson(String path, String json, boolean auth) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json == null ? "" : json));
        if (auth) b.header("Authorization", "Bearer " + jwtToken);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void writeStr(ByteArrayOutputStream out, String s) throws IOException {
        out.write(s.getBytes(StandardCharsets.UTF_8));
    }

    private static void assertStatus(HttpResponse<String> resp, int expected, String label) {
        if (resp.statusCode() != expected) {
            throw new AssertionError(label + " expected HTTP " + expected + " but got "
                    + resp.statusCode() + ": " + resp.body());
        }
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }

    private static BufferedImage drawRosterBitmap(String[] lines, int w, int h, boolean noisy, boolean blankGarbled) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        if (!blankGarbled) {
            g.setColor(noisy ? new Color(110, 110, 110) : Color.BLACK);
            g.setFont(new Font(Font.MONOSPACED, noisy ? Font.PLAIN : Font.BOLD, noisy ? 14 : 24));
            int y = 70;
            for (String line : lines) {
                g.drawString(line, 40, y);
                y += (noisy ? 36 : 70);
            }
        }
        if (noisy) {
            Random rnd = new Random(42L);
            for (int i = 0; i < (w * h) / 25; i++) {
                int rx = rnd.nextInt(w);
                int ry = rnd.nextInt(h);
                g.setColor(rnd.nextBoolean() ? Color.LIGHT_GRAY : Color.GRAY);
                g.fillRect(rx, ry, 2, 2);
            }
        }
        g.dispose();
        return img;
    }

    private static byte[] renderRosterImage(String format, String[] lines, int w, int h, boolean noisy, boolean blankGarbled) throws Exception {
        BufferedImage img = drawRosterBitmap(lines, w, h, noisy, blankGarbled);
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            ImageIO.write(img, format, baos);
            return baos.toByteArray();
        }
    }

    private static BufferedImage rotateImage(BufferedImage src, int degrees) {
        int w = src.getWidth();
        int h = src.getHeight();
        BufferedImage dest = new BufferedImage(h, w, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = dest.createGraphics();
        AffineTransform tx = new AffineTransform();
        if (degrees == 270) {
            tx.translate(0, w);
            tx.rotate(3 * Math.PI / 2);
        } else if (degrees == 90) {
            tx.translate(h, 0);
            tx.rotate(Math.PI / 2);
        }
        g.drawImage(src, tx, null);
        g.dispose();
        return dest;
    }

    private static byte[] writeJpegWithExifOrientation(BufferedImage image, int orientation) throws Exception {
        ByteArrayOutputStream rawJpeg = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", rawJpeg);
        byte[] jpeg = rawJpeg.toByteArray();

        ByteBuffer tiff = ByteBuffer.allocate(26).order(ByteOrder.LITTLE_ENDIAN);
        tiff.put((byte) 'I').put((byte) 'I');
        tiff.putShort((short) 42);
        tiff.putInt(8);
        tiff.putShort((short) 1);
        tiff.putShort((short) 0x0112);
        tiff.putShort((short) 3);
        tiff.putInt(1);
        tiff.putShort((short) orientation);
        tiff.putShort((short) 0);
        tiff.putInt(0);

        byte[] tiffBytes = tiff.array();
        int segLen = 2 + 6 + tiffBytes.length;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(jpeg, 0, 2);
        out.write(0xFF);
        out.write(0xE1);
        out.write((segLen >> 8) & 0xFF);
        out.write(segLen & 0xFF);
        out.write(new byte[]{'E', 'x', 'i', 'f', 0, 0});
        out.write(tiffBytes);
        out.write(jpeg, 2, jpeg.length - 2);
        return out.toByteArray();
    }

    private static byte[] createDigitalPdf(String[] lines) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            PDPage p = new PDPage(PDRectangle.A4);
            doc.addPage(p);
            try (PDPageContentStream cs = new PDPageContentStream(doc, p)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.COURIER), 10);
                float y = 760;
                for (String line : lines) {
                    cs.newLineAtOffset(40, y);
                    cs.showText(line);
                    cs.newLineAtOffset(-40, -y);
                    y -= 18;
                }
                cs.endText();
            }
            doc.save(baos);
            return baos.toByteArray();
        }
    }

    private static byte[] createScannedPdf(List<BufferedImage> images) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            for (BufferedImage img : images) {
                PDPage page = new PDPage(new PDRectangle(img.getWidth(), img.getHeight()));
                doc.addPage(page);
                PDImageXObject pdImg = LosslessFactory.createFromImage(doc, img);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.drawImage(pdImg, 0, 0, img.getWidth(), img.getHeight());
                }
            }
            doc.save(baos);
            return baos.toByteArray();
        }
    }

    private static byte[] createMixedDigitalPlusScannedPdf(String[] p1Lines, BufferedImage p2Image) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            PDPage p1 = new PDPage(PDRectangle.A4);
            doc.addPage(p1);
            try (PDPageContentStream cs = new PDPageContentStream(doc, p1)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.COURIER), 10);
                float y = 760;
                for (String line : p1Lines) {
                    cs.newLineAtOffset(40, y);
                    cs.showText(line);
                    cs.newLineAtOffset(-40, -y);
                    y -= 18;
                }
                cs.endText();
            }

            PDPage p2 = new PDPage(new PDRectangle(p2Image.getWidth(), p2Image.getHeight()));
            doc.addPage(p2);
            PDImageXObject pdImg = LosslessFactory.createFromImage(doc, p2Image);
            try (PDPageContentStream cs2 = new PDPageContentStream(doc, p2)) {
                cs2.drawImage(pdImg, 0, 0, p2Image.getWidth(), p2Image.getHeight());
            }
            doc.save(baos);
            return baos.toByteArray();
        }
    }
}
