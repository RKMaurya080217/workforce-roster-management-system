package com.weeklyroster.rosterimport.ocr;

import com.weeklyroster.rosterimport.validation.ImportConfidenceLevel;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Local Tesseract CLI OCR adapter.
 * Never installs external binaries automatically and never fabricates OCR output when unavailable.
 */
@Component
public class TesseractOcrEngine implements OcrEngine {

    private static final Logger log = LoggerFactory.getLogger(TesseractOcrEngine.class);
    private static final String ENGINE_NAME = "Tesseract OCR";
    private static final Pattern SAFE_LANGUAGE_PATTERN = Pattern.compile("^[a-zA-Z0-9_]{2,16}(\\+[a-zA-Z0-9_]{2,16})*$");
    private static final Pattern OSD_ROTATE_PATTERN = Pattern.compile("Rotate:\\s*(90|180|270)");
    private static final Pattern OSD_CONF_PATTERN = Pattern.compile("Orientation confidence:\\s*([0-9]+(?:\\.[0-9]+)?)");

    private final String configuredExecutable;
    private final String configuredTessdataDir;
    private final String language;
    private final boolean validLanguageConfig;
    private final int timeoutSeconds;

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
        this.timeoutSeconds = Math.max(5, Math.min(timeoutSeconds, 120));
    }

    @Override
    public boolean isAvailable() {
        return validLanguageConfig && resolveExecutable().isPresent();
    }

    @Override
    public String getEngineName() {
        return ENGINE_NAME;
    }

    @Override
    public String getStatusMessage() {
        if (isAvailable()) {
            return "Local Tesseract OCR engine detected and ready (language: " + language + ").";
        }
        return "Local Tesseract OCR is not installed or configured on this server. "
                + "CSV, XLS, XLSX, and digital text-based PDFs work immediately; "
                + "screenshots (JPG/PNG) and scanned PDFs require Tesseract installation.";
    }

    @Override
    public List<String> getSetupInstructions() {
        if (isAvailable()) {
            return List.of();
        }
        return List.of(
                "Windows Dev: Install Tesseract OCR (e.g. UB-Mannheim installer) and ensure 'tesseract.exe' is on PATH or set WRMS_OCR_TESSERACT_PATH.",
                "Linux / Docker Production: Add 'tesseract-ocr' and 'tesseract-ocr-eng' packages to the runtime image.",
                "Optional: Configure TESSDATA_PREFIX or wrms.import.ocr.tessdata-dir if traineddata files are stored in a custom directory."
        );
    }

    @Override
    public OcrResult recognizeImage(BufferedImage image, String sourceLabel) {
        if (image == null) {
            return OcrResult.unavailable(ENGINE_NAME, "Image bitmap is empty or unreadable.");
        }
        Optional<String> executableOpt = resolveExecutable();
        if (executableOpt.isEmpty()) {
            return OcrResult.unavailable(ENGINE_NAME,
                    "Local OCR engine (Tesseract) is not installed or configured on this server. No OCR extraction was performed.");
        }

        Path tempPng = null;
        try {
            BufferedImage rgbImage = ensureRgbImage(image);
            tempPng = Files.createTempFile("wrms-ocr-", ".png");
            if (!ImageIO.write(rgbImage, "png", tempPng.toFile())) {
                return OcrResult.unavailable(ENGINE_NAME, "Failed to encode image buffer for local OCR processing.");
            }

            OcrResult initial = runSingleTsvPass(executableOpt.get(), tempPng, sourceLabel);
            if (initial.executed() && (initial.lines().isEmpty() || initial.averageConfidence() < 0.65d)) {
                int rotateCw = detectOsdRotationCw(executableOpt.get(), tempPng);
                if (rotateCw == 90 || rotateCw == 180 || rotateCw == 270) {
                    int exifCode = (rotateCw == 90) ? 6 : (rotateCw == 180 ? 3 : 8);
                    BufferedImage upright = ensureRgbImage(ImageOrientationHelper.applyExifOrientation(rgbImage, exifCode));
                    Path rotatedPng = Files.createTempFile("wrms-ocr-rot-", ".png");
                    try {
                        if (ImageIO.write(upright, "png", rotatedPng.toFile())) {
                            OcrResult retried = runSingleTsvPass(executableOpt.get(), rotatedPng, sourceLabel);
                            if (retried.executed() && !retried.lines().isEmpty()
                                    && retried.averageConfidence() > initial.averageConfidence()) {
                                return retried;
                            }
                        }
                    } finally {
                        try {
                            Files.deleteIfExists(rotatedPng);
                        } catch (IOException ignored) {
                        }
                    }
                }
            }
            return initial;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return OcrResult.unavailable(ENGINE_NAME, "OCR execution was interrupted.");
        } catch (Exception ex) {
            log.warn("Tesseract OCR execution error for '{}': {}", sourceLabel, ex.getMessage());
            return OcrResult.unavailable(ENGINE_NAME, "OCR execution failed safely.");
        } finally {
            if (tempPng != null) {
                try {
                    Files.deleteIfExists(tempPng);
                } catch (IOException ignored) {
                }
            }
        }
    }

    private OcrResult runSingleTsvPass(String executable, Path pngPath, String sourceLabel)
            throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>();
        cmd.add(executable);
        cmd.add(pngPath.toAbsolutePath().toString());
        cmd.add("stdout");
        if (isSafeDirectoryPath(configuredTessdataDir)) {
            cmd.add("--tessdata-dir");
            cmd.add(configuredTessdataDir);
        }
        cmd.add("-l");
        cmd.add(language);
        cmd.add("--psm");
        cmd.add("6");
        cmd.add("tsv");

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(false);
        Process process = pb.start();

        StringBuilder stdoutBuf = new StringBuilder();
        StringBuilder stderrBuf = new StringBuilder();
        Thread outReader = new Thread(() -> readStreamBounded(process.getInputStream(), stdoutBuf, 2_000_000));
        Thread errReader = new Thread(() -> readStreamBounded(process.getErrorStream(), stderrBuf, 64_000));
        outReader.start();
        errReader.start();

        boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            outReader.join(1000);
            errReader.join(1000);
            return OcrResult.unavailable(ENGINE_NAME,
                    "OCR timed out after " + timeoutSeconds + " seconds while processing '" + sourceLabel + "'.");
        }
        outReader.join(2000);
        errReader.join(2000);

        int exitCode = process.exitValue();
        if (exitCode != 0) {
            log.warn("Tesseract OCR exited with code {} for '{}': {}", exitCode, sourceLabel, stderrBuf);
            return OcrResult.unavailable(ENGINE_NAME,
                    "Local OCR engine failed while analyzing image (exit code " + exitCode + ").");
        }
        return parseTsvOutput(stdoutBuf.toString());
    }

    private int detectOsdRotationCw(String executable, Path pngPath) {
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add(executable);
            cmd.add(pngPath.toAbsolutePath().toString());
            cmd.add("stdout");
            if (isSafeDirectoryPath(configuredTessdataDir)) {
                cmd.add("--tessdata-dir");
                cmd.add(configuredTessdataDir);
            }
            cmd.add("--psm");
            cmd.add("0");
            Process proc = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            StringBuilder out = new StringBuilder();
            Thread reader = new Thread(() -> readStreamBounded(proc.getInputStream(), out, 32_000));
            reader.start();
            if (!proc.waitFor(Math.min(timeoutSeconds, 8), TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                reader.join(1000);
                return 0;
            }
            reader.join(1000);
            if (proc.exitValue() != 0) {
                return 0;
            }
            String text = out.toString();
            Matcher rotM = OSD_ROTATE_PATTERN.matcher(text);
            Matcher confM = OSD_CONF_PATTERN.matcher(text);
            if (rotM.find()) {
                double orientConf = confM.find() ? parseDoubleSafe(confM.group(1), 0.0d) : 0.0d;
                if (orientConf >= 1.2d) {
                    return Integer.parseInt(rotM.group(1));
                }
            }
        } catch (Exception ignored) {
        }
        return 0;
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

    private Optional<String> resolveExecutable() {
        List<String> candidates = new ArrayList<>();
        if (!configuredExecutable.isBlank()) {
            candidates.add(configuredExecutable);
        } else {
            candidates.add("tesseract");
            candidates.add("C:\\Program Files\\Tesseract-OCR\\tesseract.exe");
            candidates.add("C:\\Program Files (x86)\\Tesseract-OCR\\tesseract.exe");
            candidates.add("/usr/bin/tesseract");
            candidates.add("/usr/local/bin/tesseract");
        }

        for (String candidate : candidates) {
            if (isExecutableResponding(candidate)) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    private boolean isExecutableResponding(String candidate) {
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
        if (!"tesseract".equals(lowerName) && !"tesseract.exe".equals(lowerName)) {
            return false;
        }
        try {
            Process proc = new ProcessBuilder(candidate, "--version").redirectErrorStream(true).start();
            boolean done = proc.waitFor(4, TimeUnit.SECONDS);
            if (!done) {
                proc.destroyForcibly();
                return false;
            }
            return proc.exitValue() == 0;
        } catch (Exception ignored) {
            return false;
        }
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

    private BufferedImage ensureRgbImage(BufferedImage src) {
        if (src.getType() == BufferedImage.TYPE_INT_RGB || src.getType() == BufferedImage.TYPE_BYTE_GRAY) {
            return src;
        }
        BufferedImage converted = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
        converted.getGraphics().drawImage(src, 0, 0, null);
        return converted;
    }

    private void readStreamBounded(java.io.InputStream in, StringBuilder dest, int maxChars) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (dest.length() + line.length() + 1 <= maxChars) {
                    dest.append(line).append('\n');
                }
            }
        } catch (IOException ignored) {
        }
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
