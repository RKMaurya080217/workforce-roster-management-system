package com.weeklyroster.rosterimport.ocr;

import com.sun.jna.Pointer;
import com.sun.jna.ptr.PointerByReference;
import com.weeklyroster.rosterimport.validation.ImportConfidenceLevel;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import net.sourceforge.tess4j.ITessAPI;
import net.sourceforge.tess4j.TessAPI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * In-process Tess4J (Tesseract 5.3.4 / JNA) OCR adapter.
 * Uses bundled tessdata resources from the Tess4J Maven dependency extracted safely to a writable
 * temp directory, avoiding any mandatory external OS binary install on Windows.
 * On Linux, compatible system native libraries (libtesseract5, liblept5, libgomp1) must be present
 * in the container/OS image. Never fabricates OCR output when unavailable.
 */
@Component
public class TesseractOcrEngine implements OcrEngine {

    private static final Logger log = LoggerFactory.getLogger(TesseractOcrEngine.class);
    private static final String ENGINE_NAME = "Tesseract OCR";
    private static final String BUNDLED_TESSDATA_PREFIX = "tessdata/";
    private static final Path DEFAULT_EXTRACTED_TESSDATA_DIR =
            Path.of(System.getProperty("java.io.tmpdir"), "wrms-tessdata").toAbsolutePath().normalize();

    private static final Pattern SAFE_LANGUAGE_PATTERN = Pattern.compile("^[a-zA-Z0-9_]{2,16}(\\+[a-zA-Z0-9_]{2,16})*$");
    private static final Object TESSDATA_LOCK = new Object();

    private static final ExecutorService OCR_EXECUTOR = new ThreadPoolExecutor(
            1,
            4,
            60L,
            TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(16),
            r -> {
                Thread t = new Thread(r, "wrms-tess4j-worker");
                t.setDaemon(true);
                return t;
            },
            new ThreadPoolExecutor.AbortPolicy()
    );

    private final String configuredExecutable;
    private final String configuredTessdataDir;
    private final String language;
    private final boolean validLanguageConfig;
    private final boolean validTessdataDirConfig;
    private final boolean validExecutableConfig;
    private final int timeoutSeconds;

    private volatile Boolean cachedAvailable;
    private volatile Path cachedTessdataDir;
    private volatile String cachedUnavailableReason;

    @Autowired
    public TesseractOcrEngine(
            @Value("${wrms.import.ocr.tesseract-path:}") String configuredExecutable,
            @Value("${wrms.import.ocr.tessdata-dir:}") String configuredTessdataDir,
            @Value("${wrms.import.ocr.language:eng}") String language,
            @Value("${wrms.import.ocr.timeout-seconds:20}") int timeoutSeconds) {
        this.configuredExecutable = configuredExecutable != null ? configuredExecutable.trim() : "";
        this.configuredTessdataDir = configuredTessdataDir != null ? configuredTessdataDir.trim() : "";
        String rawLang = (language == null || language.isBlank()) ? "eng" : language.trim();
        this.validLanguageConfig = SAFE_LANGUAGE_PATTERN.matcher(rawLang).matches();
        this.language = this.validLanguageConfig ? rawLang : "eng";
        this.validTessdataDirConfig = this.configuredTessdataDir.isBlank() || isSafeDirectoryPath(this.configuredTessdataDir);
        // Preserve legacy wrms.import.ocr.tesseract-path validation: when explicitly supplied,
        // it must point to a safe, existing tesseract binary (used by tests/ops to disable OCR cleanly).
        this.validExecutableConfig = this.configuredExecutable.isBlank() || isValidExplicitExecutablePath(this.configuredExecutable);
        this.timeoutSeconds = Math.max(5, Math.min(timeoutSeconds, 120));
    }

    @Override
    public boolean isAvailable() {
        Boolean cached = cachedAvailable;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            if (cachedAvailable != null) {
                return cachedAvailable;
            }
            boolean ok = probeAvailability();
            cachedAvailable = ok;
            return ok;
        }
    }

    @Override
    public String getEngineName() {
        return ENGINE_NAME;
    }

    @Override
    public String getStatusMessage() {
        if (isAvailable()) {
            return "Local Tesseract OCR engine (Tess4J) detected and ready (language: " + language + ").";
        }
        String reason = cachedUnavailableReason;
        if (reason != null && !reason.isBlank()) {
            return reason;
        }
        return "Local Tesseract OCR (Tess4J) is unavailable or misconfigured on this server. "
                + "CSV, XLS, XLSX, and digital text-based PDFs work immediately; "
                + "screenshots (JPG/PNG) and scanned PDFs require compatible native Tesseract libraries and tessdata.";
    }

    @Override
    public List<String> getSetupInstructions() {
        if (isAvailable()) {
            return List.of();
        }
        return List.of(
                "Windows Dev: Tess4J bundles Windows x64 native libraries and tessdata via Maven; ensure no invalid wrms.import.ocr.tesseract-path or tessdata-dir override is set.",
                "Linux / Docker Production: Use Ubuntu 24.04 (eclipse-temurin:17-jre-noble) with libtesseract5, liblept5, and libgomp1 (plus libtesseract.so / libleptonica.so symlinks).",
                "Optional: Configure wrms.import.ocr.tessdata-dir if custom traineddata files are stored outside the bundled Tess4J resources."
        );
    }

    @Override
    public OcrResult recognizeImage(BufferedImage image, String sourceLabel) {
        if (image == null) {
            return OcrResult.unavailable(ENGINE_NAME, "Image bitmap is empty or unreadable.");
        }
        if (!isAvailable()) {
            return OcrResult.unavailable(ENGINE_NAME,
                    "Local OCR engine (Tesseract) is not available or misconfigured on this server. No OCR extraction was performed.");
        }
        Path tessdataDir = cachedTessdataDir;
        if (tessdataDir == null) {
            return OcrResult.unavailable(ENGINE_NAME, "OCR tessdata directory could not be initialized.");
        }

        Future<OcrResult> future;
        try {
            future = OCR_EXECUTOR.submit(() -> executeOcrWithOsd(image, tessdataDir, sourceLabel));
        } catch (RejectedExecutionException rex) {
            log.warn("OCR executor queue full while processing '{}': {}", sourceLabel, rex.getMessage());
            return OcrResult.unavailable(ENGINE_NAME, "OCR service is currently busy; please retry in a moment.");
        }

        try {
            return future.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException te) {
            future.cancel(true);
            log.warn("Tess4J OCR timed out after {} seconds for '{}'", timeoutSeconds, sourceLabel);
            return OcrResult.unavailable(ENGINE_NAME,
                    "OCR timed out after " + timeoutSeconds + " seconds while processing '" + sourceLabel + "'.");
        } catch (InterruptedException ie) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            return OcrResult.unavailable(ENGINE_NAME, "OCR execution was interrupted.");
        } catch (ExecutionException ee) {
            Throwable cause = ee.getCause() != null ? ee.getCause() : ee;
            log.warn("Tess4J OCR execution error for '{}': {}", sourceLabel, cause.getMessage());
            return OcrResult.unavailable(ENGINE_NAME, "OCR execution failed safely.");
        }
    }

    private OcrResult executeOcrWithOsd(BufferedImage image, Path tessdataDir, String sourceLabel) {
        GrayImage gray = toGrayImageBuffer(image);
        OcrResult initial = runSingleTsvPass(gray, tessdataDir, sourceLabel);
        if (Thread.currentThread().isInterrupted()) {
            return OcrResult.unavailable(ENGINE_NAME, "OCR execution was interrupted.");
        }
        if (initial.executed() && (initial.lines().isEmpty() || initial.averageConfidence() < 0.65d)) {
            int rotateCw = detectOsdRotationCw(gray, tessdataDir);
            if (rotateCw == 90 || rotateCw == 180 || rotateCw == 270) {
                int exifCode = (rotateCw == 90) ? 6 : (rotateCw == 180 ? 3 : 8);
                BufferedImage upright = ImageOrientationHelper.applyExifOrientation(image, exifCode);
                GrayImage uprightGray = toGrayImageBuffer(upright);
                OcrResult retried = runSingleTsvPass(uprightGray, tessdataDir, sourceLabel);
                if (retried.executed() && !retried.lines().isEmpty()
                        && retried.averageConfidence() > initial.averageConfidence()) {
                    return retried;
                }
            }
        }
        return initial;
    }

    private OcrResult runSingleTsvPass(GrayImage gray, Path tessdataDir, String sourceLabel) {
        TessAPI api = TessAPI.INSTANCE;
        ITessAPI.TessBaseAPI handle = api.TessBaseAPICreate();
        if (handle == null) {
            return OcrResult.unavailable(ENGINE_NAME, "Failed to allocate native Tesseract OCR handle.");
        }
        Pointer tsvPtr = null;
        try {
            int rc = api.TessBaseAPIInit3(handle, tessdataDir.toAbsolutePath().toString(), language);
            if (rc != 0) {
                log.warn("Tess4J init failed (code {}) for '{}' with tessdata={} lang={}",
                        rc, sourceLabel, tessdataDir, language);
                return OcrResult.unavailable(ENGINE_NAME,
                        "Local OCR engine failed to initialize language data (" + language + ").");
            }
            api.TessBaseAPISetPageSegMode(handle, ITessAPI.TessPageSegMode.PSM_SINGLE_BLOCK);
            api.TessBaseAPISetImage(handle, gray.buffer(), gray.width(), gray.height(), 1, gray.width());
            int recRc = api.TessBaseAPIRecognize(handle, null);
            if (recRc != 0) {
                log.warn("Tess4J recognize failed (code {}) for '{}'", recRc, sourceLabel);
                return OcrResult.unavailable(ENGINE_NAME,
                        "Local OCR engine failed while analyzing image (code " + recRc + ").");
            }
            tsvPtr = api.TessBaseAPIGetTsvText(handle, 0);
            String tsv = tsvPtr != null ? tsvPtr.getString(0, "UTF-8") : "";
            return parseTsvOutput(tsv);
        } catch (UnsatisfiedLinkError | NoClassDefFoundError linkErr) {
            log.warn("Tess4J native library error for '{}': {}", sourceLabel, linkErr.getMessage());
            return OcrResult.unavailable(ENGINE_NAME, "Local OCR native library is unavailable on this server.");
        } finally {
            if (tsvPtr != null) {
                try {
                    api.TessDeleteText(tsvPtr);
                } catch (Throwable ignored) {
                }
            }
            try {
                api.TessBaseAPIEnd(handle);
            } catch (Throwable ignored) {
            }
            try {
                api.TessBaseAPIDelete(handle);
            } catch (Throwable ignored) {
            }
        }
    }

    private int detectOsdRotationCw(GrayImage gray, Path tessdataDir) {
        if (!Files.isRegularFile(tessdataDir.resolve("osd.traineddata"))) {
            return 0;
        }
        TessAPI api = TessAPI.INSTANCE;
        ITessAPI.TessBaseAPI handle = api.TessBaseAPICreate();
        if (handle == null) {
            return 0;
        }
        PointerByReference scriptName = new PointerByReference();
        try {
            int rc = api.TessBaseAPIInit3(handle, tessdataDir.toAbsolutePath().toString(), "osd");
            if (rc != 0) {
                return 0;
            }
            api.TessBaseAPISetPageSegMode(handle, ITessAPI.TessPageSegMode.PSM_OSD_ONLY);
            api.TessBaseAPISetImage(handle, gray.buffer(), gray.width(), gray.height(), 1, gray.width());

            IntBuffer orientDeg = IntBuffer.allocate(1);
            FloatBuffer orientConf = FloatBuffer.allocate(1);
            FloatBuffer scriptConf = FloatBuffer.allocate(1);
            int ok = api.TessBaseAPIDetectOrientationScript(handle, orientDeg, orientConf, scriptName, scriptConf);
            if (ok != 0) {
                int deg = orientDeg.get(0);
                float conf = orientConf.get(0);
                // Tesseract CLI prints: Rotate = (360 - orient_deg) % 360 (CW degrees to make upright).
                int rotateCw = (360 - deg) % 360;
                log.debug("Tess4J OSD result: orientDeg={} rotateCw={} orientConf={}", deg, rotateCw, conf);
                if ((rotateCw == 90 || rotateCw == 180 || rotateCw == 270) && conf >= 1.2f) {
                    return rotateCw;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            // Do NOT call TessDeleteText on scriptName: Tesseract returns a static const char*.
            try {
                api.TessBaseAPIEnd(handle);
            } catch (Throwable ignored) {
            }
            try {
                api.TessBaseAPIDelete(handle);
            } catch (Throwable ignored) {
            }
        }
        return 0;
    }

    private boolean probeAvailability() {
        if (!validLanguageConfig) {
            cachedUnavailableReason = "Configured OCR language is invalid.";
            return false;
        }
        if (!validTessdataDirConfig) {
            cachedUnavailableReason = "Configured OCR tessdata directory is invalid or does not exist.";
            return false;
        }
        if (!validExecutableConfig) {
            cachedUnavailableReason = "Configured OCR executable path is invalid or unavailable.";
            return false;
        }

        Path tessdataDir;
        try {
            tessdataDir = resolveTessdataDirectory();
        } catch (Exception ex) {
            cachedUnavailableReason = "Failed to initialize OCR tessdata directory: " + ex.getMessage();
            log.warn("Tess4J tessdata initialization failed: {}", ex.getMessage());
            return false;
        }

        for (String langPart : language.split("\\+")) {
            Path trainedData = tessdataDir.resolve(langPart + ".traineddata");
            if (!Files.isRegularFile(trainedData)) {
                cachedUnavailableReason = "Missing OCR traineddata file: " + langPart + ".traineddata";
                log.warn("Tess4J missing traineddata file at {}", trainedData);
                return false;
            }
        }

        try {
            TessAPI api = TessAPI.INSTANCE;
            ITessAPI.TessBaseAPI handle = api.TessBaseAPICreate();
            if (handle == null) {
                cachedUnavailableReason = "Failed to allocate native Tesseract OCR instance.";
                return false;
            }
            try {
                int rc = api.TessBaseAPIInit3(handle, tessdataDir.toAbsolutePath().toString(), language);
                if (rc != 0) {
                    cachedUnavailableReason = "Native Tesseract initialization failed (code " + rc + ").";
                    log.warn("Tess4J probe init failed with code {} (tessdata={}, lang={})", rc, tessdataDir, language);
                    return false;
                }
            } finally {
                try {
                    api.TessBaseAPIEnd(handle);
                } catch (Throwable ignored) {
                }
                try {
                    api.TessBaseAPIDelete(handle);
                } catch (Throwable ignored) {
                }
            }
            cachedTessdataDir = tessdataDir;
            cachedUnavailableReason = null;
            log.info("Tess4J OCR engine initialized successfully (tessdata={}, lang={})", tessdataDir, language);
            return true;
        } catch (UnsatisfiedLinkError | NoClassDefFoundError | Exception ex) {
            cachedUnavailableReason = "Local Tesseract OCR native library (Tess4J) could not be loaded: " + ex.getMessage();
            log.warn("Tess4J native probe failed: {}", ex.getMessage());
            return false;
        }
    }

    private Path resolveTessdataDirectory() throws IOException {
        if (!configuredTessdataDir.isBlank()) {
            return Path.of(configuredTessdataDir).toAbsolutePath().normalize();
        }
        synchronized (TESSDATA_LOCK) {
            Files.createDirectories(DEFAULT_EXTRACTED_TESSDATA_DIR);
            Set<String> resourcesToExtract = new LinkedHashSet<>();
            for (String langPart : language.split("\\+")) {
                resourcesToExtract.add(langPart + ".traineddata");
            }
            resourcesToExtract.add("osd.traineddata");

            for (String filename : resourcesToExtract) {
                extractClasspathResourceIfMissing(BUNDLED_TESSDATA_PREFIX + filename, DEFAULT_EXTRACTED_TESSDATA_DIR.resolve(filename));
            }
            return DEFAULT_EXTRACTED_TESSDATA_DIR;
        }
    }

    private void extractClasspathResourceIfMissing(String resourcePath, Path target) throws IOException {
        if (Files.isRegularFile(target) && Files.size(target) > 0L) {
            return;
        }
        ClassLoader cl = TesseractOcrEngine.class.getClassLoader();
        try (InputStream in = cl.getResourceAsStream(resourcePath)) {
            if (in == null) {
                log.debug("Optional bundled tessdata resource not found on classpath: {}", resourcePath);
                return;
            }
            Path tmp = Files.createTempFile(target.getParent(), target.getFileName().toString() + ".", ".tmp");
            try {
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
                try {
                    Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                }
            }
        }
    }

    OcrResult parseTsvOutput(String tsv) {
        if (tsv == null || tsv.isBlank()) {
            return new OcrResult(true, ENGINE_NAME, List.of(), "", 0.0d, ImportConfidenceLevel.LOW,
                    "OCR executed cleanly but detected no readable text.");
        }

        Map<String, List<OcrTextWord>> wordsByLineKey = new LinkedHashMap<>();
        String[] rawLines = tsv.split("\\r?\\n");
        for (int i = 1; i < rawLines.length; i++) {
            String row = rawLines[i];
            if (row.isBlank()) {
                continue;
            }
            String[] cols = row.split("\\t", -1);
            if (cols.length < 12) {
                continue;
            }
            if (!"5".equals(cols[0].trim())) {
                continue;
            }
            String text = cols[11].trim();
            if (text.isEmpty()) {
                continue;
            }
            int left = parseIntSafe(cols[6], 0);
            int top = parseIntSafe(cols[7], 0);
            int width = parseIntSafe(cols[8], 0);
            int height = parseIntSafe(cols[9], 0);
            double confRaw = parseDoubleSafe(cols[10], -1.0d);
            double confNorm = confRaw < 0 ? 0.0d : Math.max(0.0d, Math.min(1.0d, confRaw / 100.0d));

            String lineKey = cols[1] + ":" + cols[2] + ":" + cols[3] + ":" + cols[4];
            wordsByLineKey.computeIfAbsent(lineKey, k -> new ArrayList<>())
                    .add(new OcrTextWord(text, left, top, width, height, confNorm));
        }

        List<OcrTextLine> lines = new ArrayList<>();
        StringBuilder fullText = new StringBuilder();
        double totalConf = 0.0d;
        int confCount = 0;
        int lineNum = 1;

        for (List<OcrTextWord> words : wordsByLineKey.values()) {
            words.sort(Comparator.comparingInt(OcrTextWord::left));
            StringBuilder lineText = new StringBuilder();
            double lineConfSum = 0.0d;
            int minTop = Integer.MAX_VALUE;
            for (OcrTextWord w : words) {
                if (lineText.length() > 0) {
                    lineText.append(' ');
                }
                lineText.append(w.text());
                lineConfSum += w.confidence();
                totalConf += w.confidence();
                confCount++;
                minTop = Math.min(minTop, w.top());
            }
            double avgLineConf = words.isEmpty() ? 0.0d : (lineConfSum / words.size());
            String txt = lineText.toString().trim();
            if (!txt.isEmpty()) {
                lines.add(new OcrTextLine(lineNum++, minTop == Integer.MAX_VALUE ? 0 : minTop, txt, avgLineConf, List.copyOf(words)));
                if (fullText.length() > 0) {
                    fullText.append('\n');
                }
                fullText.append(txt);
            }
        }

        double avgConf = confCount == 0 ? 0.0d : Math.round((totalConf / confCount) * 1000.0d) / 1000.0d;
        ImportConfidenceLevel level = lines.isEmpty() ? ImportConfidenceLevel.LOW : OcrResult.classifyConfidence(avgConf);
        String warn = lines.isEmpty()
                ? "OCR executed but extracted no readable lines; manual review required."
                : (level == ImportConfidenceLevel.LOW
                        ? "OCR confidence is LOW (" + Math.round(avgConf * 100) + "%); verify every extracted cell manually."
                        : null);
        return new OcrResult(true, ENGINE_NAME, List.copyOf(lines), fullText.toString(), avgConf, level, warn);
    }

    private boolean isValidExplicitExecutablePath(String candidate) {
        if (candidate == null || candidate.isBlank() || candidate.startsWith("-")
                || candidate.indexOf('\n') >= 0 || candidate.indexOf('\r') >= 0 || candidate.indexOf('\0') >= 0) {
            return false;
        }
        String lowerName;
        if (candidate.contains("\\") || candidate.contains("/")) {
            Path p;
            try {
                p = Path.of(candidate).normalize();
            } catch (Exception e) {
                return false;
            }
            if (!Files.isRegularFile(p) || p.getFileName() == null) {
                return false;
            }
            lowerName = p.getFileName().toString().toLowerCase(Locale.ROOT);
        } else {
            lowerName = candidate.toLowerCase(Locale.ROOT);
        }
        // Reject arbitrary non-tesseract binaries even if supplied via configuration
        return "tesseract".equals(lowerName) || "tesseract.exe".equals(lowerName);
    }

    private boolean isSafeDirectoryPath(String dir) {
        if (dir == null || dir.isBlank() || dir.startsWith("-")
                || dir.indexOf('\n') >= 0 || dir.indexOf('\r') >= 0 || dir.indexOf('\0') >= 0) {
            return false;
        }
        try {
            return Files.isDirectory(Path.of(dir).normalize());
        } catch (Exception e) {
            return false;
        }
    }

    private GrayImage toGrayImageBuffer(BufferedImage src) {
        int w = src.getWidth();
        int h = src.getHeight();
        BufferedImage grayImg = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = grayImg.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, w, h);
            g.drawImage(src, 0, 0, null);
        } finally {
            g.dispose();
        }
        byte[] pixels = ((DataBufferByte) grayImg.getRaster().getDataBuffer()).getData();
        ByteBuffer directBuf = ByteBuffer.allocateDirect(pixels.length);
        directBuf.put(pixels);
        directBuf.flip();
        return new GrayImage(directBuf, w, h);
    }

    private record GrayImage(ByteBuffer buffer, int width, int height) {
    }

    private int parseIntSafe(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    private double parseDoubleSafe(String s, double def) {
        try {
            return Double.parseDouble(s.trim());
        } catch (Exception e) {
            return def;
        }
    }
}
